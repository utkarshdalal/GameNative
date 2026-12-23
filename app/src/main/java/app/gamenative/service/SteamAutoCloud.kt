package app.gamenative.service

import android.content.Context
import androidx.room.withTransaction
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.data.PostSyncInfo
import app.gamenative.data.SaveFilePattern
import app.gamenative.data.SteamApp
import app.gamenative.data.SteamFileHashCache
import app.gamenative.data.UserFileInfo
import app.gamenative.data.UserFilesDownloadResult
import app.gamenative.data.UserFilesUploadResult
import app.gamenative.db.dao.SteamFileHashCacheDao
import app.gamenative.enums.PathType
import app.gamenative.enums.SaveLocation
import app.gamenative.enums.SyncResult
import app.gamenative.service.cloud.SyncFileFilter
import app.gamenative.service.SteamService.Companion.FileChanges
import app.gamenative.service.SteamService.Companion.getAppDirPath
import app.gamenative.utils.CURRENT_UFS_PARSE_VERSION
import app.gamenative.utils.CloudSaveBackupManager
import app.gamenative.utils.FileUtils
import app.gamenative.utils.Net
import app.gamenative.utils.SteamUtils
import app.gamenative.utils.asyncIsolated
import `in`.dragonbra.javasteam.enums.EOSType
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientDeleteFile_Request
import `in`.dragonbra.javasteam.rpc.service.Cloud
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.AppFileChangeList
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.AppFileInfo
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.types.KeyValue
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.FileSystemException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Collectors
import java.util.zip.ZipInputStream
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.time.measureTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicLong

/**
 * [Steam Auto Cloud](https://partner.steamgames.com/doc/features/cloud#steam_auto-cloud)
 */
object SteamAutoCloud {

    private const val MAX_USER_FILE_RETRIES = 3

    // a leading "%Root%" token Steam sometimes inlines into an otherwise-prefixless filename.
    private val EMBEDDED_ROOT_TOKEN = Regex("^%[^%]+%")

    // Steam sometimes returns prefix="" with the root token inlined in the filename ("%GameInstall%save0.dat").
    // without decoding it the file lands literally-named under userdata/remote and the game never finds it.
    // prefers the game's rootoverride map. null when there's no token or it names an unknown root.
    internal fun resolveEmbeddedRootPath(
        filename: String,
        cloudPrefixToLocalPath: Map<String, String>,
        prefixToPath: (String) -> String,
    ): Path? {
        val token = EMBEDDED_ROOT_TOKEN.find(filename)?.value ?: return null
        val localRoot = cloudPrefixToLocalPath[token]
            ?: runCatching { PathType.valueOf(token.trim('%')) }.getOrNull()?.let { prefixToPath(it.name) }
            ?: return null
        return Paths.get(localRoot, filename.removePrefix(token).trimStart('/'))
    }

    // full-prefix match (longest key wins) handles addPath, where the cloud path omits a subfolder the
    // local path includes; root-only replacement can't express that. a BARE root-token key
    // ("%WinAppDataLocal%", from an empty uploadPath) has NO separator after it ("%WinAppDataLocal%Default/file"),
    // hence the endsWith("%") clause -- without it the addPath subfolder is silently dropped.
    internal fun resolveCloudPrefixToLocal(
        cloudPrefix: String,
        cloudPrefixToLocalPath: Map<String, String>,
    ): String? = cloudPrefixToLocalPath.entries
        .filter { (cloudKey, _) ->
            cloudPrefix == cloudKey ||
                cloudPrefix.startsWith("$cloudKey/") ||
                (cloudKey.endsWith("%") && cloudPrefix.startsWith(cloudKey))
        }
        .maxByOrNull { (cloudKey, _) -> cloudKey.length }
        ?.let { (cloudKey, localPath) ->
            Paths.get(localPath, cloudPrefix.removePrefix(cloudKey).trimStart('/')).pathString
        }

    internal fun resolveLocalRelativePath(rootDir: String, relativePath: String): String {
        val exact = Paths.get(rootDir, relativePath)
        if (Files.isDirectory(exact)) return relativePath
        val rootFile = File(rootDir)
        val resolved = FileUtils.resolveCaseInsensitive(rootFile, relativePath).toPath()
        return if (resolved == exact) relativePath else rootFile.toPath().relativize(resolved).pathString
    }

    internal fun normalizeCloudKey(key: String): String =
        key.replace('\\', '/')
            .replace(Regex("/{2,}"), "/")
            .replace(Regex("^(%[^%]+%)/"), "$1")
            .trimStart('/')
            .lowercase()

    internal fun legacyCloudKey(cloudKey: String): String? {
        val token = EMBEDDED_ROOT_TOKEN.find(cloudKey)?.value ?: return null
        val legacyRoot = when {
            token.equals("%${PathType.WindowsHome.name}%", ignoreCase = true) -> PathType.Root
            token.equals("%${PathType.SteamCloudDocuments.name}%", ignoreCase = true) -> PathType.WinMyDocuments
            else -> return null
        }
        return "%${legacyRoot.name}%${cloudKey.removePrefix(token)}"
    }

    internal fun staleCloudKeysToForget(
        uploadedKeys: Collection<String>,
        remoteKeys: Collection<String>,
        cachedFiles: Collection<UserFileInfo>,
        localFiles: Collection<UserFileInfo>,
        uploadRootsInUse: Set<PathType> = emptySet(),
    ): List<String> {
        val knownKeys = linkedMapOf<String, String>()
        remoteKeys.forEach { knownKeys.putIfAbsent(normalizeCloudKey(it), it) }
        cachedFiles.forEach { file ->
            val key = if (file.cloudRoot == PathType.Root) legacyCloudKey(file.prefixPath) ?: file.prefixPath else file.prefixPath
            knownKeys.putIfAbsent(normalizeCloudKey(key), key)
        }
        val localKeys = localFiles.map { normalizeCloudKey(it.prefixPath) }.toSet()
        return uploadedKeys
            .mapNotNull { key -> legacyCloudKey(key)?.let { normalizeCloudKey(it) } }
            .filter { it !in localKeys }
            .filterNot {
                PathType.WinMyDocuments in uploadRootsInUse &&
                    it.startsWith("%${PathType.WinMyDocuments.name}%", ignoreCase = true)
            }
            .distinct()
            .mapNotNull { knownKeys[it] }
    }

    internal suspend fun forgetCloudFile(steamClient: SteamClient?, appId: Int, filename: String): Boolean {
        val unifiedMessages = steamClient?.getHandler(SteamUnifiedMessages::class.java) ?: return false
        val request = CCloud_ClientDeleteFile_Request.newBuilder()
            .setAppid(appId)
            .setFilename(filename)
            .setIsExplicitDelete(false)
            .build()
        val response = unifiedMessages.createService(Cloud::class.java).clientDeleteFile(request).toFuture().await()
        return response.result == EResult.OK
    }

    private fun cloudRootTokens(root: PathType, uploadRootsInUse: Set<PathType>): List<String> = when (root) {
        PathType.WindowsHome, PathType.Root -> listOf("%${PathType.WindowsHome.name}%", "%${PathType.Root.name}%")
        PathType.SteamCloudDocuments -> listOfNotNull(
            "%${PathType.SteamCloudDocuments.name}%",
            "%${PathType.WinMyDocuments.name}%".takeIf { PathType.WinMyDocuments !in uploadRootsInUse },
        )
        else -> listOf("%${root.cloudName}%")
    }

    internal data class HashLookupResult(
        val sha: ByteArray,
        val wasCacheHit: Boolean,
    )

    // cache for the post-EResult.Fail reconcile. files in cloud keep cloud's sha on mismatch (a failed PUT)
    // so the next diff sees "modified" and retries. local-only files are EXCLUDED so the next diff treats
    // them as new and retries; caching them with local's sha would never retry.
    // with chromiumProfileSync, tombstones count as absent so the diff deletes the local copy, and
    // chromium-internal files are skipped cloud-side too (older sessions uploaded them before the
    // upload-side filter existed). a no-op for wine.
    private fun List<AppFileInfo>.filterForChromiumProfile(chromiumProfileSync: Boolean): List<AppFileInfo> =
        if (!chromiumProfileSync) {
            this
        } else {
            filter { it.persistState.number == 0 }.filter {
                val excluded = SyncFileFilter.isChromiumInternal(it.filename)
                if (excluded) Timber.d("Skipping chromium-internal cloud: ${it.filename}")
                !excluded
            }
        }

    internal fun buildUploadFailCacheEntries(
        localFiles: List<UserFileInfo>,
        remoteShaByPath: Map<String, ByteArray>,
        keyOf: (UserFileInfo) -> String,
    ): List<UserFileInfo> =
        localFiles
            .filter { remoteShaByPath.containsKey(keyOf(it)) }
            .map { local ->
                val cloudSha = remoteShaByPath[keyOf(local)]
                if (cloudSha != null && !cloudSha.contentEquals(local.sha)) local.copy(sha = cloudSha) else local
            }

    /** Computes SHA-1 hash by streaming the file in chunks to avoid OOM on large files. */
    private fun streamingShaHash(path: Path): ByteArray {
        val digest = MessageDigest.getInstance("SHA-1")
        val buf = ByteArray(8192)
        BufferedInputStream(Files.newInputStream(path)).use { input ->
            var bytesRead: Int
            while (input.read(buf).also { bytesRead = it } != -1) {
                digest.update(buf, 0, bytesRead)
            }
        }
        return digest.digest()
    }

    private fun findPlaceholderWithin(aString: String): Sequence<MatchResult> =
        Regex("%\\w+%").findAll(aString)

