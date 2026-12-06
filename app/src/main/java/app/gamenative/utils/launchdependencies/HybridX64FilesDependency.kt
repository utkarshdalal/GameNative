package app.gamenative.utils.launchdependencies

import android.content.Context
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.service.SteamService
import app.gamenative.ui.screen.support.SupportGameFiles
import app.gamenative.utils.LOADING_PROGRESS_UNKNOWN
import com.winlator.container.Container
import com.winlator.core.FileUtils
import com.winlator.core.TarCompressorUtils
import com.winlator.xenvironment.components.LinuxFexHybrid
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * The x86-64 side of a hybrid launch, from the app's download host into `linuxfex-hybrid`:
 * the runtime archive (FEX, root filesystem, Vulkan bridge, x86-64 dlls), checked against its
 * pinned hash, and the x86-64 Wine built from the container's Proton commit.
 */
object HybridX64FilesDependency : LaunchDependency {
    private const val TAG = "HybridX64Files"

    override fun appliesTo(container: Container, gameSource: GameSource, gameId: Int): Boolean =
        LinuxFexHybrid.isEnabled(container)

    override fun isSatisfied(context: Context, container: Container, gameSource: GameSource, gameId: Int): Boolean {
        val protonDir = protonDir(context, container)
        val commit = LinuxFexHybrid.wineCommit(protonDir) ?: return false
        return isArm64ec(container) &&
            LinuxFexHybrid.isRuntimeInstalled(context.filesDir) &&
            LinuxFexHybrid.isWineInstalled(context.filesDir, commit) &&
            missing(context, protonDir, commit).isEmpty()
    }

    override fun getLoadingMessage(context: Context, container: Container, gameSource: GameSource, gameId: Int): String =
        context.getString(R.string.downloading)

    override suspend fun install(
        context: Context,
        container: Container,
        callbacks: LaunchDependencyCallbacks,
        gameSource: GameSource,
        gameId: Int,
    ) = withContext(Dispatchers.IO) {
        val filesDir = context.filesDir
        val protonDir = protonDir(context, container)
        val commit = LinuxFexHybrid.wineCommit(protonDir)
        if (commit == null || !isArm64ec(container) || !LinuxFexHybrid.isSupportedProton(protonDir)) {
            Timber.tag(TAG).w("%s (%s) cannot route processes", container.wineVersion, protonDir)
            throw IllegalStateException(context.getString(R.string.anticheat_wine_unsupported))
        }
        if (!LinuxFexHybrid.isRuntimeInstalled(filesDir)) {
            callbacks.setLoadingProgress(0f)
            installRuntime(context, callbacks.setLoadingProgress)
        }
        if (!LinuxFexHybrid.isWineInstalled(filesDir, commit)) {
            callbacks.setLoadingProgress(0f)
            installWine(context, commit, callbacks.setLoadingProgress)
        }
        val missing = missing(context, protonDir, commit)
        if (missing.isNotEmpty()) {
            Timber.tag(TAG).e("Missing after install: %s", missing)
            // the next launch downloads again whichever archive should have held a missing file
            val wineDir = LinuxFexHybrid.wineDir(filesDir, commit).path + File.separator
            val root = LinuxFexHybrid.root(filesDir).path + File.separator
            if (missing.any { it.startsWith(wineDir) }) File(wineDir, LinuxFexHybrid.WINE_COMPLETE).delete()
            if (missing.any { it.startsWith(root) && !it.startsWith(wineDir) }) LinuxFexHybrid.runtimeMarker(filesDir).delete()
            throw IllegalStateException(context.getString(R.string.anticheat_incomplete))
        }
        callbacks.setLoadingProgress(1f)
    }

    private fun protonDir(context: Context, container: Container): File =
        BionicSteamAssetsDependency.wineInstallDir(context, container)

    private fun isArm64ec(container: Container): Boolean =
        container.containerVariant.equals(Container.BIONIC, ignoreCase = true) &&
            container.wineVersion.contains("arm64ec", ignoreCase = true)

    private fun missing(context: Context, protonDir: File, commit: String): List<String> =
        LinuxFexHybrid.missing(
            LinuxFexHybrid.layout(context.filesDir, File(context.applicationInfo.nativeLibraryDir), commit),
            protonDir,
            false,
        )

    private suspend fun download(context: Context, name: String, dest: File, onProgress: (Float) -> Unit) {
        try {
            SteamService.fetchFileWithFallback(name, dest, context, onProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Download of %s failed", name)
            throw IllegalStateException(context.getString(R.string.anticheat_download_failed), e)
        }
    }

    private suspend fun installRuntime(context: Context, onProgress: (Float) -> Unit) {
        val root = LinuxFexHybrid.root(context.filesDir)
        root.mkdirs()
        val archive = File(root, LinuxFexHybrid.RUNTIME_ARCHIVE)
        try {
            download(context, LinuxFexHybrid.RUNTIME_ARCHIVE, archive, onProgress)
            onProgress(LOADING_PROGRESS_UNKNOWN)
            val sha256 = SupportGameFiles.sha256(archive)
            if (!sha256.equals(LinuxFexHybrid.RUNTIME_SHA256, ignoreCase = true)) {
                Timber.tag(TAG).e("%s has sha256 %s", LinuxFexHybrid.RUNTIME_ARCHIVE, sha256)
                throw IllegalStateException(context.getString(R.string.anticheat_download_failed))
            }
            extractRuntime(context, root, archive)
        } finally {
            archive.delete()
        }
    }

    /** Replaces only the archive's own directories; the session's home, run, sidecar and Steam tool directories stay. */
    @Synchronized
    private fun extractRuntime(context: Context, root: File, archive: File) {
        root.listFiles { f -> f.name.startsWith(".runtime-") }?.forEach { it.delete() }
        for (name in LinuxFexHybrid.RUNTIME_DIRS) FileUtils.delete(File(root, name))
        if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, archive, root)) {
            Timber.tag(TAG).e("Extraction of %s failed", archive.name)
            throw IllegalStateException(context.getString(R.string.anticheat_download_failed))
        }
        LinuxFexHybrid.runtimeMarker(context.filesDir).writeText("")
        Timber.tag(TAG).i("%s ready in %s", LinuxFexHybrid.RUNTIME_ARCHIVE, root)
    }

    private suspend fun installWine(context: Context, commit: String, onProgress: (Float) -> Unit) {
        val root = LinuxFexHybrid.root(context.filesDir)
        root.mkdirs()
        val name = LinuxFexHybrid.wineArchive(commit)
        val archive = File(root, name)
        try {
            download(context, name, archive, onProgress)
            onProgress(LOADING_PROGRESS_UNKNOWN)
            extractWine(context, commit, archive)
        } finally {
            archive.delete()
        }
    }

    @Synchronized
    private fun extractWine(context: Context, commit: String, archive: File) {
        val target = LinuxFexHybrid.wineDir(context.filesDir, commit)
        val temp = File(target.parentFile, "${target.name}.tmp")
        FileUtils.delete(temp)
        temp.mkdirs()
        if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, archive, temp)) {
            FileUtils.delete(temp)
            Timber.tag(TAG).e("Extraction of %s failed", archive.name)
            throw IllegalStateException(context.getString(R.string.anticheat_download_failed))
        }
        File(temp, LinuxFexHybrid.WINE_COMPLETE).writeText("")
        FileUtils.delete(target)
        if (!temp.renameTo(target)) {
            FileUtils.delete(temp)
            throw IllegalStateException(context.getString(R.string.anticheat_download_failed))
        }
        Timber.tag(TAG).i("%s ready in %s", archive.name, target)
    }
}
