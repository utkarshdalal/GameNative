package app.gamenative.utils

import app.gamenative.data.libraryAppId
import app.gamenative.data.gameSource
import app.gamenative.service.store.StoreGames
import android.content.Context
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.data.LibraryItem
import app.gamenative.data.SteamApp
import app.gamenative.data.AppInfo
import app.gamenative.db.dao.AmazonGameDao
import app.gamenative.db.dao.AppInfoDao
import app.gamenative.db.dao.EpicGameDao
import app.gamenative.db.dao.GOGGameDao
import app.gamenative.db.dao.SteamAppDao
import app.gamenative.enums.AppType
import app.gamenative.enums.OSArch
import app.gamenative.events.AndroidEvent
import app.gamenative.inputcontrols.ControlProfileService
import app.gamenative.service.DownloadService
import app.gamenative.service.SteamService
import app.gamenative.service.amazon.AmazonConstants
import app.gamenative.service.amazon.AmazonService
import app.gamenative.service.epic.EpicConstants
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGConstants
import app.gamenative.service.gog.GOGService
import com.winlator.core.FileUtils
import com.winlator.xenvironment.ImageFs
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.pathString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber

object ContainerStorageManager {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface StorageManagerDaoEntryPoint {
        fun steamAppDao(): SteamAppDao
        fun appInfoDao(): AppInfoDao
        fun gogGameDao(): GOGGameDao
        fun epicGameDao(): EpicGameDao
        fun amazonGameDao(): AmazonGameDao
    }

    enum class Status {
        READY,
        NO_CONTAINER,
        GAME_FILES_MISSING,
        ORPHANED,
        UNREADABLE,
    }

    enum class MoveTarget {
        INTERNAL,
        EXTERNAL,
    }

    enum class StorageLocation {
        INTERNAL,
        EXTERNAL,
        UNKNOWN,
    }

    data class VolumeInfo(
        val label: String,
        val freeBytes: Long,
        val totalBytes: Long,
    )

    suspend fun getInternalVolumeInfo(context: Context): VolumeInfo? = withContext(Dispatchers.IO) {
        try {
            VolumeInfo(
                label = context.getString(R.string.storage_internal),
                freeBytes = StorageUtils.getAvailableSpace(context.dataDir.path),
                totalBytes = StorageUtils.getTotalSpace(context.dataDir.path),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Failed to query internal storage volume info")
            null
        }
    }

    suspend fun getExternalVolumeInfo(context: Context): VolumeInfo? = withContext(Dispatchers.IO) {
        if (!PrefManager.useExternalStorage) return@withContext null
        val externalPath = PrefManager.externalStoragePath
        if (externalPath.isBlank() || !File(externalPath).isDirectory) return@withContext null

        try {
            VolumeInfo(
                label = context.getString(R.string.storage_external),
                freeBytes = StorageUtils.getAvailableSpace(externalPath),
                totalBytes = StorageUtils.getTotalSpace(externalPath),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Failed to query external storage volume info")
            null
        }
    }

    data class Entry(
        val containerId: String,
        val displayName: String,
        val gameSource: GameSource? = null,
        val appId: String? = null,
        val iconUrl: String = "",
        val containerSizeBytes: Long,
        val gameInstallSizeBytes: Long? = null,
        val status: Status,
        val installPath: String? = null,
        val canUninstallGame: Boolean = false,
        val hasContainer: Boolean = true,
        // html5 only: html5 never uses the wine distribution dirs, while wine containers would need them
        // restored on the next launch.
        val canReclaimWineStorage: Boolean = false,
    ) {
        val combinedSizeBytes: Long?
            get() = when {
                gameInstallSizeBytes != null -> gameInstallSizeBytes + containerSizeBytes
                hasContainer -> containerSizeBytes
                else -> null
            }
    }

    private data class ResolvedGame(
        val name: String?,
        val installPath: String? = null,
        val iconUrl: String = "",
        val known: Boolean,
    )

    private data class InstalledGame(
        val appId: String,
        val displayName: String,
        val gameSource: GameSource,
        val installPath: String,
        val iconUrl: String = "",
        val installSizeBytes: Long? = null,
    )

    suspend fun loadEntries(context: Context): List<Entry> = withContext(Dispatchers.IO) {
        val homeDir = File(ImageFs.find(context).rootDir, "home")
        val prefix = "${ImageFs.USER}-"
        val dirs = homeDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith(prefix) }
            .orEmpty()
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            StorageManagerDaoEntryPoint::class.java,
        )
        val installedGames = loadInstalledGames(context, entryPoint)
        val claimedInstallPaths = installedGames.values
            .mapNotNull { it.installPath?.let(::normalizePath) }
            .toSet()

        Timber.tag("ContainerStorageManager").i(
            "Scanning storage inventory in %s (%d container dirs, %d installed games)",
            homeDir.absolutePath,
            dirs.size,
            installedGames.size,
        )

        val containerEntries = dirs.map { dir ->
            buildContainerEntry(context, dir, prefix, installedGames, claimedInstallPaths)
        }
        val coveredInstalledIds = containerEntries
            .mapTo(mutableSetOf()) { normalizeContainerId(it.containerId) }

        val installedOnlyEntries = installedGames.values
            .filterNot { coveredInstalledIds.contains(it.appId) }
            .map { installedGame -> buildInstalledOnlyEntry(installedGame) }

        val entries = attachGameSizeToFirstRowPerInstallPath(containerEntries + installedOnlyEntries)
            .sortedWith(compareByDescending<Entry> { it.combinedSizeBytes ?: 0L }.thenBy { it.displayName.lowercase() })

        Timber.tag("ContainerStorageManager").i(
            "Loaded %d storage entries (%d ready, %d no container, %d missing files, %d orphaned, %d unreadable)",
            entries.size,
            entries.count { it.status == Status.READY },
            entries.count { it.status == Status.NO_CONTAINER },
            entries.count { it.status == Status.GAME_FILES_MISSING },
            entries.count { it.status == Status.ORPHANED },
            entries.count { it.status == Status.UNREADABLE },
        )

        entries
    }