    private inline fun InputStream.copyTo(
        out: OutputStream,
        bufferSize: Int = 8 * 1024,
        progress: (chunkBytes: Long, totalBytes: Long) -> Unit,
    ): Long {
        val buf = ByteArray(bufferSize)
        var bytesRead: Int
        var total = 0L
        while (read(buf).also { bytesRead = it } >= 0) {
            if (bytesRead == 0) continue
            out.write(buf, 0, bytesRead)
            total += bytesRead
            progress(bytesRead.toLong(), total)
        }
        return total
    }

    internal suspend fun getCachedShaOrHash(
        appId: Int,
        path: Path,
        hashCacheDao: SteamFileHashCacheDao,
    ): HashLookupResult {
        val absPath = path.pathString
        val sizeBytes = Files.size(path)
        val mtimeMillis = Files.getLastModifiedTime(path).toMillis()
        val cached = hashCacheDao.getByAppIdAndPath(appId, absPath)

        if (cached != null && cached.sizeBytes == sizeBytes && cached.mtimeMillis == mtimeMillis) {
            return HashLookupResult(
                sha = cached.sha,
                wasCacheHit = true,
            )
        }

        val sha = streamingShaHash(path)
        hashCacheDao.insert(
            SteamFileHashCache(
                appId = appId,
                absPath = absPath,
                sizeBytes = sizeBytes,
                mtimeMillis = mtimeMillis,
                sha = sha,
            ),
        )
        return HashLookupResult(
            sha = sha,
            wasCacheHit = false,
        )
    }

