package app.gamenative.utils.launchdependencies

import android.content.Context
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.service.SteamService
import app.gamenative.service.download.GameDownloadService
import com.winlator.container.Container
import com.winlator.xenvironment.components.LinuxFexHybrid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * Valve's anti-cheat runtime tools for a hybrid launch, downloaded from Steam
 * into `linuxfex-hybrid/ac-runtimes/<app id>`. A runtime that cannot be fetched stops a Steam launch;
 * an Epic launch goes on without it.
 */
object HybridAcRuntimesDependency : LaunchDependency {
    private const val TAG = "HybridAcRuntimes"

    override fun appliesTo(container: Container, gameSource: GameSource, gameId: Int): Boolean =
        (gameSource == GameSource.STEAM || gameSource == GameSource.EPIC) && LinuxFexHybrid.isEnabled(container)

    override fun isSatisfied(context: Context, container: Container, gameSource: GameSource, gameId: Int): Boolean =
        LinuxFexHybrid.AC_RUNTIME_APP_IDS.all { LinuxFexHybrid.isAcRuntimeComplete(LinuxFexHybrid.acRuntimeDir(context.filesDir, it)) }

    override fun getLoadingMessage(context: Context, container: Container, gameSource: GameSource, gameId: Int): String =
        context.getString(R.string.downloading)

    override suspend fun install(
        context: Context,
        container: Container,
        callbacks: LaunchDependencyCallbacks,
        gameSource: GameSource,
        gameId: Int,
    ) {
        if (!SteamService.isLoggedIn) {
            Timber.tag(TAG).w("Not signed in to Steam; the runtimes cannot be downloaded")
            if (gameSource == GameSource.EPIC) return
            throw IllegalStateException(context.getString(R.string.anticheat_steam_sign_in))
        }
        for (appId in LinuxFexHybrid.AC_RUNTIME_APP_IDS) {
            val dir = LinuxFexHybrid.acRuntimeDir(context.filesDir, appId)
            if (LinuxFexHybrid.isAcRuntimeComplete(dir)) continue
            Timber.tag(TAG).i("Downloading Steam tool $appId to $dir")
            callbacks.setLoadingProgress(0f)
            try {
                withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    GameDownloadService.downloadSteamTool(appId, dir.path, callbacks.setLoadingProgress)
                    File(dir, LinuxFexHybrid.AC_RUNTIME_COMPLETE).writeText("")
                }
                Timber.tag(TAG).i("Steam tool $appId ready")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Steam tool $appId not downloaded")
                if (gameSource == GameSource.EPIC) continue
                throw IllegalStateException(context.getString(R.string.anticheat_runtime_download_failed), e)
            }
        }
    }
}