    /**
     * Fast single-game lookup for the per-game "Move Game" dialog: resolves just this game's
     * container entry without the full-storage inventory and without a recursive size walk,
     * so the dialog can open instantly.
     *
     * @return the entry, or null when the game has no container and no installed record.
     */
    suspend fun findEntryForGame(context: Context, appId: String): Entry? =
        withContext(Dispatchers.IO) {
            if (appId.isBlank()) return@withContext null
            val normalizedAppId = normalizeContainerId(appId)
            val prefix = "${ImageFs.USER}-"
            val homeDir = File(ImageFs.find(context).rootDir, "home")
            // Home dirs are listed once (no per-entry size walk); duplicate containers
            // like `STEAM_123(1)` resolve to the same normalized id as the primary dir.
            val containerDir = homeDir.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith(prefix) }
                ?.firstOrNull { normalizeContainerId(it.name.removePrefix(prefix)) == normalizedAppId }
            val entryPoint = EntryPointAccessors.fromApplication(
                context.applicationContext,
                StorageManagerDaoEntryPoint::class.java,
            )
            val installedGames = loadInstalledGames(context, entryPoint)
            if (containerDir != null) {
                val claimedInstallPaths = installedGames.values
                    .mapNotNull { it.installPath?.let(::normalizePath) }
                    .toSet()
                buildContainerEntry(
                    context = context,
                    dir = containerDir,
                    prefix = prefix,
                    installedGames = installedGames,
                    claimedInstallPaths = claimedInstallPaths,
                    measureSize = false,
                )
            } else {
                installedGames[normalizedAppId]?.let { buildInstalledOnlyEntry(it) }
            }
        }

    fun isExternalStorageConfigured(): Boolean {
        return PrefManager.useExternalStorage &&
            PrefManager.externalStoragePath.isNotBlank() &&
            File(PrefManager.externalStoragePath).exists()
    }

    fun getStorageLocation(context: Context, entry: Entry): StorageLocation {
        val installPath = entry.installPath ?: return StorageLocation.UNKNOWN
        val gameSource = entry.gameSource ?: detectGameSource(normalizeContainerId(entry.containerId)) ?: return StorageLocation.UNKNOWN
        return getStorageLocation(context, gameSource, installPath)
    }

    fun canMoveToExternal(context: Context, entry: Entry): Boolean {
        return canMoveGame(entry) &&
            isExternalStorageConfigured() &&
            getStorageLocation(context, entry) == StorageLocation.INTERNAL
    }

    fun canMoveToInternal(context: Context, entry: Entry): Boolean {
        return canMoveGame(entry) &&
            getStorageLocation(context, entry) == StorageLocation.EXTERNAL
    }

    /**
     * Move a game's install folder to another storage location.
     *
     * NOT a transaction: on failure the game may be left partially moved
     * (files on the target, source removed or incomplete). Callers must
     * treat [Result.failure] as "state unknown — verify before retrying".
     */
    suspend fun moveGameAtomic(
        context: Context,
        entry: Entry,
        target: MoveTarget,
        onProgressUpdate: (currentFile: String, fileProgress: Float, movedFiles: Int, totalFiles: Int) -> Unit,
        targetRootOverride: String? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val normalizedContainerId = normalizeContainerId(entry.containerId)
        val gameSource = entry.gameSource ?: detectGameSource(normalizedContainerId)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown game source"))

        if (!canMoveGame(entry)) {
            return@withContext Result.failure(IllegalArgumentException("This game cannot be moved"))
        }
        if (target == MoveTarget.EXTERNAL && targetRootOverride.isNullOrBlank() && !isExternalStorageConfigured()) {
            return@withContext Result.failure(IllegalStateException("External storage is not enabled"))
        }

        val sourceDir = File(entry.installPath.orEmpty())
        if (!sourceDir.exists() || !sourceDir.isDirectory) {
            return@withContext Result.failure(IllegalArgumentException("Game install folder does not exist"))
        }

        val hasTargetOverride = !targetRootOverride.isNullOrBlank()
        val currentLocation = getStorageLocation(context, gameSource, sourceDir.absolutePath)
        when (target) {
            // P1 #14: with an explicit target drive the game may already be on external storage
            // (volume → volume moves). The legacy single-external check only applies without
            // an override; picking the game's current drive is a no-op (samePath below).
            MoveTarget.EXTERNAL -> if (!hasTargetOverride && currentLocation != StorageLocation.INTERNAL) {
                return@withContext Result.failure(IllegalStateException("Game is not stored internally"))
            }

            MoveTarget.INTERNAL -> if (!hasTargetOverride && currentLocation != StorageLocation.EXTERNAL) {
                return@withContext Result.failure(IllegalStateException("Game is not stored externally"))
            }
        }

        val targetRoot = targetRootOverride?.trim()?.takeIf { it.isNotBlank() }
            ?.let { path ->
                val root = File(path)
                if (!root.exists()) {
                    return@withContext Result.failure(IllegalStateException("Selected drive is not available: $path"))
                }
                // P1 #13: an override is a raw volume root — apply the provider layout so
                // moved games stay discoverable (e.g. <volume>/Steam/steamapps/common/<game>).
                storeLayoutRoot(gameSource, path)
            }
            ?: resolveTargetInstallRoot(context, gameSource, target)
            ?: return@withContext Result.failure(IllegalArgumentException("Unsupported game source"))
        val targetDir = File(targetRoot, sourceDir.name)

        if (samePath(sourceDir, targetDir)) {
            return@withContext Result.success(Unit)
        }
        if (targetDir.exists()) {
            return@withContext Result.failure(
                IllegalStateException("Destination already exists: ${targetDir.absolutePath}"),
            )
        }

        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            StorageManagerDaoEntryPoint::class.java,
        )

        val steamGameId = if (gameSource == GameSource.STEAM) {
            extractGameId(normalizedContainerId)
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid Steam game id"))
        } else {
            null
        }
        val gogGame = if (gameSource == GameSource.GOG) {
            val gameId = extractGameId(normalizedContainerId)?.toString()
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid GOG game id"))
            entryPoint.gogGameDao().getById(gameId)
                ?: return@withContext Result.failure(IllegalStateException("GOG game not found in database"))
        } else {
            null
        }
        val epicGame = if (gameSource == GameSource.EPIC) {
            val gameId = extractGameId(normalizedContainerId)
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid Epic game id"))
            entryPoint.epicGameDao().getById(gameId)
                ?: return@withContext Result.failure(IllegalStateException("Epic game not found in database"))
        } else {
            null
        }
        val amazonGame = if (gameSource == GameSource.AMAZON) {
            val gameId = extractGameId(normalizedContainerId)
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid Amazon game id"))
            entryPoint.amazonGameDao().getByAppId(gameId)
                ?: return@withContext Result.failure(IllegalStateException("Amazon game not found in database"))
        } else {
            null
        }

        // P1 #62: hide-UI-only is not enough — a move started from an already-open dialog still
        // races the GOG downloader, which streams into the install dir and writes its original
        // installPath back to the DB on finalize (GOGDownloadManager). If finalize lands after the
        // move commits the target path, the DB points at a removed source folder. Reject at
        // execution time so the guard holds regardless of how the move was initiated.
        if (gameSource == GameSource.GOG) {
            val gogDownloadInfo = extractGameId(normalizedContainerId)?.toString()
                ?.let { GOGService.getDownloadInfo(it) }
            if (gogDownloadInfo != null &&
                (gogDownloadInfo.isActive() || gogDownloadInfo.isPostInstallSyncing())
            ) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "This game is being downloaded or updated; wait for it to finish before moving",
                    ),
                )
            }
        }

        Timber.tag("ContainerStorageManager").i(
            "Moving game %s from %s to %s",
            entry.containerId,
            sourceDir.absolutePath,
            targetDir.absolutePath,
        )

        val moveResult = StorageUtils.moveDirectory(
            sourceDir = sourceDir.absolutePath,
            targetDir = targetDir.absolutePath,
            onProgressUpdate = onProgressUpdate,
        )
        if (moveResult.isFailure) {
            return@withContext moveResult
        }

        val installSize = entry.gameInstallSizeBytes ?: StorageUtils.getFolderSize(targetDir.absolutePath)
        when (gameSource) {
            GameSource.STEAM -> {
                steamGameId?.let { PluviaApp.events.emitJava(AndroidEvent.LibraryInstallStatusChanged(it, GameSource.STEAM)) }
            }

            GameSource.GOG -> {
                gogGame?.let {
                    entryPoint.gogGameDao().update(it.copy(installPath = targetDir.absolutePath, installSize = installSize))
                }
            }

            GameSource.EPIC -> {
                epicGame?.let {
                    entryPoint.epicGameDao().update(it.copy(installPath = targetDir.absolutePath, installSize = installSize))
                }
            }

            GameSource.AMAZON -> {
                amazonGame?.let {
                    entryPoint.amazonGameDao().markAsInstalled(it.productId, targetDir.absolutePath, installSize, it.versionId)
                }
            }

            GameSource.CUSTOM_GAME -> {
                return@withContext Result.failure(UnsupportedOperationException("Custom games are not supported"))
            }

            else -> extractGameId(normalizedContainerId)?.let { StoreGames.updateInstallPath(it, targetDir.absolutePath) }
        }

        // WebViewContainer.installPath is baked at fingerprint time. left stale, the moved game fails to load
        // and opt-in re-runs with a NEW slug, hence a NEW origin, and the user's saves appear reset.
        // slug by appId, not store install path, so this doesn't depend on the store DB update landing first.
        runCatching {
            val containerConfig = File(
                File(ImageFs.find(context).rootDir, "home"),
                "${ImageFs.USER}-$normalizedContainerId/.container",
            )
            if (readConfig(containerConfig)?.optString("runtime") != com.winlator.container.Container.RUNTIME_WEBVIEW) {
                return@runCatching
            }
            val slug = app.gamenative.html5.host.WebViewScreenViewModel.slugFromAppId(normalizedContainerId)
            if (slug != null) {
                val existing = app.gamenative.runtime.WebViewContainer.load(slug)
                if (existing != null && existing.installPath != targetDir.absolutePath) {
                    app.gamenative.runtime.WebViewContainer.save(
                        slug,
                        existing.copy(installPath = targetDir.absolutePath),
                    )
                    Timber.tag("ContainerStorageManager").i(
                        "Updated html5 sidecar installPath: slug=%s old=%s new=%s",
                        slug,
                        existing.installPath,
                        targetDir.absolutePath,
                    )
                }
            }
        }.onFailure {
            Timber.tag("ContainerStorageManager").w(
                it,
                "Failed to update html5 sidecar installPath for %s — game will fail to launch in html5 path",
                normalizedContainerId,
            )
        }

        Timber.tag("ContainerStorageManager").i(
            "Moved game %s successfully to %s",
            entry.containerId,
            targetDir.absolutePath,
        )

        Result.success(Unit)
    }

    suspend fun removeContainer(context: Context, containerId: String): Boolean = withContext(Dispatchers.IO) {
        val homeDir = File(ImageFs.find(context).rootDir, "home")
        val containerDir = File(homeDir, "${ImageFs.USER}-$containerId")
        if (!containerDir.exists()) {
            Timber.tag("ContainerStorageManager").w("Remove requested for missing container: %s", containerId)
            return@withContext false
        }

        Timber.tag("ContainerStorageManager").i(
            "Removing container %s at %s (exists=%s)",
            containerId,
            containerDir.absolutePath,
            containerDir.exists(),
        )

        // this path bypasses ContainerUtils.deleteContainer, so repeat its html5 cleanup here. MUST run
        // before the container dir and JSON dir go: the runtime and profileId are read from them.
        val runtime = readConfig(File(containerDir, ".container"))?.optString("runtime")
        if (runtime == com.winlator.container.Container.RUNTIME_WEBVIEW) {
            ContainerUtils.deleteHtml5Leftovers(context, normalizeContainerId(containerId))
        }

        val deleted = try {
            FileUtils.delete(containerDir)
        } catch (e: Exception) {
            Timber.tag("ContainerStorageManager").e(e, "Failed to delete container directory: %s", containerId)
            false
        }

        if (deleted) {
            relinkActiveSymlinkIfNeeded(homeDir, containerDir)
            runCatching { ControlProfileService.deleteWorkingProfilesForContainer(context, containerId) }
                .onFailure { Timber.tag("ContainerStorageManager").w(it, "Unable to remove control profiles for %s", containerId) }
            Timber.tag("ContainerStorageManager").i("Removed container %s successfully", containerId)
        } else {
            Timber.tag("ContainerStorageManager").w("Container removal reported failure for %s", containerId)
        }

        deleted
    }

    // wipes drive_c's wine distribution dirs (~1-1.5GB), which ImageFsInstaller restores on the next first
    // boot. user data (drive_c/users, ProgramData, Steam/userdata) is preserved. returns bytes reclaimed.
    suspend fun reclaimWineStorage(context: Context, containerId: String): Result<Long> = withContext(Dispatchers.IO) {
        val normalizedId = normalizeContainerId(containerId)
        val homeDir = File(ImageFs.find(context).rootDir, "home")
        val containerDir = File(homeDir, "${ImageFs.USER}-$normalizedId")
        val runtime = com.winlator.container.Container.normalizeRuntime(
            readConfig(File(containerDir, ".container"))?.optString("runtime"),
        )
        if (runtime != com.winlator.container.Container.RUNTIME_WEBVIEW) {
            Timber.tag("ContainerStorageManager").w("Reclaim refused for %s — not a webview container", normalizedId)
            return@withContext Result.success(0L)
        }
        val driveC = File(containerDir, ".wine/drive_c")
        if (!driveC.exists() || !driveC.isDirectory) {
            Timber.tag("ContainerStorageManager").i(
                "Reclaim skipped for %s — drive_c absent (wine prefix never initialized)",
                normalizedId,
            )
            return@withContext Result.success(0L)
        }

        val targets = listOf("windows", "Program Files", "Program Files (x86)")
            .map { File(driveC, it) }
            .filter { it.exists() && it.isDirectory }

        if (targets.isEmpty()) {
            Timber.tag("ContainerStorageManager").i(
                "Reclaim no-op for %s — nothing to reclaim",
                normalizedId,
            )
            return@withContext Result.success(0L)
        }

        var totalBytes = 0L
        for (target in targets) {
            // Steam/userdata is Steam Cloud's local-save cache; wiping it risks data loss if cloud is stale.
            val preserveUserdata = target.name == "Program Files (x86)" &&
                File(target, "Steam/userdata").isDirectory
            val bytes = if (preserveUserdata) {
                deleteExceptSteamUserdata(target)
            } else {
                val s = runCatching { StorageUtils.getFolderSize(target.absolutePath) }.getOrDefault(0L)
                val deleted = runCatching { FileUtils.delete(target) }
                    .onFailure {
                        Timber.tag("ContainerStorageManager").w(it, "Failed to delete %s", target.absolutePath)
                    }
                    .getOrDefault(false)
                if (deleted) s else 0L
            }
            if (bytes > 0L) {
                totalBytes += bytes
                Timber.tag("ContainerStorageManager").i(
                    "Reclaimed %s from %s",
                    StorageUtils.formatBinarySize(bytes),
                    target.absolutePath,
                )
            }
        }

        // makes the next wine launch a first boot, so ImageFsInstaller restores the dirs we just wiped.
        runCatching {
            val container = ContainerUtils.getContainer(context, normalizedId)
            container.putExtra("appVersion", null)
            container.saveData()
        }.onFailure {
            Timber.tag("ContainerStorageManager").w(
                it,
                "Failed to clear appVersion for %s — next launch will skip imagefs restore, container will be unbootable",
                normalizedId,
            )
        }

        Timber.tag("ContainerStorageManager").i(
            "Reclaimed total %s from %s wine prefix",
            StorageUtils.formatBinarySize(totalBytes),
            normalizedId,
        )
        Result.success(totalBytes)
    }

    suspend fun uninstallGameAndContainer(context: Context, entry: Entry): Result<Unit> = withContext(Dispatchers.IO) {
        val normalizedContainerId = normalizeContainerId(entry.containerId)
        val gameSource = detectGameSource(normalizedContainerId)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown game source"))
        val gameId = extractGameId(normalizedContainerId)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid container id"))

        Timber.tag("ContainerStorageManager").i(
            "Uninstalling game+container for %s (source=%s, gameId=%d, displayName=%s, hasContainer=%s)",
            entry.containerId,
            gameSource,
            gameId,
            entry.displayName,
            entry.hasContainer,
        )

        try {
            val result = when (gameSource) {
                GameSource.STEAM -> {
                    val deleted = SteamService.deleteApp(gameId)
                    if (!deleted) {
                        Result.failure(Exception("Failed to uninstall Steam game"))
                    } else {
                        if (entry.hasContainer) {
                            removeContainer(context, entry.containerId)
                        }
                        PluviaApp.events.emitJava(AndroidEvent.LibraryInstallStatusChanged(gameId, GameSource.STEAM))
                        Result.success(Unit)
                    }
                }

                GameSource.GOG -> {
                    val result = GOGService.deleteGame(
                        context,
                        LibraryItem(
                            appId = normalizedContainerId,
                            name = entry.displayName,
                            gameSource = GameSource.GOG,
                        ),
                    )
                    if (result.isSuccess && entry.hasContainer) removeContainer(context, entry.containerId)
                    result
                }

                GameSource.EPIC -> {
                    val result = EpicService.deleteGame(context, gameId)
                    if (result.isSuccess && entry.hasContainer) removeContainer(context, entry.containerId)
                    result
                }

                GameSource.AMAZON -> {
                    val productId = AmazonService.getProductIdByAppId(gameId)
                        ?: return@withContext Result.failure(Exception("Amazon product id not found"))
                    val result = AmazonService.deleteGame(context, productId)
                    if (result.isSuccess && entry.hasContainer) removeContainer(context, entry.containerId)
                    result
                }

                GameSource.CUSTOM_GAME -> Result.failure(UnsupportedOperationException("Custom games are not supported"))

                else -> {
                    val result = StoreGames.uninstall(context, gameId)
                    if (result.isSuccess && entry.hasContainer) removeContainer(context, entry.containerId)
                    result
                }
            }

            if (result.isSuccess) {
                Timber.tag("ContainerStorageManager").i("Uninstall game+container succeeded for %s", entry.containerId)
            } else {
                Timber.tag("ContainerStorageManager").w(
                    "Uninstall game+container failed for %s: %s",
                    entry.containerId,
                    result.exceptionOrNull()?.message,
                )
            }

            result
        } catch (e: Exception) {
            Timber.tag("ContainerStorageManager").e(e, "Failed to uninstall game and container: %s", entry.containerId)
            Result.failure(e)
        }
    }

    private suspend fun loadInstalledGames(
        context: Context,
        entryPoint: StorageManagerDaoEntryPoint,
    ): Map<String, InstalledGame> {
        val installedGames = linkedMapOf<String, InstalledGame>()

        runCatching {
            loadSteamInstalledGames(entryPoint.steamAppDao(), entryPoint.appInfoDao())
        }.onSuccess { games ->
            games.forEach { installedGames[it.appId] = it }
        }.onFailure { e ->
            Timber.tag("ContainerStorageManager").w(e, "Failed to load installed Steam games")
        }

        runCatching {
            entryPoint.gogGameDao().getAllAsList()
                .asSequence()
                .filter { it.isInstalled && it.installPath.isNotBlank() }
                .mapNotNull { game ->
                    val installDir = File(game.installPath)
                    if (!installDir.exists()) return@mapNotNull null
                    InstalledGame(
                        appId = "${GameSource.GOG.name}_${game.id}",
                        displayName = game.title.ifBlank { game.id },
                        gameSource = GameSource.GOG,
                        installPath = installDir.absolutePath,
                        iconUrl = game.iconUrl.ifEmpty { game.imageUrl },
                        installSizeBytes = game.installSize.takeIf { it > 0L },
                    )
                }
                .toList()
        }.onSuccess { games ->
            games.forEach { installedGames[it.appId] = it }
        }.onFailure { e ->
            Timber.tag("ContainerStorageManager").w(e, "Failed to load installed GOG games")
        }

        runCatching {
            entryPoint.epicGameDao().getAllAsList()
                .asSequence()
                .filter { it.isInstalled && it.installPath.isNotBlank() }
                .mapNotNull { game ->
                    val installDir = File(game.installPath)
                    if (!installDir.exists()) return@mapNotNull null
                    InstalledGame(
                        appId = "${GameSource.EPIC.name}_${game.id}",
                        displayName = game.title.ifBlank { game.appName.ifBlank { game.id.toString() } },
                        gameSource = GameSource.EPIC,
                        installPath = installDir.absolutePath,
                        iconUrl = game.iconUrl,
                        installSizeBytes = game.installSize.takeIf { it > 0L },
                    )
                }
                .toList()
        }.onSuccess { games ->
            games.forEach { installedGames[it.appId] = it }
        }.onFailure { e ->
            Timber.tag("ContainerStorageManager").w(e, "Failed to load installed Epic games")
        }

        runCatching {
            entryPoint.amazonGameDao().getAllAsList()
                .asSequence()
                .filter { it.isInstalled && it.installPath.isNotBlank() }
                .mapNotNull { game ->
                    val installDir = File(game.installPath)
                    if (!installDir.exists()) return@mapNotNull null
                    InstalledGame(
                        appId = "${GameSource.AMAZON.name}_${game.appId}",
                        displayName = game.title.ifBlank { game.productId },
                        gameSource = GameSource.AMAZON,
                        installPath = installDir.absolutePath,
                        iconUrl = game.artUrl,
                        installSizeBytes = game.installSize.takeIf { it > 0L },
                    )
                }
                .toList()
        }.onSuccess { games ->
            games.forEach { installedGames[it.appId] = it }
        }.onFailure { e ->
            Timber.tag("ContainerStorageManager").w(e, "Failed to load installed Amazon games")
        }

        StoreGames.all.value
            .filter { it.isInstalled && it.installPath.isNotBlank() && File(it.installPath).exists() }
            .forEach { game ->
                installedGames[game.libraryAppId()] = InstalledGame(
                    appId = game.libraryAppId(),
                    displayName = game.title.ifBlank { game.productId },
                    gameSource = game.gameSource(),
                    installPath = File(game.installPath).absolutePath,
                    iconUrl = game.iconUrl,
                    installSizeBytes = game.installSize.takeIf { it > 0L },
                )
            }

        runCatching {
            CustomGameScanner.scanAsLibraryItems(query = "")
                .mapNotNull { item ->
                    val folderPath = CustomGameScanner.getFolderPathFromAppId(item.appId) ?: return@mapNotNull null
                    val folder = File(folderPath)
                    if (!folder.exists() || !folder.isDirectory) return@mapNotNull null
                    InstalledGame(
                        appId = item.appId,
                        displayName = item.name.ifBlank { folder.name },
                        gameSource = GameSource.CUSTOM_GAME,
                        installPath = folder.absolutePath,
                        iconUrl = item.clientIconUrl,
                    )
                }
        }.onSuccess { games ->
            games.forEach { installedGames[it.appId] = it }
        }.onFailure { e ->
            Timber.tag("ContainerStorageManager").w(e, "Failed to load installed Custom games")
        }

        return installedGames
    }

    private suspend fun loadSteamInstalledGames(steamAppDao: SteamAppDao, appInfoDao: AppInfoDao): List<InstalledGame> {
        val appInfosById = appInfoDao.getAll().associateBy { it.id }
        val recoveredAppInfos = mutableListOf<AppInfo>()

        val ownerByPath = steamAppDao.getAllOwnedAppsAsList()
            .mapNotNull { app -> resolveSteamInstallPath(app)?.let { app to it } }
            .groupBy { (_, path) -> normalizePath(path) }
            .mapValues { (_, group) ->
                group.minWith(
                    compareBy(
                        { (app, _) -> if (app.type == AppType.game) 0 else 1 },
                        { (app, _) -> if (appInfosById[app.id]?.downloadedDepots?.isNotEmpty() == true) 0 else 1 },
                        { (app, _) -> app.id },
                    ),
                )
            }

        val installedGames = ownerByPath.values.map { (app, installPath) ->
            val appInfo = appInfosById[app.id]
            val installSizeBytes = estimateSteamInstallSize(app)
                ?: appInfo?.recoveredInstallSizeBytes?.takeIf { it > 0L }
                ?: getDirectorySizeIfPresent(installPath)?.also { recoveredSizeBytes ->
                    buildRecoveredSteamInstallSizeAppInfo(appInfo, app.id, recoveredSizeBytes)?.let { updatedAppInfo ->
                        recoveredAppInfos += updatedAppInfo
                    }
                    Timber.tag("ContainerStorageManager").i(
                        "Recovered and cached on-disk Steam size for %s (%s) because installed depot metadata is unavailable",
                        app.id,
                        installPath,
                    )
                }
            InstalledGame(
                appId = "${GameSource.STEAM.name}_${app.id}",
                displayName = app.name.ifBlank { app.id.toString() },
                gameSource = GameSource.STEAM,
                installPath = installPath,
                iconUrl = app.clientIconUrl.takeIf { app.clientIconHash.isNotEmpty() }.orEmpty(),
                installSizeBytes = installSizeBytes,
            )
        }

        if (recoveredAppInfos.isNotEmpty()) {
            appInfoDao.insertAll(recoveredAppInfos)
        }

        return installedGames
    }

    private fun resolveSteamInstallPath(app: SteamApp): String? {
        val installNames = listOf(
            SteamService.getAppDirName(app),
            app.name,
        )
            .filter { SteamService.isSafeAppDirName(it) }
            .distinct()

        if (installNames.isEmpty()) return null

        val searchRoots = buildList {
            add(SteamService.internalAppInstallPath)
            add(SteamService.externalAppInstallPath)
            addAll(
                DownloadService.externalVolumePaths.map { volumePath ->
                    Paths.get(volumePath, "Steam", "steamapps", "common").toString()
                },
            )
        }
            .distinct()

        return searchRoots.asSequence()
            .flatMap { root -> installNames.asSequence().map { name -> File(root, name) } }
            .firstOrNull { it.exists() && it.isDirectory }
            ?.absolutePath
    }

    private suspend fun buildContainerEntry(
        context: Context,
        dir: File,
        prefix: String,
        installedGames: Map<String, InstalledGame>,
        claimedInstallPaths: Set<String>,
        measureSize: Boolean = true,
    ): Entry {
        val containerId = dir.name.removePrefix(prefix)
        val normalizedContainerId = normalizeContainerId(containerId)
        val installedGame = installedGames[normalizedContainerId]
        val gameSource = installedGame?.gameSource ?: detectGameSource(normalizedContainerId)
        // Recursive size walks over big installs take seconds; callers that only need
        // identity/paths (e.g. the per-game Move dialog) skip the measurement.
        val containerSizeBytes = if (measureSize) getContainerDirectorySize(dir.toPath()) else 0L
        val configFile = File(dir, ".container")

        val config = readConfig(configFile)
        if (config == null) {
            return Entry(
                containerId = containerId,
                displayName = installedGame?.displayName ?: containerId,
                gameSource = gameSource,
                appId = installedGame?.appId ?: normalizedContainerId.takeIf { gameSource != null },
                iconUrl = installedGame?.iconUrl.orEmpty(),
                containerSizeBytes = containerSizeBytes,
                gameInstallSizeBytes = resolveInstallSizeBytes(installedGame?.installSizeBytes),
                status = Status.UNREADABLE,
                installPath = installedGame?.installPath,
                canUninstallGame = installedGame != null && installedGame.gameSource != GameSource.CUSTOM_GAME,
                hasContainer = true,
            )
        }

        val resolved = installedGame?.toResolvedGame() ?: run {
            val gameId = extractGameId(normalizedContainerId)
            if (gameSource != null && gameId != null) {
                resolveGame(context, gameSource, gameId, normalizedContainerId)
            } else {
                null
            }
        }

        val installPath = resolved?.installPath?.takeIf { it.isNotBlank() }
        val installPathOwnedByOtherApp = installedGame == null &&
            installPath != null &&
            normalizePath(installPath) in claimedInstallPaths
        val displayName = installedGame?.displayName?.takeIf { it.isNotBlank() }
            ?: resolved?.name?.takeIf { it.isNotBlank() }
            ?: config.optString("name", "").takeIf { it.isNotBlank() }
            ?: containerId

        val status = when {
            installedGame != null -> Status.READY
            installPathOwnedByOtherApp -> Status.ORPHANED
            resolved == null || !resolved.known -> Status.ORPHANED
            installPath.isNullOrBlank() -> Status.GAME_FILES_MISSING
            !File(installPath).exists() -> Status.GAME_FILES_MISSING
            else -> Status.READY
        }

        val gameInstallSizeBytes = if (status == Status.READY) {
            resolveInstallSizeBytes(installedGame?.installSizeBytes)
        } else {
            null
        }

        val runtime = config.optString("runtime", com.winlator.container.Container.RUNTIME_WINE)
        val isWebviewRuntime = runtime.equals(com.winlator.container.Container.RUNTIME_WEBVIEW, ignoreCase = true)
        val canReclaimWineStorage = isWebviewRuntime && hasReclaimableWineDirs(dir)

        return Entry(
            containerId = containerId,
            displayName = displayName,
            gameSource = gameSource,
            appId = installedGame?.appId ?: normalizedContainerId.takeIf { gameSource != null },
            iconUrl = installedGame?.iconUrl ?: resolved?.iconUrl.orEmpty(),
            containerSizeBytes = containerSizeBytes,
            gameInstallSizeBytes = gameInstallSizeBytes,
            status = status,
            installPath = installPath,
            canUninstallGame = (status == Status.READY || status == Status.GAME_FILES_MISSING) &&
                gameSource != null && gameSource != GameSource.CUSTOM_GAME,
            hasContainer = true,
            canReclaimWineStorage = canReclaimWineStorage,
        )
    }

    /**
     * Duplicate containers (`GOG_123(1)`) and products sharing one install directory each
     * resolve to the same game bytes. Keep the size on one row per install path, preferring
     * the container whose id has no duplicate suffix, so rows add up to the summary total.
     */
    internal fun attachGameSizeToFirstRowPerInstallPath(entries: List<Entry>): List<Entry> {
        val ownerIndexes = entries.withIndex()
            .filter { (_, entry) -> entry.gameInstallSizeBytes != null && !entry.installPath.isNullOrBlank() }
            .groupBy { (_, entry) -> normalizePath(entry.installPath!!) }
            .values
            .map { group ->
                group.firstOrNull { (_, entry) -> entry.containerId == normalizeContainerId(entry.containerId) } ?: group.first()
            }
            .mapTo(mutableSetOf()) { it.index }

        return entries.mapIndexed { index, entry ->
            if (entry.gameInstallSizeBytes == null || entry.installPath.isNullOrBlank() || index in ownerIndexes) {
                entry
            } else {
                entry.copy(gameInstallSizeBytes = null)
            }
        }
    }

    private suspend fun deleteExceptSteamUserdata(pfx86: File): Long {
        var freed = 0L
        val children = pfx86.listFiles() ?: return 0L
        for (child in children) {
            if (child.name == "Steam") continue
            val s = runCatching { StorageUtils.getFolderSize(child.absolutePath) }.getOrDefault(0L)
            val ok = runCatching { FileUtils.delete(child) }
                .onFailure { Timber.tag("ContainerStorageManager").w(it, "Failed to delete %s", child.absolutePath) }
                .getOrDefault(false)
            if (ok) freed += s
        }
        val steam = File(pfx86, "Steam").takeIf { it.isDirectory } ?: return freed
        val steamChildren = steam.listFiles() ?: return freed
        for (child in steamChildren) {
            if (child.name == "userdata") continue
            val s = runCatching { StorageUtils.getFolderSize(child.absolutePath) }.getOrDefault(0L)
            val ok = runCatching { FileUtils.delete(child) }
                .onFailure { Timber.tag("ContainerStorageManager").w(it, "Failed to delete %s", child.absolutePath) }
                .getOrDefault(false)
            if (ok) freed += s
        }
        return freed
    }

    // Program Files (x86)/ is recreated by Steam Cloud writing Steam/userdata, so it only counts when
    // something OTHER than Steam/userdata is inside.
    private fun hasReclaimableWineDirs(containerDir: File): Boolean {
        val driveC = File(containerDir, ".wine/drive_c")
        if (!driveC.isDirectory) return false
        if (File(driveC, "windows").isDirectory) return true
        if (File(driveC, "Program Files").isDirectory) return true
        val pfx86 = File(driveC, "Program Files (x86)")
        if (!pfx86.isDirectory) return false
        val children = pfx86.listFiles() ?: return false
        if (children.any { it.name != "Steam" }) return true
        val steam = File(pfx86, "Steam").takeIf { it.isDirectory } ?: return false
        val steamChildren = steam.listFiles() ?: return false
        return steamChildren.any { it.name != "userdata" }
    }

    private fun buildInstalledOnlyEntry(
        installedGame: InstalledGame,
    ): Entry {
        return Entry(
            containerId = installedGame.appId,
            displayName = installedGame.displayName,
            gameSource = installedGame.gameSource,
            appId = installedGame.appId,
            iconUrl = installedGame.iconUrl,
            containerSizeBytes = 0L,
            gameInstallSizeBytes = resolveInstallSizeBytes(installedGame.installSizeBytes),
            status = Status.NO_CONTAINER,
            installPath = installedGame.installPath,
            canUninstallGame = installedGame.gameSource != GameSource.CUSTOM_GAME,
            hasContainer = false,
        )
    }

    fun canMoveGame(entry: Entry): Boolean {
        return (entry.status == Status.READY || entry.status == Status.NO_CONTAINER) &&
            entry.gameSource != null &&
            entry.gameSource != GameSource.CUSTOM_GAME &&
            !entry.installPath.isNullOrBlank()
    }

    /**
     * Provider folder layout under a raw volume root, so a game moved onto [volumeRoot]
     * lands where its store looks for games and stays discoverable/reversible.
     *
     * Every supported source has a layout: the explicit branches mirror the per-store
     * install dirs, and the fallback `<root>/<SOURCE_NAME>/games` matches both
     * [StoreGames.externalRoot] and [inferExternalInstallRoot], so EA/Ubisoft (and any
     * future store source) moved onto a drive are recognised as external installs again
     * instead of landing in the raw volume root and reading back as UNKNOWN.
     */
    private fun storeLayoutRoot(gameSource: GameSource, volumeRoot: String): String {
        return when (gameSource) {
            GameSource.STEAM -> Paths.get(volumeRoot, "Steam", "steamapps", "common").pathString
            GameSource.GOG -> Paths.get(volumeRoot, "GOG", "games", "common").pathString
            GameSource.EPIC -> Paths.get(volumeRoot, "Epic", "games").pathString
            GameSource.AMAZON -> Paths.get(volumeRoot, "Amazon", "games").pathString
            else -> Paths.get(volumeRoot, gameSource.name, "games").pathString
        }
    }

    private fun resolveTargetInstallRoot(context: Context, gameSource: GameSource, target: MoveTarget): String? {
        return when (gameSource) {
            GameSource.STEAM -> when (target) {
                MoveTarget.INTERNAL -> SteamService.internalAppInstallPath
                MoveTarget.EXTERNAL -> SteamService.externalAppInstallPath
            }

            GameSource.GOG -> when (target) {
                MoveTarget.INTERNAL -> GOGConstants.internalGOGGamesPath
                MoveTarget.EXTERNAL -> GOGConstants.externalGOGGamesPath
            }

            GameSource.EPIC -> when (target) {
                MoveTarget.INTERNAL -> EpicConstants.internalEpicGamesPath(context)
                MoveTarget.EXTERNAL -> EpicConstants.externalEpicGamesPath()
            }

            GameSource.AMAZON -> when (target) {
                MoveTarget.INTERNAL -> AmazonConstants.internalAmazonGamesPath(context)
                MoveTarget.EXTERNAL -> AmazonConstants.externalAmazonGamesPath()
            }

            GameSource.CUSTOM_GAME -> null

            else -> when (target) {
                MoveTarget.INTERNAL -> StoreGames.internalRoot(context, gameSource).path
                MoveTarget.EXTERNAL -> StoreGames.externalRoot(gameSource).path
            }
        }
    }

    /**
     * True when [installPath] resolves to a removable/external volume. Defaults to
     * false on any resolution failure so callers fall back to internal-storage behavior.
     */
    fun isOnExternalStorage(context: Context, gameSource: GameSource, installPath: String): Boolean =
        runCatching { getStorageLocation(context, gameSource, installPath) == StorageLocation.EXTERNAL }
            .getOrDefault(false)

    fun getStorageLocation(context: Context, gameSource: GameSource, installPath: String): StorageLocation {
        val normalizedPath = normalizePath(installPath)

        val internalRoots = when (gameSource) {
            GameSource.STEAM -> listOf(SteamService.internalAppInstallPath)
            GameSource.GOG -> listOf(GOGConstants.internalGOGGamesPath)
            GameSource.EPIC -> listOf(EpicConstants.internalEpicGamesPath(context))
            GameSource.AMAZON -> listOf(AmazonConstants.internalAmazonGamesPath(context))
            GameSource.CUSTOM_GAME -> emptyList()
            else -> listOf(StoreGames.internalRoot(context, gameSource).path)
        }

        if (internalRoots.any { root -> isPathWithin(normalizedPath, root) }) {
            return StorageLocation.INTERNAL
        }

        val externalRoots = buildList {
            when (gameSource) {
                GameSource.STEAM -> {
                    if (PrefManager.externalStoragePath.isNotBlank()) {
                        add(SteamService.externalAppInstallPath)
                    }
                    addAll(
                        DownloadService.externalVolumePaths.map { volumePath ->
                            Paths.get(volumePath, "Steam", "steamapps", "common").toString()
                        },
                    )
                }

                GameSource.GOG -> if (PrefManager.externalStoragePath.isNotBlank()) add(GOGConstants.externalGOGGamesPath)
                GameSource.EPIC -> if (PrefManager.externalStoragePath.isNotBlank()) add(EpicConstants.externalEpicGamesPath())
                GameSource.AMAZON -> if (PrefManager.externalStoragePath.isNotBlank()) add(AmazonConstants.externalAmazonGamesPath())
                GameSource.CUSTOM_GAME -> Unit
                else -> if (PrefManager.externalStoragePath.isNotBlank()) add(StoreGames.externalRoot(gameSource).path)
            }

            inferExternalInstallRoot(gameSource, normalizedPath)?.let(::add)
        }
            .filter { it.isNotBlank() }
            .distinct()

        if (externalRoots.any { root -> isPathWithin(normalizedPath, root) }) {
            return StorageLocation.EXTERNAL
        }

        return StorageLocation.UNKNOWN
    }

    private fun inferExternalInstallRoot(gameSource: GameSource, installPath: String): String? {
        val expectedRootSegments = when (gameSource) {
            GameSource.STEAM -> listOf("Steam", "steamapps", "common")
            GameSource.GOG -> listOf("GOG", "games", "common")
            GameSource.EPIC -> listOf("Epic", "games")
            GameSource.AMAZON -> listOf("Amazon", "games")
            GameSource.CUSTOM_GAME -> emptyList()
            else -> listOf(gameSource.name, "games")
        }
        if (expectedRootSegments.isEmpty()) return null

        val candidateRoot = File(installPath).parentFile?.path?.let(::normalizePath) ?: return null
        return candidateRoot.takeIf { pathEndsWithSegments(it, expectedRootSegments) }
    }

    private fun pathEndsWithSegments(path: String, expectedSegments: List<String>): Boolean {
        val normalizedPath = runCatching { Paths.get(path) }.getOrNull() ?: return false
        if (normalizedPath.nameCount < expectedSegments.size) return false

        return expectedSegments.indices.all { index ->
            normalizedPath.getName(normalizedPath.nameCount - expectedSegments.size + index).toString() == expectedSegments[index]
        }
    }

    private fun samePath(first: File, second: File): Boolean {
        return normalizePath(first.path) == normalizePath(second.path)
    }

    private fun isPathWithin(path: String, root: String): Boolean {
        if (root.isBlank()) return false
        val normalizedRoot = normalizePath(root)
        return path == normalizedRoot || path.startsWith(normalizedRoot + File.separator)
    }

    private fun normalizePath(path: String): String {
        return runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }
    }

    private fun InstalledGame.toResolvedGame(): ResolvedGame = ResolvedGame(
        name = displayName,
        installPath = installPath,
        iconUrl = iconUrl,
        known = true,
    )

    private fun resolveInstallSizeBytes(persistedSize: Long?): Long? {
        return persistedSize?.takeIf { it > 0L }
    }

    private fun estimateSteamInstallSize(app: SteamApp): Long? {
        val installedDepotIds = SteamService.getInstalledDepotsOf(app.id).orEmpty().toSet()
        if (installedDepotIds.isEmpty()) return null

        return app.depots.values
            .filter { depot -> installedDepotIds.contains(depot.depotId) }
            .sumOf { depot -> depot.manifests["public"]?.size ?: depot.manifests.values.firstOrNull()?.size ?: 0L }
            .takeIf { it > 0L }
    }

    private fun getDirectorySizeIfPresent(path: String): Long? {
        val dir = File(path)
        if (!dir.exists() || !dir.isDirectory) return null
        return getContainerDirectorySize(dir.toPath()).takeIf { it > 0L }
    }

    private fun buildRecoveredSteamInstallSizeAppInfo(
        existingAppInfo: AppInfo?,
        appId: Int,
        recoveredSizeBytes: Long,
    ): AppInfo? {
        if (recoveredSizeBytes <= 0L || existingAppInfo?.recoveredInstallSizeBytes == recoveredSizeBytes) return null

        return existingAppInfo?.copy(
            isDownloaded = true,
            recoveredInstallSizeBytes = recoveredSizeBytes,
        )
    }

    private fun readConfig(configFile: File): JSONObject? {
        if (!configFile.exists() || !configFile.isFile) return null
        return try {
            val content = configFile.readText().trim()
            if (content.isEmpty()) null else JSONObject(content)
        } catch (e: Exception) {
            Timber.tag("ContainerStorageManager").w(e, "Failed to read config: ${configFile.absolutePath}")
            null
        }
    }

    internal fun getContainerDirectorySize(root: Path): Long = StorageUtils.directorySizeOnDisk(root)

    internal fun normalizeContainerId(containerId: String): String = containerId.substringBefore("(")

    internal fun detectGameSource(containerId: String): GameSource? = GameSource.fromContainerId(containerId)

    internal fun extractGameId(containerId: String): Int? = containerId.substringAfterLast('_').toIntOrNull()

    private fun resolveGame(
        context: Context,
        gameSource: GameSource,
        gameId: Int,
        normalizedContainerId: String,
    ): ResolvedGame {
        return when (gameSource) {
            GameSource.STEAM -> {
                val app = SteamService.getAppInfoOf(gameId)
                ResolvedGame(
                    name = app?.name,
                    installPath = SteamService.getAppDirPath(gameId),
                    iconUrl = app?.clientIconUrl?.takeIf { app.clientIconHash.isNotEmpty() }.orEmpty(),
                    known = app != null,
                )
            }

            GameSource.CUSTOM_GAME -> {
                val folderPath = CustomGameScanner.getFolderPathFromAppId(normalizedContainerId)
                ResolvedGame(
                    name = folderPath?.let { File(it).name },
                    installPath = folderPath,
                    iconUrl = if (folderPath != null) {
                        LibraryItem(appId = normalizedContainerId, gameSource = GameSource.CUSTOM_GAME).clientIconUrl
                    } else {
                        ""
                    },
                    known = folderPath != null,
                )
            }

            GameSource.GOG -> {
                val game = GOGService.getGOGGameOf(gameId.toString())
                ResolvedGame(
                    name = game?.title,
                    installPath = game?.installPath,
                    iconUrl = game?.iconUrl?.ifEmpty { game.imageUrl }.orEmpty(),
                    known = game != null,
                )
            }

            GameSource.EPIC -> {
                val game = EpicService.getEpicGameOf(gameId)
                ResolvedGame(
                    name = game?.title,
                    installPath = game?.installPath,
                    iconUrl = game?.iconUrl.orEmpty(),
                    known = game != null,
                )
            }

            GameSource.AMAZON -> {
                val productId = AmazonService.getProductIdByAppId(gameId)
                val game = productId?.let { AmazonService.getAmazonGameOf(it) }
                ResolvedGame(
                    name = game?.title,
                    installPath = game?.installPath,
                    iconUrl = game?.artUrl.orEmpty(),
                    known = game != null,
                )
            }

            else -> {
                val game = StoreGames.game(gameId)
                ResolvedGame(
                    name = game?.title,
                    installPath = game?.installPath?.ifEmpty { null },
                    iconUrl = game?.iconUrl.orEmpty(),
                    known = game != null,
                )
            }
        }
    }

    private fun relinkActiveSymlinkIfNeeded(homeDir: File, deletedContainerDir: File) {
        val activeLink = File(homeDir, ImageFs.USER)
        val pointsToDeleted = runCatching {
            activeLink.exists() && activeLink.canonicalFile == deletedContainerDir.canonicalFile
        }.getOrDefault(false)

        if (!pointsToDeleted) return

        runCatching {
            activeLink.delete()
            homeDir.listFiles()
                ?.firstOrNull { it.isDirectory && it.name.startsWith("${ImageFs.USER}-") }
                ?.let { fallback ->
                    FileUtils.symlink("./${fallback.name}", activeLink.path)
                }
        }.onFailure {
            Timber.tag("ContainerStorageManager").w(it, "Failed to relink active container symlink")
        }
    }
}
