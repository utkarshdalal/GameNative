package app.gamenative.utils.launchdependencies

import android.content.Context
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.service.SteamService
import app.gamenative.ui.screen.support.SupportGameFiles
import app.gamenative.utils.DotNetFramework40Step
import app.gamenative.utils.DotNetFrameworkStep
import app.gamenative.utils.PreInstallSteps
import com.winlator.container.Container
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Downloads Microsoft's .NET Framework 4.0 installer for [DotNetFramework40Step], from Microsoft, and
 * keeps it only when its sha256 matches. A failed download does not stop the launch: the .NET steps
 * wait, and the next launch tries again.
 */
object DotNetFramework40Dependency : LaunchDependency {
    private const val TAG = "DotNetFramework40"

    override fun appliesTo(container: Container, gameSource: GameSource, gameId: Int): Boolean {
        if (gameSource != GameSource.STEAM) return false
        val gameDir = PreInstallSteps.getGameDir(container) ?: return false
        return DotNetFramework40Step.isPending(container, gameDir.absolutePath)
    }

    override fun isSatisfied(context: Context, container: Container, gameSource: GameSource, gameId: Int): Boolean =
        DotNetFramework40Step.installer(container).isFile

    override fun getLoadingMessage(context: Context, container: Container, gameSource: GameSource, gameId: Int): String =
        context.getString(R.string.main_downloading_entry, DotNetFramework40Step.FILE_NAME)

    override suspend fun install(
        context: Context,
        container: Container,
        callbacks: LaunchDependencyCallbacks,
        gameSource: GameSource,
        gameId: Int,
    ) {
        val dest = DotNetFramework40Step.installer(container)
        if (!DotNetFrameworkStep.hasFreeSpace(DotNetFrameworkStep.wineDir(container))) return
        try {
            dest.parentFile?.mkdirs()
            SteamService.fetchFile(DotNetFramework40Step.URL, dest, callbacks.setLoadingProgress)
            val sha256 = SupportGameFiles.sha256(dest)
            if (!sha256.equals(DotNetFramework40Step.SHA256, ignoreCase = true)) {
                dest.delete()
                Timber.tag(TAG).e("%s has sha256 %s, deleted", DotNetFramework40Step.FILE_NAME, sha256)
            } else {
                Timber.tag(TAG).i("%s downloaded and verified", DotNetFramework40Step.FILE_NAME)
            }
        } catch (e: CancellationException) {
            dest.delete()
            throw e
        } catch (e: Exception) {
            dest.delete()
            Timber.tag(TAG).w(e, "Download of %s failed", DotNetFramework40Step.FILE_NAME)
        }
        callbacks.setLoadingProgress(1f)
    }
}
