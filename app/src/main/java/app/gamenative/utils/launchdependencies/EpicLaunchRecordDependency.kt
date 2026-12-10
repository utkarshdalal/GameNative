package app.gamenative.utils.launchdependencies

import android.content.Context
import app.gamenative.NetworkMonitor
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.service.epic.EpicInstallState
import app.gamenative.service.epic.EpicService
import com.winlator.container.Container

/** Reads the launch executable and arguments from the manifest for an install recorded without them. */
object EpicLaunchRecordDependency : LaunchDependency {
    override fun appliesTo(container: Container, gameSource: GameSource, gameId: Int): Boolean =
        gameSource == GameSource.EPIC

    override fun isSatisfied(context: Context, container: Container, gameSource: GameSource, gameId: Int): Boolean {
        val installPath = installPath(gameId) ?: return true
        return EpicInstallState.read(installPath)?.launchExe != null
    }

    override fun getLoadingMessage(context: Context, container: Container, gameSource: GameSource, gameId: Int): String =
        context.getString(R.string.main_loading)

    override suspend fun install(
        context: Context,
        container: Container,
        callbacks: LaunchDependencyCallbacks,
        gameSource: GameSource,
        gameId: Int,
    ) {
        if (!NetworkMonitor.hasInternet.value || container.isEpicOfflineMode) return
        val installPath = installPath(gameId) ?: return
        EpicService.backfillInstallState(context, gameId, installPath, container.language)
    }

    private fun installPath(gameId: Int): String? =
        EpicService.getEpicGameOf(gameId)?.takeIf { it.isInstalled }?.installPath?.takeIf { it.isNotEmpty() }
}
