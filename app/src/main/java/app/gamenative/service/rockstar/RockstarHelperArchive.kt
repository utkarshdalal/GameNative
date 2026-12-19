package app.gamenative.service.rockstar

import android.content.Context
import app.gamenative.BuildConfig
import app.gamenative.NetworkMonitor
import app.gamenative.service.HelperVersions
import app.gamenative.service.SteamService
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import timber.log.Timber

/** Versioned helper cache. Does not overwrite game executables, mods, INIs or credentials. */
object RockstarHelperArchive {
    /** The build this app was released with. The download server may name a newer one, see [HelperVersions]. */
    const val VERSION = "20261211"
    const val SIGNIN_SHIM = "rockstar-signin-shim.js"
    private const val HELPER = "rgschost"

    /** The newest Social Club build a helper has signed in with, unless the server names a later one. */
    private const val SOCIAL_CLUB_VERIFIED = "2.4.0.319"
    private val required = setOf(
        "rgscstub.exe", "scpatch.dll", "bink2w64.dll",
        "rgscstub32.exe", "scpatch32.dll", "binkw32.dll",
        "SocialClubD3D12Renderer.dll", "SocialClubVulkanLayer.dll", SIGNIN_SHIM,
    )

    @Volatile private var served: Pair<File, HelperVersions.Entry>? = null

    private fun served(filesDir: File): HelperVersions.Entry =
        served?.takeIf { it.first == filesDir }?.second
            ?: HelperVersions.read(filesDir, HELPER, BuildConfig.VERSION_CODE, VERSION).also { served = filesDir to it }

    fun version(filesDir: File): String = served(filesDir).release?.version ?: VERSION

    fun socialClubVerified(filesDir: File): String = served(filesDir).settings["socialClubVerified"] ?: SOCIAL_CLUB_VERIFIED

    private fun directory(filesDir: File, version: String) = File(filesDir, "rockstar/rgschost-$version")

    fun directory(filesDir: File) = directory(filesDir, version(filesDir))

    /** The store-neutral account link in the sign-in script; archives without it serve Steam copies only. */
    const val EPIC_CAPABILITY_MARKER = "window.gnLinkExternal"

    private val epicCapable = ConcurrentHashMap<String, Boolean>()

    /** Whether the extracted helper can sign in Epic copies; read from its sign-in script once per extracted folder. */
    fun supportsEpicCopies(filesDir: File): Boolean {
        val dir = installedDirectory(filesDir) ?: return false
        return epicCapable.getOrPut(dir.path) {
            runCatching { File(dir, SIGNIN_SHIM).readText().contains(EPIC_CAPABILITY_MARKER) }.getOrDefault(false)
        }
    }

    /** Detect the installed Rockstar SDK/metadata, not the publisher or a guessed app-ID list. */
    fun usesRockstar(gameDir: File): Boolean = candidates(gameDir).any(::holdsTitle)

    fun titleDir(installDir: File): File = candidates(installDir).firstOrNull(::holdsTitle) ?: installDir

    private fun candidates(installDir: File): List<File> {
        if (!installDir.isDirectory) return emptyList()
        return listOf(installDir) + installDir.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name.lowercase() }
    }

    private fun holdsTitle(dir: File): Boolean {
        val names = dir.listFiles().orEmpty().associateBy { it.name.lowercase() }
        val metadata = names["title.rgl"]
        if (metadata != null && runCatching {
                metadata.inputStream().use { input ->
                    val magic = ByteArray(4)
                    input.read(magic) == 4 && magic.contentEquals(byteArrayOf(82, 71, 76, 77))
                }
            }.getOrDefault(false)
        ) return true
        return listOf("socialclub.dll", "socialclub64.dll").any { names[it]?.isFile == true }
    }

    fun isReady(filesDir: File): Boolean = isComplete(directory(filesDir))

    private fun isComplete(dir: File): Boolean = required.all { File(dir, it).isFile }

    /**
     * The helper to launch with: the served or compiled version's cache, or, when neither could be
     * downloaded yet, the newest complete one already extracted.
     */
    fun installedDirectory(filesDir: File): File? =
        directory(filesDir).takeIf(::isComplete)
            ?: directory(filesDir, VERSION).takeIf(::isComplete)
            ?: File(filesDir, "rockstar").listFiles().orEmpty()
                .filter { it.isDirectory && isComplete(it) }
                .mapNotNull { dir -> versionOrder(dir.name)?.let { dir to it } }
                .maxWithOrNull { x, y -> HelperVersions.compare(x.second, y.second) }
                ?.first

    /** Folder versions are a date with an optional same-day build number: 20261122 < 20261122.1 < 20261122.10. */
    internal fun versionOrder(folderName: String): Pair<Long, Long>? =
        folderName.removePrefix("rgschost-").takeIf { it.length < folderName.length }?.let(HelperVersions::order)

    suspend fun downloadAndExtract(context: Context, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val filesDir = context.filesDir
        val online = NetworkMonitor.hasInternet.value
        if (online) {
            HelperVersions.refresh(filesDir)
            served = null
        }
        val wanted = listOf(served(filesDir).release ?: HelperVersions.Release(VERSION, null), HelperVersions.Release(VERSION, null))
            .distinctBy { it.version }
        var failure: Exception? = null
        for (release in wanted) {
            val target = directory(filesDir, release.version)
            if (isComplete(target)) return@withContext target
            val archive = File(filesDir, "rgschost-${release.version}.tzst")
            if (!archive.isFile && !online) continue
            try {
                if (!archive.isFile) SteamService.fetchFileWithFallback(archive.name, archive, context, onProgress)
                if (release.sha256 != null && HelperVersions.sha256(archive) != release.sha256) {
                    archive.delete()
                    error("Rockstar helper ${release.version} does not match its published hash")
                }
                return@withContext extract(target) { archive.inputStream() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Timber.w(e, "Rockstar helper %s unavailable", release.version)
                failure = e
            }
        }
        val previous = installedDirectory(filesDir)
        if (previous != null) {
            Timber.i("Rockstar helper %s not ready, using %s", wanted.first().version, previous.name)
            return@withContext previous
        }
        throw failure ?: IllegalStateException("Rockstar helper archive is missing")
    }

    internal fun install(archive: File, filesDir: File): File {
        check(archive.isFile) { "Rockstar helper archive is missing" }
        return ensureExtracted(filesDir) { archive.inputStream() }
    }

    fun ensureExtracted(filesDir: File, openArchive: () -> InputStream): File =
        extract(directory(filesDir), openArchive)

    /** Extract once per version; a cache with every required file present is used as is. */
    @Synchronized
    private fun extract(target: File, openArchive: () -> InputStream): File {
        if (isComplete(target)) return target
        check(target.isDirectory || target.mkdirs()) { "Cannot create Rockstar helper cache" }
        openArchive().use { raw ->
            ZstdCompressorInputStream(raw).use { zstd ->
                TarArchiveInputStream(zstd).use { tar ->
                    while (true) {
                        val entry = tar.nextTarEntry ?: break
                        if (!entry.isFile) continue
                        val name = File(entry.name).name
                        if (name.isEmpty() || name == "." || name == "..") continue
                        File(target, name).outputStream().use { tar.copyTo(it) }
                    }
                }
            }
        }
        check(isComplete(target)) { "Rockstar helper archive is incomplete" }
        return target
    }
}