    fun syncUserFiles(
        appInfo: SteamApp,
        clientId: Long,
        steamInstance: SteamService,
        steamCloud: SteamCloud,
        preferredSave: SaveLocation = SaveLocation.None,
        parentScope: CoroutineScope = CoroutineScope(Dispatchers.IO),
        prefixToPath: (String) -> String,
        overrideLocalChangeNumber: Long? = null,
        onProgress: ((message: String, progress: Float) -> Unit)? = null,
        // wine leaves this off: cloud deletes are risky and most saves are append-only. leveldb saves churn
        // files on every compaction, so skipping deletes leaves orphaned .ldb/MANIFEST-* in cloud and desktop
        // reads a broken mix. ALSO gates tombstone handling and the chromium-internal denylist -- all
        // consequences of the save being a live chromium profile. false = wine behavior unchanged.
        chromiumProfileSync: Boolean = false,
    ): Deferred<PostSyncInfo?> = parentScope.asyncIsolated {
        val postSyncInfo: PostSyncInfo?

        Timber.i("Retrieving save files of ${appInfo.name}")

        // When a rootoverride remaps a root (e.g. GameInstall → WinAppDataRoaming), the cloud
        // still stores files under the original root placeholder (uploadRoot). Map those
        // placeholders to the local root so downloads land in the right directory.
        val uploadRootsInUse = appInfo.ufs.saveFilePatterns.map { it.uploadRoot }.toSet()

        val uploadRootRemap: Map<String, String> = appInfo.ufs.saveFilePatterns
            .filter { it.uploadRoot != it.root }
            .flatMap { p -> cloudRootTokens(p.uploadRoot, uploadRootsInUse).map { it to p.root.name } }
            .toMap()

        // Full-prefix remap for patterns where addPath shifts the local subfolder relative to
        // the cloud path. E.g. cloud "%GameInstall%saves" must land at "<WinAppDataRoaming>/MyGame/saves",
        // not "<WinAppDataRoaming>/saves" — root-only replacement can't express this.
        val cloudPrefixToLocalPath: Map<String, String> = appInfo.ufs.saveFilePatterns
            .filter { it.uploadPath != it.path }
            .flatMap { p ->
                val localPath = Paths.get(prefixToPath(p.root.name), p.substitutedPath).pathString
                val cloudPath = SteamUtils.substituteSteamIdPlaceholders(p.uploadPath.replace("\\", "/")).trim('/')
                val cloudPrefixes = cloudRootTokens(p.uploadRoot, uploadRootsInUse).flatMap { cloudRoot ->
                    if (cloudPath.isBlank()) {
                        listOf(cloudRoot)
                    } else {
                        listOf(
                            "$cloudRoot$cloudPath",
                            "$cloudRoot/$cloudPath",
                        )
                    }
                }
                cloudPrefixes.map { cloudKey ->
                    cloudKey to localPath
                }
            }
            .toMap()

        val getPathTypePairs: (AppFileChangeList) -> List<Pair<String, String>> = { fileList ->
            fileList.pathPrefixes
                .map {
                    var matchResults = findPlaceholderWithin(it).map { it.value }.toList()
                    val bare = if (it.startsWith("ROOT_MOD")) listOf("ROOT_MOD") else emptyList()

                    Timber.i("Mapping prefix $it and found $matchResults")

                    if (matchResults.isEmpty()) {
                        matchResults = List(1) { PathType.DEFAULT.name }
                    }

                    matchResults + bare
                }
                .flatten()
                .distinct()
                .map { placeholder ->
                    val localRootName = uploadRootRemap[placeholder] ?: placeholder
                    placeholder to prefixToPath(localRootName)
                }
        }

        val resolvedDownloadDirs = ConcurrentHashMap<String, String>()

        val convertPrefixes: (AppFileChangeList) -> List<String> = { fileList ->
            val pathTypePairs = getPathTypePairs(fileList)

            fileList.pathPrefixes.map { prefix ->
                // Full-prefix match first: handles addPath case where the cloud path omits a
                // subfolder that the local path includes. Root-only replacement can't express this.
                // Cloud prefixes sometimes include a trailing slash (e.g. "%WinAppDataLocalLow%76561198035529760/save1/")
                // but the map keys are built without one — trim before lookup so they match.
                val cloudPrefix = prefix.trimEnd('/')
                resolveCloudPrefixToLocal(cloudPrefix, cloudPrefixToLocalPath)
                    ?: run {
                        val rootToken = EMBEDDED_ROOT_TOKEN.find(prefix)?.value
                        val rootDir = pathTypePairs.firstOrNull { it.first == rootToken }?.second
                        if (rootToken != null && rootDir != null) {
                            val relativePath = cloudPrefix.removePrefix(rootToken).trimStart('/')
                            return@run resolvedDownloadDirs.getOrPut(Paths.get(rootDir, relativePath).pathString) {
                                Paths.get(rootDir, resolveLocalRelativePath(rootDir, relativePath)).pathString
                            }
                        }

                        var modified = prefix

                        val prefixContainsNoPlaceholder = findPlaceholderWithin(prefix).none()

                        if (prefixContainsNoPlaceholder) {
                            modified = Paths.get(PathType.DEFAULT.name, prefix).pathString
                        }

                        pathTypePairs.forEach {
                            modified = modified.replace(it.first, it.second)
                        }

                        // if the prefix has not been modified then there were no placeholders in it
                        // so we need to set it to point to the default path
                        if (modified == prefix) {
                            modified = Paths.get(prefixToPath(PathType.DEFAULT.name), modified).toString()
                        }

                        modified
                    }
            }
        }

        val getFilePrefix: (AppFileInfo, AppFileChangeList) -> String = { file, fileList ->
            if (file.hasPathPrefixIndex && file.pathPrefixIndex < fileList.pathPrefixes.size) {
                Paths.get(fileList.pathPrefixes[file.pathPrefixIndex]).pathString
            } else {
                ""
            }
        }

        val getFilePrefixPath: (AppFileInfo, AppFileChangeList) -> String = { file, fileList ->
            Paths.get(getFilePrefix(file, fileList), file.filename).pathString
        }

        val getRemoteFileName: (AppFileInfo, AppFileChangeList) -> String = { file, fileList ->
            val prefix = if (file.hasPathPrefixIndex && file.pathPrefixIndex < fileList.pathPrefixes.size) {
                fileList.pathPrefixes[file.pathPrefixIndex]
            } else {
                ""
            }
            if (prefix.isEmpty() || prefix.endsWith('/') || prefix.endsWith('%')) {
                "$prefix${file.filename}"
            } else {
                "$prefix/${file.filename}"
            }
        }

        val uploadedCloudKeys = mutableListOf<String>()

        val hashCacheHits = AtomicInteger(0)
        val hashCacheMisses = AtomicInteger(0)
        val hashCacheDao = steamInstance.db.steamFileHashCacheDao()

        val getFullFilePath: (AppFileInfo, AppFileChangeList) -> Path = getFullFilePath@{ file, fileList ->
            resolveEmbeddedRootPath(file.filename, cloudPrefixToLocalPath, prefixToPath)
                ?.let { return@getFullFilePath it }

            val convertedPrefixes = convertPrefixes(fileList)

            if (file.hasPathPrefixIndex && file.pathPrefixIndex < fileList.pathPrefixes.size) {
                Paths.get(convertedPrefixes[file.pathPrefixIndex], file.filename)
            } else {
                // if the file does not reference any prefix then we need to set it to the default path
                Paths.get(prefixToPath(PathType.DEFAULT.name), file.filename)
            }
        }

        val getFilesDiff: (List<UserFileInfo>, List<UserFileInfo>) -> Pair<Boolean, FileChanges> = { currentFiles, oldFiles ->
            val overlappingFiles = currentFiles.filter { currentFile ->
                oldFiles.any { currentFile.prefixPath == it.prefixPath }
            }

            val newFiles = currentFiles.filter { currentFile ->
                !oldFiles.any { currentFile.prefixPath == it.prefixPath }
            }

            val deletedFiles = oldFiles.filter { oldFile ->
                !currentFiles.any { oldFile.prefixPath == it.prefixPath }
            }

            val modifiedFiles = overlappingFiles.filter { file ->
                oldFiles.first {
                    it.prefixPath == file.prefixPath
                }.let {
                    Timber.i("Comparing SHA of ${it.prefixPath} and ${file.prefixPath}")
                    Timber.i("[${it.sha.joinToString(", ")}]\n[${file.sha.joinToString(", ")}]")

                    !it.sha.contentEquals(file.sha)
                }
            }

            val changesExist = newFiles.isNotEmpty() || deletedFiles.isNotEmpty() || modifiedFiles.isNotEmpty()

            changesExist to FileChanges(deletedFiles, modifiedFiles, newFiles)
        }

        val newestPerLocalFile: (List<AppFileInfo>, AppFileChangeList) -> List<AppFileInfo> = { files, fileList ->
            files.groupBy { getFullFilePath(it, fileList) }.values.map { sameTarget -> sameTarget.maxBy { it.timestamp } }
        }

        val hasHashConflicts: (Map<String, List<UserFileInfo>>, AppFileChangeList) -> Boolean =
            { localUserFiles, fileList ->
                newestPerLocalFile(fileList.files, fileList).any { file ->
                    Timber.i("Checking for " + "${getFilePrefix(file, fileList)} in ${localUserFiles.keys}")

                    localUserFiles[getFilePrefix(file, fileList)]?.let { localUserFile ->
                        localUserFile.firstOrNull {
                            Timber.i("Comparing ${file.filename} and ${it.filename}")

                            it.filename == file.filename
                        }?.let {
                            Timber.i("Comparing SHA of ${getFilePrefixPath(file, fileList)} and ${it.prefixPath}")
                            Timber.i("[${file.shaFile.joinToString(", ")}]\n[${it.sha.joinToString(", ")}]")

                            !file.shaFile.contentEquals(it.sha)
                        }
                    } == true
                }
            }

        val getLocalUserFilesAsPrefixMap: suspend () -> Map<String, List<UserFileInfo>> = {
            val savePatterns = appInfo.ufs.saveFilePatterns.filter { userFile -> userFile.root.isWindows }

            val result = mutableMapOf<String, MutableList<UserFileInfo>>()

            if (savePatterns.isNotEmpty()) {
                val scannedCloudNames = mutableSetOf<Pair<String, String>>()
                savePatterns.forEach { userFile ->
                    if (userFile.root == PathType.SteamUserData) {
                        // skip handling, use the logic below to scan SteamUserData
                        return@forEach
                    }

                    val rootDir = prefixToPath(userFile.root.toString())
                    val localPath = resolveLocalRelativePath(rootDir, userFile.substitutedPath)
                    val basePath = Paths.get(rootDir, localPath)

                    Timber.i("Looking for saves in $basePath with pattern ${userFile.pattern} (prefix ${userFile.prefix})")

                    val matchedPaths = FileUtils.findFilesRecursive(
                        rootPath = basePath,
                        pattern = userFile.pattern,
                        maxDepth = 5,
                    ).collect(Collectors.toList())
                    val prefixKey = Paths.get(userFile.prefix).pathString
                    // A file that two rules of one folder select under the same cloud name (a sibling of one,
                    // a match of the other) is one save. Rules of different folders keep their own entries,
                    // because downloads are checked per rule folder.
                    val filePaths = (matchedPaths + matchedPaths.flatMap { userFile.siblingFiles(it) }).filter { path ->
                        val cloudName = UserFileInfo(
                            root = userFile.root,
                            path = localPath,
                            filename = basePath.relativize(path).pathString,
                            timestamp = 0L,
                            sha = ByteArray(0),
                            cloudRoot = userFile.uploadRoot,
                            cloudPath = userFile.uploadPath,
                        ).prefixPath
                        scannedCloudNames.add(prefixKey to cloudName)
                    }
                    val files = buildList {
                        for (path in filePaths) {
                            // only matters when a UFS pattern roots a chromium User Data dir.
                            if (chromiumProfileSync &&
                                SyncFileFilter.isChromiumInternal(basePath.relativize(path).pathString)
                            ) {
                                Timber.d("Skipping chromium-internal local: $path")
                                continue
                            }
                            val hashLookup = getCachedShaOrHash(
                                appId = appInfo.id,
                                path = path,
                                hashCacheDao = hashCacheDao,
                            )
                            if (hashLookup.wasCacheHit) {
                                hashCacheHits.incrementAndGet()
                            } else {
                                hashCacheMisses.incrementAndGet()
                            }
                            val sha = hashLookup.sha

                            Timber.i("Found ${path.pathString}\n\tin ${userFile.prefix}\n\twith sha [${sha.joinToString(", ")}]")

                            val relativePath = basePath.relativize(path).pathString

                            add(UserFileInfo(
                                root = userFile.root,
                                path = localPath,
                                filename = relativePath,
                                timestamp = Files.getLastModifiedTime(path).toMillis(),
                                sha = sha,
                                cloudRoot = userFile.uploadRoot,
                                cloudPath = userFile.uploadPath
                            ))
                        }
                    }

                    Timber.i("Found ${files.size} file(s) in $basePath for pattern ${userFile.pattern}")

                    result.getOrPut(prefixKey) { mutableListOf() }.addAll(files)
                }
            }

            // Scan SteamUserData root recursively (depth 5)
            val rootType = PathType.SteamUserData
            val basePath = Paths.get(prefixToPath(rootType.toString()))

            Timber.i("Scanning $basePath recursively (depth 5) under ${rootType.name}")

            val steamUserDataPaths = FileUtils.findFilesRecursive(
                rootPath = basePath,
                pattern = "*",
                maxDepth = 5,
            ).collect(Collectors.toList())
            val files = buildList {
                for (path in steamUserDataPaths) {
                    if (chromiumProfileSync && SyncFileFilter.isChromiumInternal(basePath.relativize(path).pathString)) {
                        Timber.d("Skipping chromium-internal local (SteamUserData): $path")
                        continue
                    }
                    val hashLookup = getCachedShaOrHash(
                        appId = appInfo.id,
                        path = path,
                        hashCacheDao = hashCacheDao,
                    )
                    if (hashLookup.wasCacheHit) {
                        hashCacheHits.incrementAndGet()
                    } else {
                        hashCacheMisses.incrementAndGet()
                    }
                    val sha = hashLookup.sha

                    val relativePath = basePath.relativize(path).pathString

                    Timber.i("Found ${path.pathString}\n\tin %${rootType.name}%\n\twith sha [${sha.joinToString(", ")}]")

                    // Store relative path in filename; empty path component
                    add(UserFileInfo(
                        root = rootType,
                        path = "",
                        filename = relativePath,
                        timestamp = Files.getLastModifiedTime(path).toMillis(),
                        sha = sha,
                        cloudRoot = rootType,
                        cloudPath = ""
                    ))
                }
            }

            Timber.i("Found ${files.size} file(s) in $basePath")

            mapOf(Paths.get("%${rootType.name}%").pathString to files)

            if (files.isNotEmpty()) {
                val prefixKey = "%${rootType.name}%"
                result.getOrPut(prefixKey) { mutableListOf() }.addAll(files)
            }

            Timber.i(
                "Local save hash cache stats for ${appInfo.id} (${appInfo.name}): " +
                    "hits=${hashCacheHits.get()}, misses=${hashCacheMisses.get()}, files=${hashCacheHits.get() + hashCacheMisses.get()}",
            )

            result
        }

        val fileChangeListToUserFiles: (AppFileChangeList) -> List<UserFileInfo> = { appFileListChange ->
            val pathTypePairs = getPathTypePairs(appFileListChange)

            appFileListChange.files.filterForChromiumProfile(chromiumProfileSync).map {
                UserFileInfo(
                    root = if (it.hasPathPrefixIndex && it.pathPrefixIndex < pathTypePairs.size) {
                        PathType.from(pathTypePairs[it.pathPrefixIndex].first)
                    } else {
                        PathType.DEFAULT
                    },
                    path = if (it.hasPathPrefixIndex && it.pathPrefixIndex < pathTypePairs.size) {
                        appFileListChange.pathPrefixes[it.pathPrefixIndex]
                    } else {
                        ""
                    },
                    filename = it.filename,
                    timestamp = it.timestamp.time,
                    sha = it.shaFile,
                )
            }
        }

        val buildUrl: (Boolean, String, String) -> String = { useHttps, urlHost, urlPath ->
            val scheme = if (useHttps) "https://" else "http://"
            "$scheme${urlHost}$urlPath"
        }

        val downloadFiles: (List<AppFileInfo>, AppFileChangeList, CoroutineScope) -> Deferred<UserFilesDownloadResult> = { requestedFiles, fileList, parentScope ->
            parentScope.asyncIsolated {
                val filesToDownload = newestPerLocalFile(requestedFiles, fileList)
                val filesDownloaded = AtomicInteger(0)
                val bytesDownloaded = AtomicLong(0L)
                val totalFiles = filesToDownload.size
                val parallelism = PrefManager.downloadSpeed.coerceAtLeast(1)
                // A new client (and its Dispatcher thread pool) is created intentionally per sync,
                // since cloud saves are downloaded at most once per game launch.
                val downloadHttpClient = Net.httpForParallelDownloads(parallelism)
                val semaphore = Semaphore(parallelism)
                val completedFiles = AtomicInteger(0)
                val totalRawBytes = filesToDownload.sumOf { it.rawFileSize.toLong() }
                // downloadedRawBytes tracks bytes as they stream in (per-chunk) for live progress.
                // bytesDownloaded accumulates rawFileSize per completed file for final accounting.
                val downloadedRawBytes = AtomicLong(0L)
                val lastReportedPercent = AtomicInteger(-1)
                val progressMessage: (Int) -> String = { finishedFiles ->
                    steamInstance.getString(
                        R.string.steam_cloud_sync_downloading_save_files,
                        finishedFiles,
                        totalFiles,
                    )
                }

                try {
                    coroutineScope {
                        filesToDownload.map { file ->
                            async {
                                semaphore.withPermit {
                                    val result = downloadSingleFile(
                                        appInfo = appInfo,
                                        steamCloud = steamCloud,
                                        hashCacheDao = hashCacheDao,
                                        file = file,
                                        fileList = fileList,
                                        getFilePrefixPath = getFilePrefixPath,
                                        getFullFilePath = getFullFilePath,
                                        buildUrl = buildUrl,
                                        httpClient = downloadHttpClient,
                                        totalRawBytes = totalRawBytes,
                                        downloadedRawBytes = downloadedRawBytes,
                                        lastReportedPercent = lastReportedPercent,
                                        completedFiles = completedFiles,
                                        totalFiles = totalFiles,
                                        progressMessage = progressMessage,
                                        onProgress = onProgress,
                                    )
                                    if (result != null) {
                                        filesDownloaded.addAndGet(result.filesDownloaded)
                                        bytesDownloaded.addAndGet(result.bytesDownloaded)
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                } finally {
                    runCatching {
                        downloadHttpClient.dispatcher.executorService.shutdown()
                    }
                    runCatching {
                        downloadHttpClient.connectionPool.evictAll()
                    }
                }

                if (totalFiles > 0 && filesDownloaded.get() == totalFiles) {
                    onProgress?.invoke("Download complete", 1.0f)
                }

                UserFilesDownloadResult(filesDownloaded.get(), bytesDownloaded.get())
            }
        }

        val uploadFiles: (FileChanges, CoroutineScope) -> Deferred<UserFilesUploadResult> = { fileChanges, parentScope ->
            parentScope.asyncIsolated {
                var filesUploaded = 0
                var bytesUploaded = 0L

                val filesToDelete = fileChanges.filesDeleted.map { it.prefixPath }

                val filesToUpload = fileChanges.filesCreated
                    .union(fileChanges.filesModified)
                    .map { it.prefixPath to it }
                    // Filter out entries whose files no longer exist at upload time
                    .filter { Files.exists(it.second.getAbsPath(prefixToPath)) }
                    .filter { runCatching { Files.size(it.second.getAbsPath(prefixToPath)) > 0L }.getOrDefault(true) }

                val totalFiles = filesToUpload.size

                Timber.i(
                    "Beginning app upload batch with ${filesToDelete.size} file(s) to delete " +
                        "and ${filesToUpload.size} file(s) to upload",
                )

                val uploadBatchResponse = steamCloud.beginAppUploadBatch(
                    appId = appInfo.id,
                    machineName = SteamUtils.getMachineName(steamInstance),
                    clientId = clientId,
                    filesToDelete = filesToDelete,
                    filesToUpload = filesToUpload.map { it.first },
                    appBuildId = appInfo.branches[SteamService.getInstalledApp(appInfo.id)?.branch ?: "public"]?.buildId ?: 0,
                ).await()

                var uploadBatchSuccess = true

                filesToUpload.map { it.second }.forEachIndexed { index, file ->
                    val absFilePath = file.getAbsPath(prefixToPath)

                    val fileSize = try {
                        Files.size(absFilePath).toInt()
                    } catch (e: Exception) {
                        Timber.w("Skipping upload of ${file.prefixPath}: ${e.javaClass.simpleName}: ${e.message}")
                        uploadBatchSuccess = false
                        return@forEachIndexed
                    }

                    Timber.i("Beginning upload of ${file.prefixPath} whose timestamp is ${file.timestamp}")

                    // Report start of upload
                    onProgress?.invoke("Uploading ${file.filename}", 0f)

                    val uploadInfo = steamCloud.beginFileUpload(
                        appId = appInfo.id,
                        filename = if (appInfo.ufs.saveFilePatterns.isEmpty()) {
                            // For SteamUserData files, use just the filename without folder prefix
                            if (file.root == PathType.SteamUserData) {
                                file.filename
                            } else {
                                file.path + file.filename
                            }
                        } else {
                            // For SteamUserData files, use just the filename to avoid folder prefix
                            if (file.root == PathType.SteamUserData) {
                                file.filename
                            } else {
                                file.prefixPath
                            }
                        },
                        fileSize = fileSize,
                        rawFileSize = fileSize,
                        fileSha = file.sha,
                        // timestamp = prootTimestampToDate(file.timestamp),
                        timestamp = Date(file.timestamp),
                        uploadBatchId = uploadBatchResponse.batchID,
                    ).await()

                    // Steam dedupes by SHA: empty blockRequests = cloud already has this blob. it's still in the
                    // batch manifest so it counts as uploaded; commitFileUpload would only log file_committed=false.
                    if (uploadInfo.blockRequests.isEmpty()) {
                        Timber.i("File ${file.prefixPath} already in cloud (SHA dedup) — skipping commit")
                        filesUploaded++
                        uploadedCloudKeys.add(file.prefixPath)
                        return@forEachIndexed
                    }

                    var uploadFileSuccess = true
                    var bytesUploadedForFile = 0L
                    var lastReportedProgress = -1f
                    val progressThreshold = 0.01f // Update every 1% change

                    RandomAccessFile(absFilePath.pathString, "r").use { fs ->
                        uploadInfo.blockRequests.forEach { blockRequest ->
                            val httpUrl = buildUrl(
                                blockRequest.useHttps,
                                blockRequest.urlHost,
                                blockRequest.urlPath,
                            )

                            Timber.i("Uploading to $httpUrl")
                            Timber.i(
                                "Block Request:" +
                                    "\n\tblockOffset: ${blockRequest.blockOffset}" +
                                    "\n\tblockLength: ${blockRequest.blockLength}" +
                                    "\n\trequestHeaders:\n\t\t${
                                        blockRequest.requestHeaders.joinToString("\n\t\t") { "${it.name}: ${it.value}" }
                                    }" +
                                    "\n\texplicitBodyData: [${
                                        blockRequest.explicitBodyData.joinToString(
                                            ", ",
                                        )
                                    }]" +
                                    "\n\tmayParallelize: ${blockRequest.mayParallelize}",
                            )

                            val byteArray = ByteArray(blockRequest.blockLength)

                            fs.seek(blockRequest.blockOffset)

                            val bytesRead = fs.read(byteArray, 0, blockRequest.blockLength)

                            Timber.i("Read $bytesRead byte(s) for block")

                            val mediaType = if (blockRequest.requestHeaders.any { it.name.equals("Content-Type", ignoreCase = true) }) {
                                blockRequest.requestHeaders.first { it.name.equals("Content-Type", ignoreCase = true) }.value.toMediaTypeOrNull()
                            } else {
                                "application/octet-stream".toMediaTypeOrNull()
                            }

                            val requestBody = byteArray.toRequestBody(mediaType)

                            // val requestBody = byteArray.toRequestBody()

                            val headers = Headers.headersOf(
                                *blockRequest.requestHeaders
                                    .map { listOf(it.name, it.value) }
                                    .flatten()
                                    .toTypedArray(),
                            )

                            val request = Request.Builder()
                                .url(httpUrl)
                                .put(requestBody)
                                .headers(headers)
                                .addHeader("Accept", "text/html,*/*;q=0.9")
                                .addHeader("accept-encoding", "gzip,identity,*;q=0")
                                .addHeader("accept-charset", "ISO-8859-1,utf-8,*;q=0.7")
                                .addHeader("user-agent", "Valve/Steam HTTP Client 1.0")
                                .build()

                            val httpClient = steamInstance.steamClient!!.configuration.httpClient

                            Timber.i("Sending request to ${request.url} using\n$request")

                            withTimeout(SteamService.requestTimeout) {
                                val response = httpClient.newCall(request).execute()

                                if (!response.isSuccessful) {
                                    Timber.w(
                                        "Failed to upload part of %s: %s, %s",
                                        file.prefixPath,
                                        response.message,
                                        response?.body.toString(),
                                    )

                                    uploadFileSuccess = false
                                    uploadBatchSuccess = false
                                } else {
                                    // Update progress after successful block upload
                                    bytesUploadedForFile += blockRequest.blockLength
                                    if (fileSize > 0) {
                                        val currentProgress = (bytesUploadedForFile.toFloat() / fileSize).coerceIn(0f, 1f)
                                        // Only update if progress changed by at least 1% or we're at 100%
                                        if (currentProgress - lastReportedProgress >= progressThreshold || currentProgress >= 1f) {
                                            onProgress?.invoke("Uploading ${file.filename}", currentProgress)
                                            lastReportedProgress = currentProgress
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (uploadFileSuccess) {
                        filesUploaded++
                        bytesUploaded += fileSize
                    }

                    val commitSuccess = steamCloud.commitFileUpload(
                        transferSucceeded = uploadFileSuccess,
                        appId = appInfo.id,
                        fileSha = file.sha,
                        filename = if (appInfo.ufs.saveFilePatterns.isEmpty()) {
                            // For SteamUserData files, use just the filename without folder prefix
                            if (file.root == PathType.SteamUserData) {
                                file.filename
                            } else {
                                file.path + file.filename
                            }
                        } else {
                            // For SteamUserData files, use just the filename to avoid folder prefix
                            if (file.root == PathType.SteamUserData) {
                                file.filename
                            } else {
                                file.prefixPath
                            }
                        },
                    ).await()

                    Timber.i("File ${file.prefixPath} commit success: $commitSuccess")

                    if (uploadFileSuccess && commitSuccess) {
                        uploadedCloudKeys.add(file.prefixPath)
                    }
                }

                // beginAppUploadBatch only declares deletes; the per-file Delete RPC actually removes the blob.
                // bounded so big delete sets don't cancel-cascade JavaSteam's AsyncJobManager.
                if (chromiumProfileSync && filesToDelete.isNotEmpty()) {
                    Timber.i("Propagating ${filesToDelete.size} delete(s) to Steam Cloud")
                    val permits = Semaphore(permits = 8)
                    val deleted = coroutineScope {
                        filesToDelete.map { filename ->
                            async {
                                permits.withPermit {
                                    runCatching {
                                        steamCloud.deleteFile(appInfo.id, filename, uploadBatchResponse.batchID).await()
                                    }.getOrElse { e ->
                                        Timber.e(e, "deleteFile threw for '$filename'")
                                        uploadBatchSuccess = false
                                        false
                                    }
                                }
                            }
                        }.awaitAll().count { it }
                    }
                    Timber.i("Propagated $deleted / ${filesToDelete.size} delete(s) to Steam Cloud")
                }

                steamCloud.completeAppUploadBatch(
                    appId = appInfo.id,
                    batchId = uploadBatchResponse.batchID,
                    batchEResult = if (uploadBatchSuccess) EResult.OK else EResult.Fail,
                ).await()

                if (totalFiles > 0) {
                    onProgress?.invoke("Upload complete", 1.0f)
                }

                UserFilesUploadResult(uploadBatchSuccess, uploadBatchResponse.appChangeNumber, filesUploaded, bytesUploaded)
            }
        }

        var syncResult = SyncResult.Success
        var conflictUfsVersion: Int? = null
        var remoteTimestamp = 0L
        var localTimestamp = 0L
        var uploadsRequired = false
        var uploadsCompleted = true

        // sync metrics
        var filesUploaded = 0
        var filesDownloaded = 0
        var filesDeleted = 0
        var filesManaged = 0
        var bytesUploaded = 0L
        var bytesDownloaded = 0L
        var microsecTotal = 0L
        var microsecInitCaches = 0L
        var microsecValidateState = 0L
        var microsecAcLaunch = 0L
        var microsecAcPrepUserFiles = 0L
        var microsecAcExit = 0L
        var microsecBuildSyncList = 0L
        var microsecDeleteFiles = 0L
        var microsecDownloadFiles = 0L
        var microsecUploadFiles = 0L
        var lastCloudAppChangeNumber = -1L

        microsecTotal = measureTime {
            val localAppChangeNumber = overrideLocalChangeNumber ?: steamInstance.changeNumbersDao.getByAppId(appInfo.id)?.changeNumber ?: -1

            val cachedFileList = steamInstance.fileChangeListsDao.getByAppId(appInfo.id)
            val cacheIsAbsentOrEmpty = cachedFileList == null || cachedFileList.userFileInfo.isEmpty()
            val changeNumber = if (!cacheIsAbsentOrEmpty && localAppChangeNumber >= 0) localAppChangeNumber else 0L
            val appFileListChange = steamCloud.getAppFileListChange(appInfo.id, changeNumber).await()

            val cloudAppChangeNumber = appFileListChange.currentChangeNumber
            lastCloudAppChangeNumber = cloudAppChangeNumber

            Timber.i("AppChangeNumber: $localAppChangeNumber -> $cloudAppChangeNumber")

            appFileListChange.printFileChangeList(appInfo)

            // retrieve existing user files from local storage
            val localUserFilesMap: Map<String, List<UserFileInfo>>
            val allLocalUserFiles: List<UserFileInfo>

            microsecInitCaches = measureTime {
                localUserFilesMap = getLocalUserFilesAsPrefixMap()
                allLocalUserFiles = localUserFilesMap.map { it.value }.flatten()
            }.inWholeMicroseconds

            val effectiveLocalChangeNumber = if (cacheIsAbsentOrEmpty && allLocalUserFiles.isNotEmpty()) {
                Timber.w("Cache absent/empty but local files exist — forcing full cloud fetch (storedCn=$localAppChangeNumber)")
                -1L
            } else {
                localAppChangeNumber
            }

            val backupBeforeOverwrite: suspend (AppFileChangeList, Boolean) -> Unit = { fileList, deleting ->
                try {
                    val context: Context? = steamInstance.applicationContext
                    val scanned = allLocalUserFiles.map { it.getAbsPath(prefixToPath).normalize() }.toSet()
                    val overwritten = fileList.files
                        .map { getFullFilePath(it, fileList).normalize() }
                        .filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                    if (context != null && (overwritten.isNotEmpty() || (deleting && scanned.isNotEmpty()))) {
                        val rootDirs = PathType.entries.mapNotNull { type ->
                            runCatching { type to Paths.get(prefixToPath(type.name)).normalize() }.getOrNull()
                        }
                        val extra = overwritten.filter { it !in scanned }.mapNotNull { path ->
                            rootDirs.filter { path.startsWith(it.second) }.maxByOrNull { it.second.nameCount }?.let { it.first to path }
                        }
                        val byRoot = allLocalUserFiles.groupBy({ it.root }, { it.getAbsPath(prefixToPath).normalize() }).toMutableMap()
                        extra.forEach { (root, path) -> byRoot[root] = byRoot[root].orEmpty() + path }
                        val roots = byRoot.map { (root, files) ->
                            CloudSaveBackupManager.BackupRoot(
                                id = root.name,
                                dir = File(prefixToPath(root.name)),
                                files = files.distinct().map { it.toFile() },
                            )
                        }
                        CloudSaveBackupManager.backup(context, CloudSaveBackupManager.PROVIDER_STEAM, appInfo.id.toString(), roots)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "Local save backup before cloud download failed for ${appInfo.id}")
                }
            }

            val downloadUserFiles: (CoroutineScope, Boolean) -> Deferred<PostSyncInfo?> = { parentScope, localMatchesLastSync ->
                parentScope.asyncIsolated {
                    Timber.i("Downloading cloud user files")

                    val fileList = if (appFileListChange.isOnlyDelta && !chromiumProfileSync && !localMatchesLastSync) {
                        Timber.i("Local files differ from the last sync, fetching the full cloud file list")
                        steamCloud.getAppFileListChange(appInfo.id, 0L).await()
                    } else {
                        appFileListChange
                    }

                    // delta responses list only CHANGED files, so diff-based "absence = deletion" would wipe unchanged
                    // files locally and never re-download them -- leveldb's CURRENT would vanish every round-trip.
                    // html5 deletes only the tombstoned files instead.
                    if (fileList.isOnlyDelta && chromiumProfileSync) {
                        microsecDeleteFiles = measureTime {
                            filesDeleted = fileList.files
                                .filter { it.persistState.number != 0 }
                                .count { Files.deleteIfExists(getFullFilePath(it, fileList)) }
                        }.inWholeMicroseconds
                    } else if (fileList.isOnlyDelta) {
                        backupBeforeOverwrite(fileList, false)
                    } else {
                    val remoteUserFiles = fileChangeListToUserFiles(fileList)
                    val filesDiff = getFilesDiff(remoteUserFiles, allLocalUserFiles).second
                    backupBeforeOverwrite(fileList, filesDiff.filesDeleted.isNotEmpty())
                    microsecDeleteFiles = measureTime {
                        var totalFilesDeleted = 0

                        filesDiff.filesDeleted.forEach {
                            val deleted = Files.deleteIfExists(it.getAbsPath(prefixToPath))
                            if (deleted) totalFilesDeleted++
                        }

                        filesDeleted = totalFilesDeleted
                    }.inWholeMicroseconds
                    }

                    microsecDownloadFiles = measureTime {
                        val downloadInfo = downloadFiles(fileList.files, fileList, parentScope).await()
                        filesDownloaded = downloadInfo.filesDownloaded
                        bytesDownloaded = downloadInfo.bytesDownloaded
                    }.inWholeMicroseconds

                    val updatedLocalFiles: Map<String, List<UserFileInfo>>
                    val hasLocalChanges: Boolean
                    microsecValidateState = measureTime {
                        updatedLocalFiles = getLocalUserFilesAsPrefixMap()
                        hasLocalChanges = hasHashConflicts(updatedLocalFiles, fileList)
                        filesManaged = updatedLocalFiles.size
                    }.inWholeMicroseconds

                    // var retries = 0

                    // do {
                    //     downloadFiles(appFileListChange, parentScope).await()
                    //     updatedLocalFiles = getLocalUserFilesAsPrefixMap()
                    //     hasLocalChanges =
                    //         hasHashConflicts(updatedLocalFiles, appFileListChange)
                    // } while (hasLocalChanges && retries++ < MAX_USER_FILE_RETRIES)
                    //

                    if (hasLocalChanges) {
                        Timber.e("Failed to download latest user files after $MAX_USER_FILE_RETRIES tries")

                        syncResult = SyncResult.DownloadFail

                        return@asyncIsolated PostSyncInfo(syncResult)
                    }

                    with(steamInstance) {
                        db.withTransaction {
                            fileChangeListsDao.insert(appInfo.id, updatedLocalFiles.map { it.value }.flatten())
                            changeNumbersDao.insert(appInfo.id, fileList.currentChangeNumber)
                        }
                    }
                    lastCloudAppChangeNumber = fileList.currentChangeNumber

                    return@asyncIsolated null
                }
            }

            val uploadUserFiles: (CoroutineScope, Boolean) -> Deferred<Unit> = { parentScope, forceAll ->
                parentScope.asyncIsolated {
                    Timber.i("Uploading local user files")

                    val fileChanges = steamInstance.fileChangeListsDao.getByAppId(appInfo.id).let {
                        // A rolled-back cloud counter can point at an older remote manifest even
                        // though our cached snapshot still matches disk. In that case Keep Local
                        // must re-submit every local file instead of producing an empty diff.
                        val baseline = if (forceAll) {
                            emptyList<UserFileInfo>()
                        } else {
                            it?.userFileInfo ?: emptyList()
                        }
                        val result = getFilesDiff(allLocalUserFiles, baseline)

                        result.second
                    }

                    uploadsRequired = fileChanges.filesCreated.isNotEmpty() || fileChanges.filesModified.isNotEmpty()

                    val uploadResult: UserFilesUploadResult

                    microsecUploadFiles = measureTime {
                        uploadResult = uploadFiles(fileChanges, parentScope).await()
                        filesUploaded = uploadResult.filesUploaded
                        bytesUploaded = uploadResult.bytesUploaded
                        uploadsCompleted = uploadsRequired && uploadResult.uploadBatchSuccess
                    }.inWholeMicroseconds

                    filesManaged = allLocalUserFiles.size

                    if (uploadResult.uploadBatchSuccess) {
                        lastCloudAppChangeNumber = uploadResult.appChangeNumber
                        with(steamInstance) {
                            db.withTransaction {
                                fileChangeListsDao.insert(appInfo.id, allLocalUserFiles)
                                changeNumbersDao.insert(appInfo.id, uploadResult.appChangeNumber)
                            }
                        }

                        staleCloudKeysToForget(
                            uploadedKeys = uploadedCloudKeys,
                            remoteKeys = appFileListChange.files.map { getRemoteFileName(it, appFileListChange) },
                            cachedFiles = cachedFileList?.userFileInfo.orEmpty(),
                            localFiles = allLocalUserFiles,
                            uploadRootsInUse = uploadRootsInUse,
                        ).forEach { remoteName ->
                            try {
                                val forgotten = forgetCloudFile(steamInstance.steamClient, appInfo.id, remoteName)
                                Timber.i("Forgot replaced cloud file $remoteName: $forgotten")
                            } catch (e: java.util.concurrent.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.w(e, "Failed to forget replaced cloud file $remoteName")
                            }
                        }
                    } else {
                        syncResult = SyncResult.UpdateFail

                        // Steam advances the cloud change number even when completeAppUploadBatch reports EResult.Fail,
                        // so every later launch is a conflict Keep Local can't clear, and a partial batch leaves cloud
                        // holding a mixed leveldb set. rebuilding the cache from the refetched manifest makes failed
                        // files re-upload next launch; orphans go too, since compaction already removed them locally.
                        if (chromiumProfileSync) runCatching {
                            val refreshed = steamCloud.getAppFileListChange(appInfo.id, 0L).await()
                            val remoteEntries = refreshed.files.filter { it.persistState.number == 0 }
                            val remoteByPath = remoteEntries.associate {
                                getFullFilePath(it, refreshed).toString().lowercase() to it.shaFile
                            }
                            val localByPath = allLocalUserFiles.associate {
                                it.getAbsPath(prefixToPath).toString().lowercase() to it.sha
                            }
                            val cloudOnlyKeys = remoteByPath.keys - localByPath.keys
                            val mismatchedShas = (localByPath.keys intersect remoteByPath.keys)
                                .count { !localByPath[it]!!.contentEquals(remoteByPath[it]) }

                            if (cloudOnlyKeys.isNotEmpty()) {
                                Timber.i("Upload-fail reconcile: deleting ${cloudOnlyKeys.size} cloud orphan(s)")
                                val orphanFilenames = remoteEntries
                                    .filter { getFullFilePath(it, refreshed).toString().lowercase() in cloudOnlyKeys }
                                    .map { getFilePrefixPath(it, refreshed) }
                                val permits = Semaphore(permits = 8)
                                coroutineScope {
                                    orphanFilenames.map { fname ->
                                        async {
                                            permits.withPermit {
                                                runCatching {
                                                    steamCloud.deleteFile(appInfo.id, fname, null).await()
                                                }.onFailure { Timber.w(it, "orphan delete failed for $fname") }
                                            }
                                        }
                                    }.awaitAll()
                                }
                            }

                            val cacheEntries = buildUploadFailCacheEntries(allLocalUserFiles, remoteByPath) {
                                it.getAbsPath(prefixToPath).toString().lowercase()
                            }
                            val localOnlyDropped = allLocalUserFiles.size - cacheEntries.size
                            Timber.i(
                                "Upload-fail reconcile: writing cache (${cacheEntries.size} entries, " +
                                    "$mismatchedShas sha-mismatch retained as cloud SHA for next-launch retry, " +
                                    "$localOnlyDropped local-only excluded for next-launch retry, " +
                                    "${cloudOnlyKeys.size} cloud orphan(s)) " +
                                    "to CN ${refreshed.currentChangeNumber}",
                            )
                            with(steamInstance) {
                                db.withTransaction {
                                    fileChangeListsDao.insert(appInfo.id, cacheEntries)
                                    changeNumbersDao.insert(appInfo.id, refreshed.currentChangeNumber)
                                }
                            }
                            // result stays UpdateFail: the upload did not land, so the user is told.
                        }.onFailure { e ->
                            Timber.e(e, "Upload-fail reconcile failed")
                        }
                    }
                }
            }

            // Download cloud files that were never synced to this device: present in the cloud
            // manifest but absent from both disk and the pre-sync cache. An upload-only sync (e.g.
            // Keep Local) advances our change number without downloading, orphaning cloud-only files.
            // A file in the cache but missing from disk was deleted locally — left out of "known" on
            // purpose so it propagates as a cloud delete rather than being resurrected. The pre-sync
            // cachedFileList is used (not a fresh read) so an upload earlier in this sync can't hide
            // such a delete. Callers run this only after any local upload, so a full local rescan is
            // then the correct cache snapshot.
            val reconcileNeverSyncedCloudFiles: (CoroutineScope) -> Deferred<Int> = { parentScope ->
                parentScope.asyncIsolated {
                    // Lowercased absolute paths, mirroring the silent-rehydrate comparison, since
                    // Steam Cloud and wine may disagree on case.
                    val knownKeys = (allLocalUserFiles + (cachedFileList?.userFileInfo ?: emptyList()))
                        .map { it.getAbsPath(prefixToPath).toString().lowercase() }
                        .toSet()
                    val neverSynced = appFileListChange.files.filter {
                        getFullFilePath(it, appFileListChange).toString().lowercase() !in knownKeys
                    }

                    if (neverSynced.isEmpty()) {
                        0
                    } else {
                        Timber.i("Reconcile: downloading ${neverSynced.size} never-synced cloud file(s) for ${appInfo.id}")
                        val downloadInfo = downloadFiles(neverSynced, appFileListChange, parentScope).await()
                        filesDownloaded += downloadInfo.filesDownloaded
                        bytesDownloaded += downloadInfo.bytesDownloaded
                        steamInstance.fileChangeListsDao.insert(appInfo.id, getLocalUserFilesAsPrefixMap().values.flatten())
                        downloadInfo.filesDownloaded
                    }
                }
            }

            if (effectiveLocalChangeNumber < cloudAppChangeNumber) {
                // our change number is less than the expected, meaning we are behind and
                // need to download the new user files, but first we should check that
                // the local user files are not conflicting with their respective change
                // number or else that would mean that the user made changes locally and
                // on a separate device and they must choose between the two
                microsecAcLaunch = measureTime {
                    var hasLocalChanges: Boolean

                    microsecAcPrepUserFiles = measureTime {
                        hasLocalChanges = steamInstance.fileChangeListsDao.getByAppId(appInfo.id)?.let {
                            getFilesDiff(allLocalUserFiles, it.userFileInfo).first
                        } == true
                    }.inWholeMicroseconds

                    val hasUncachedLocalFiles = cacheIsAbsentOrEmpty && allLocalUserFiles.isNotEmpty()
                    var rehydratedSilently = false
                    if (hasUncachedLocalFiles) {
                        // no cache but local files exist. before declaring conflict,
                        // check if local state is byte-identical to remote — this is
                        // the "cache-wiped by destructive migration, nothing actually
                        // changed" case and should be silent. key by absolute filesystem
                        // path: cloud stores files as (pathPrefixIndex, basename) while
                        // local scan stores filename as subdir-relative path with a
                        // single pattern prefix, so basename-only keys won't match for
                        // nested files.
                        // windows paths are case-insensitive; steam cloud and wine may
                        // disagree on case. lowercase the keys so content-identical
                        // files compare equal regardless.
                        val localByPath = allLocalUserFiles.associate {
                            it.getAbsPath(prefixToPath).toString().lowercase() to it.sha
                        }
                        val remoteByPath = appFileListChange.files.associate {
                            getFullFilePath(it, appFileListChange).toString().lowercase() to it.shaFile
                        }
                        val localMatchesRemote = localByPath.keys == remoteByPath.keys &&
                            localByPath.all { (path, sha) ->
                                sha.contentEquals(remoteByPath[path])
                            }

                        if (localMatchesRemote) {
                            Timber.i("Cache absent but local matches remote — rehydrating cache silently")
                            with(steamInstance) {
                                db.withTransaction {
                                    fileChangeListsDao.insert(appInfo.id, allLocalUserFiles)
                                    changeNumbersDao.insert(appInfo.id, cloudAppChangeNumber)
                                }
                            }
                            syncResult = SyncResult.UpToDate
                            filesManaged = allLocalUserFiles.size
                            rehydratedSilently = true
                        } else {
                            hasLocalChanges = true
                            conflictUfsVersion = CURRENT_UFS_PARSE_VERSION
                            remoteTimestamp = appFileListChange.files.map { it.timestamp.time }.maxOrNull() ?: 0L
                            localTimestamp = allLocalUserFiles.map { it.timestamp }.maxOrNull() ?: 0L
                        }
                    }

                    if (rehydratedSilently) {
                        // nothing to do — cache is now consistent with cloud
                    } else if (!hasLocalChanges) {
                        // we can safely download the new changes since no changes have been
                        // made locally

                        Timber.i("No local changes but new cloud user files")

                        downloadUserFiles(parentScope, true).await()?.let {
                            return@asyncIsolated it
                        }
                    } else {
                        Timber.i("Found local changes and new cloud user files, conflict resolution...")

                        when (preferredSave) {
                            SaveLocation.Local -> {
                                // overwrite remote save with the local one
                                uploadUserFiles(parentScope, false).await()
                                // Keep-Local is upload-only; without this, cloud-only files this
                                // device never had would be orphaned. Pull them down instead.
                                reconcileNeverSyncedCloudFiles(parentScope).await()
                            }

                            SaveLocation.Remote -> {
                                // overwrite local save with the remote one
                                downloadUserFiles(parentScope, false).await()?.let {
                                    return@asyncIsolated it
                                }
                            }

                            SaveLocation.None -> {
                                syncResult = SyncResult.Conflict
                                remoteTimestamp = appFileListChange.files.map { it.timestamp.time }.maxOrNull() ?: 0L
                                localTimestamp = allLocalUserFiles.map { it.timestamp }.maxOrNull() ?: 0L
                            }
                        }
                    }
                }.inWholeMicroseconds
            } else if (effectiveLocalChangeNumber == cloudAppChangeNumber) {
                // our app change numbers are the same so the file hashes should match
                // if they do not then that means we have new user files locally that
                // need uploading
                microsecAcExit = measureTime {
                    // var fileChanges: FileChanges? = null

                    val hasLocalChanges = cachedFileList
                        ?.let {
                            val result = getFilesDiff(allLocalUserFiles, it.userFileInfo)
                            // fileChanges = result.second
                            result.first
                        } == true

                    if (hasLocalChanges) {
                        Timber.i("Found local changes and no new cloud user files")

                        uploadUserFiles(parentScope, false).await()
                    }

                    // Equal change numbers normally mean "cloud has nothing new", but an earlier
                    // upload-only sync can leave cloud-only files that were never downloaded here.
                    // Reconcile after any upload (the two file sets are disjoint: never-synced files
                    // are by definition not on disk, so not local changes).
                    val downloaded = reconcileNeverSyncedCloudFiles(parentScope).await()

                    if (!hasLocalChanges) {
                        if (downloaded > 0) {
                            Timber.i("Downloaded $downloaded never-synced cloud file(s)")
                            syncResult = SyncResult.Success
                        } else {
                            Timber.i("No local changes and no new cloud user files, doing nothing...")
                            syncResult = SyncResult.UpToDate
                        }
                    }
                }.inWholeMicroseconds
            } else {
                // Steam can report an older counter after a server-side rollback or stale
                // manifest response. Do not dead-end launch with UnknownFail: identical files
                // only need the local counter repaired, while different files need the same
                // explicit Keep Local / Keep Remote choice as any other two-sided conflict.
                Timber.w("Local change number greater than cloud $localAppChangeNumber > $cloudAppChangeNumber")

                val localByPath = allLocalUserFiles.associate {
                    it.getAbsPath(prefixToPath).toString().lowercase() to it.sha
                }
                val remoteByPath = appFileListChange.files.associate {
                    getFullFilePath(it, appFileListChange).toString().lowercase() to it.shaFile
                }
                val localMatchesRemote = localByPath.keys == remoteByPath.keys &&
                    localByPath.all { (path, sha) -> sha.contentEquals(remoteByPath[path]) }

                if (localMatchesRemote) {
                    Timber.i("Cloud counter moved backwards but files match — repairing local sync state")
                    with(steamInstance) {
                        db.withTransaction {
                            fileChangeListsDao.insert(appInfo.id, allLocalUserFiles)
                            changeNumbersDao.insert(appInfo.id, cloudAppChangeNumber)
                        }
                    }
                    syncResult = SyncResult.UpToDate
                    filesManaged = allLocalUserFiles.size
                } else {
                    when (preferredSave) {
                        SaveLocation.Local -> {
                            uploadUserFiles(parentScope, true).await()
                            reconcileNeverSyncedCloudFiles(parentScope).await()
                        }

                        SaveLocation.Remote -> {
                            downloadUserFiles(parentScope, false).await()?.let {
                                return@asyncIsolated it
                            }
                        }

                        SaveLocation.None -> {
                            syncResult = SyncResult.Conflict
                            remoteTimestamp = appFileListChange.files.map { it.timestamp.time }.maxOrNull() ?: 0L
                            localTimestamp = allLocalUserFiles.map { it.timestamp }.maxOrNull() ?: 0L
                        }
                    }
                }
            }
        }.inWholeMicroseconds

        postSyncInfo = PostSyncInfo(
            syncResult = syncResult,
            conflictUfsVersion = conflictUfsVersion,
            remoteTimestamp = remoteTimestamp,
            localTimestamp = localTimestamp,
            uploadsRequired = uploadsRequired,
            uploadsCompleted = uploadsCompleted,
            filesUploaded = filesUploaded,
            filesDownloaded = filesDownloaded,
            filesDeleted = filesDeleted,
            filesManaged = filesManaged,
            hashCacheHits = hashCacheHits.get(),
            hashCacheMisses = hashCacheMisses.get(),
            bytesUploaded = bytesUploaded,
            bytesDownloaded = bytesDownloaded,
            microsecTotal = microsecTotal,
            microsecInitCaches = microsecInitCaches,
            microsecValidateState = microsecValidateState,
            microsecAcLaunch = microsecAcLaunch,
            microsecAcPrepUserFiles = microsecAcPrepUserFiles,
            microsecAcExit = microsecAcExit,
            // microsecBuildSyncList = microsecBuildSyncList,
            microsecDeleteFiles = microsecDeleteFiles,
            microsecDownloadFiles = microsecDownloadFiles,
            microsecUploadFiles = microsecUploadFiles,
        )

        // Write remotecache.vdf after successful sync
        if (syncResult == SyncResult.Success || syncResult == SyncResult.UpToDate) {
            try {
                val allFiles = getLocalUserFilesAsPrefixMap().values.flatten()

                writeRemoteCacheVdf(
                    appId = appInfo.id,
                    userdataPath = Paths.get(prefixToPath(PathType.SteamUserData.name)).parent,
                    changeNumber = lastCloudAppChangeNumber,
                    files = allFiles,
                    prefixToPath = prefixToPath,
                    syncState = 1, // 1 = syncing (matches Windows behavior)
                )
            } catch (e: Exception) {
                Timber.w(e, "Failed to write remotecache.vdf for app ${appInfo.id}")
            }
        }

        postSyncInfo
    }

    private suspend fun downloadSingleFile(
        appInfo: SteamApp,
        steamCloud: SteamCloud,
        hashCacheDao: SteamFileHashCacheDao,
        file: AppFileInfo,
        fileList: AppFileChangeList,
        getFilePrefixPath: (AppFileInfo, AppFileChangeList) -> String,
        getFullFilePath: (AppFileInfo, AppFileChangeList) -> Path,
        buildUrl: (Boolean, String, String) -> String,
        httpClient: okhttp3.OkHttpClient,
        totalRawBytes: Long,
        downloadedRawBytes: AtomicLong,
        lastReportedPercent: AtomicInteger,
        completedFiles: AtomicInteger,
        totalFiles: Int,
        progressMessage: (Int) -> String,
        onProgress: ((message: String, progress: Float) -> Unit)?, // invoked from IO thread
    ): UserFilesDownloadResult? {
        val prefixedPath = getFilePrefixPath(file, fileList)
        val actualFilePath = getFullFilePath(file, fileList)

        Timber.i("$prefixedPath -> $actualFilePath")

        val fileDownloadInfo = try {
            steamCloud.clientFileDownload(appInfo.id, prefixedPath).await()
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Failed to fetch download info for %s", prefixedPath)
            return null
        }

        if (fileDownloadInfo.urlHost.isEmpty()) {
            Timber.w("URL host of $prefixedPath was empty")
            return null
        }

        val httpUrl = with(fileDownloadInfo) {
            buildUrl(useHttps, urlHost, urlPath)
        }

        Timber.i("Downloading $httpUrl")

        val headers = Headers.headersOf(
            *fileDownloadInfo.requestHeaders
                .map { listOf(it.name, it.value) }
                .flatten()
                .toTypedArray(),
        )

        val request = Request.Builder()
            .url(httpUrl)
            .headers(headers)
            .build()

        val response = try {
            withTimeout(SteamService.requestTimeout) {
                httpClient.newCall(request).execute()
            }
        } catch (e: TimeoutCancellationException) {
            Timber.w(e, "Timed out downloading %s", actualFilePath)
            null
        } catch (e: SocketTimeoutException) {
            Timber.w("Could not download $actualFilePath: %s", e.message)
            null
        } catch (e: IOException) {
            Timber.w("Could not download $actualFilePath: %s", e.message)
            null
        }

        if (response == null) {
            return null
        }

        if (!response.isSuccessful) {
            Timber.w("File download of $prefixedPath was unsuccessful")
            response.close()
            return null
        }

        try {
            val totalFileSize = fileDownloadInfo.rawFileSize.toLong()

            val copyToFile: (InputStream) -> Boolean = { input ->
                Files.createDirectories(actualFilePath.parent)

                FileOutputStream(actualFilePath.toString()).use { fs ->
                    val totalBytesRead = input.copyTo(fs, 8 * 1024) { chunkBytes, _ ->
                        if (totalRawBytes > 0L) {
                            val currentPercent = (
                                downloadedRawBytes.addAndGet(chunkBytes) * 100 / totalRawBytes
                                ).toInt().coerceIn(0, 100)
                            while (true) {
                                val previousPercent = lastReportedPercent.get()
                                if (currentPercent <= previousPercent) break
                                if (lastReportedPercent.compareAndSet(previousPercent, currentPercent)) {
                                    onProgress?.invoke(
                                        progressMessage(completedFiles.get()),
                                        currentPercent / 100f,
                                    )
                                    break
                                }
                            }
                        }
                    }

                    // Preserve file timestamp from steamcloud, could fix game save loading, tested Skyrim
                    try {
                        fileDownloadInfo.timestamp.let { timestamp ->
                            val fileTime = FileTime.fromMillis(timestamp.time)
                            Files.setLastModifiedTime(actualFilePath, fileTime)
                        }
                    } catch (e: Exception) {
                        Timber.w("Failed to set lastModified for $actualFilePath: ${e.message}")
                    }

                    if (totalBytesRead != totalFileSize) {
                        Timber.w("Bytes read from stream of $prefixedPath does not match expected size")
                        return@use false
                    }
                    true
                }
            }

            val downloaded = withTimeout(SteamService.responseTimeout) {
                if (fileDownloadInfo.fileSize != fileDownloadInfo.rawFileSize) {
                    response.body?.byteStream()?.use { inputStream ->
                        ZipInputStream(inputStream).use { zipInput ->
                            val entry = zipInput.nextEntry

                            if (entry == null) {
                                Timber.w("Downloaded user file $prefixedPath has no zip entries")
                                return@withTimeout false
                            }

                            if (!copyToFile(zipInput)) return@withTimeout false

                            if (zipInput.nextEntry != null) {
                                Timber.e("Downloaded user file $prefixedPath has more than one zip entry")
                            }
                        }
                    } ?: return@withTimeout false
                } else {
                    response.body?.byteStream()?.use { inputStream ->
                        if (!copyToFile(inputStream)) return@withTimeout false
                    } ?: return@withTimeout false
                }
                true
            }

            if (!downloaded) {
                return null
            }

            val actualSize = Files.size(actualFilePath)
            if (actualSize != totalFileSize) {
                Timber.w("Downloaded size for $prefixedPath was $actualSize, expected $totalFileSize - skipping cache seed")
            } else {
                hashCacheDao.insert(
                    SteamFileHashCache(
                        appId = appInfo.id,
                        absPath = actualFilePath.pathString,
                        sizeBytes = actualSize,
                        mtimeMillis = Files.getLastModifiedTime(actualFilePath).toMillis(),
                        sha = streamingShaHash(actualFilePath),
                    ),
                )
            }

            val finishedFiles = completedFiles.incrementAndGet()
            val finalProgress = if (totalRawBytes > 0L) {
                (downloadedRawBytes.get().toFloat() / totalRawBytes).coerceIn(0f, 1f)
            } else {
                finishedFiles.toFloat() / totalFiles
            }
            onProgress?.invoke(progressMessage(finishedFiles), finalProgress)

            return UserFilesDownloadResult(1, fileDownloadInfo.rawFileSize.toLong())
        } catch (e: TimeoutCancellationException) {
            Timber.w(e, "Timed out downloading %s", actualFilePath)
            return null
        } catch (e: FileSystemException) {
            Timber.w("Could not download $actualFilePath: %s", e.message)
            return null
        } catch (e: SocketTimeoutException) {
            // Distinct from the outer SocketTimeoutException catch above: that one covers the
            // connection/response phase; this one covers a timeout during the streaming read.
            Timber.w("Could not download $actualFilePath: %s", e.message)
            return null
        } catch (e: IOException) {
            Timber.w("Could not download $actualFilePath: %s", e.message)
            return null
        } finally {
            response.close()
        }
    }

    private fun AppFileChangeList.printFileChangeList(appInfo: SteamApp) {
        with(this) {
            Timber.i(
                "GetAppFileListChange(${appInfo.id}):" +
                    "\n\tTotal Files: ${files.size}" +
                    "\n\tCurrent Change Number: $currentChangeNumber" +
                    "\n\tIs Only Delta: $isOnlyDelta" +
                    "\n\tApp BuildID Hwm: $appBuildIDHwm" +
                    "\n\tPath Prefixes: \n\t\t${pathPrefixes.joinToString("\n\t\t")}" +
                    "\n\tMachine Names: \n\t\t${machineNames.joinToString("\n\t\t")}" +
                    files.joinToString {
                        "\n\t${it.filename}:" +
                            "\n\t\tshaFile: ${it.shaFile}" +
                            "\n\t\ttimestamp: ${it.timestamp}" +
                            "\n\t\trawFileSize: ${it.rawFileSize}" +
                            "\n\t\tpersistState: ${it.persistState}" +
                            "\n\t\tplatformsToSync: ${it.platformsToSync}" +
                            "\n\t\tpathPrefixIndex: ${if (it.hasPathPrefixIndex) it.pathPrefixIndex.toString() else "<none>"}" +
                            "\n\t\tmachineNameIndex: ${if (it.hasMachineNameIndex) it.machineNameIndex.toString() else "<none>"}"
                    },
            )
        }
    }

    /**
     * Writes a remotecache.vdf file for the given app in the Steam userdata directory.
     * This file tracks Steam Cloud sync metadata for save files.
     *
     * @param appId The Steam app ID
     * @param userdataPath Path to the app-specific userdata directory (e.g., "userdata/steamid/appid/")
     * @param changeNumber Cloud change number (0 if not synced)
     * @param files List of UserFileInfo representing the synced files
     * @param prefixToPath Function to convert path prefix to absolute path
     * @param syncState Sync state: 0=unknown, 1=syncing, 2=pending, 3=synced
     */
    fun writeRemoteCacheVdf(
        appId: Int,
        userdataPath: Path,
        changeNumber: Long = 0,
        files: List<UserFileInfo>,
        prefixToPath: (String) -> String,
        syncState: Int = 1,
    ) {
        try {
            Files.createDirectories(userdataPath)

            val remoteCacheFile = userdataPath.resolve("remotecache.vdf")

            // Build VDF structure using KeyValue
            val root = KeyValue(appId.toString())
            root.children.add(KeyValue("ChangeNumber", changeNumber.toString()))
            root.children.add(KeyValue("OSType", EOSType.WinUnknown.code().toString())) // 0 = Windows

            // Create an entry for each file using the filename as the key
            // Sort files by their cloud path for consistent ordering
            files.sortedBy { fileInfo ->
                if (fileInfo.cloudPath.isBlank() || fileInfo.cloudPath == ".") {
                    fileInfo.filename
                } else {
                    "${fileInfo.cloudPath}/${fileInfo.filename}".replace("\\", "/")
                }.let { SteamUtils.substituteSteamIdPlaceholders(it) }
            }.forEach { fileInfo ->
                val fileSize = try {
                    Files.size(fileInfo.getAbsPath(prefixToPath))
                } catch (e: Exception) {
                    0L
                }

                val fileSha = fileInfo.sha.joinToString("") { "%02x".format(it) }
                val fileTimestamp = fileInfo.timestamp / 1000 // Convert to seconds

                // Use the cloud path (cloudPath + filename) as the key
                val cloudFilePath = if (fileInfo.cloudPath.isBlank() || fileInfo.cloudPath == ".") {
                    fileInfo.filename
                } else {
                    "${fileInfo.cloudPath}/${fileInfo.filename}".replace("\\", "/")
                }.let { SteamUtils.substituteSteamIdPlaceholders(it) }

                val fileEntry = KeyValue(cloudFilePath)
                fileEntry.children.add(KeyValue("root", "0"))
                fileEntry.children.add(KeyValue("size", fileSize.toString()))
                fileEntry.children.add(KeyValue("localtime", fileTimestamp.toString()))
                fileEntry.children.add(KeyValue("time", fileTimestamp.toString()))
                fileEntry.children.add(KeyValue("remotetime", fileTimestamp.toString()))
                fileEntry.children.add(KeyValue("sha", fileSha))
                fileEntry.children.add(KeyValue("syncstate", syncState.toString()))
                fileEntry.children.add(KeyValue("persiststate", "0"))
                fileEntry.children.add(KeyValue("platformstosync2", "-1"))

                root.children.add(fileEntry)
            }

            // Write to file
            root.saveToFile(remoteCacheFile.toFile(), false)

            Timber.i("Wrote remotecache.vdf for app $appId to ${remoteCacheFile.toAbsolutePath()}")
        } catch (e: Exception) {
            Timber.w(e, "Failed to write remotecache.vdf for app $appId")
        }
    }
}
