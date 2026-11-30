package app.gamenative.html5.host

import android.os.Process
import app.gamenative.PluviaApp
import app.gamenative.data.GameProcessInfo
import app.gamenative.service.ActiveGameRegistry
import app.gamenative.service.SteamService
import `in`.dragonbra.javasteam.steam.handlers.steamapps.AppProcessInfo
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

// html5 maps no X window, so MainViewModel.onWindowMapped never tells Steam the game is running: no playtime,
// no in-game status. exitSteamApp's notifyRunningProcesses() ends the session, same as wine.
internal suspend fun announceHtml5SteamGame(steamAppId: Int) = withContext(Dispatchers.IO) {
    try {
        if (SteamService.getAppInfoOf(steamAppId) == null || ActiveGameRegistry.get()?.appId == steamAppId) {
            return@withContext
        }
        val branch = SteamService.getInstalledApp(steamAppId)?.branch ?: "public"
        // the game lives in our own process (the renderer is a sandboxed child), so we stand in for it.
        val pid = Process.myPid()
        val game = GameProcessInfo(appId = steamAppId, branch = branch, processes = listOf(AppProcessInfo(pid, pid, true)))
        ActiveGameRegistry.set(game)
        SteamService.notifyRunningProcesses(game)
        Timber.tag("WebViewScreen").i("told Steam appId=%d is being played (branch=%s)", steamAppId, branch)
        // a pause before registration (menu or background during inbound sync) was dropped by
        // onGameProcessesSuspended, which needs an active game; replay it so the countdown starts.
        if (!PluviaApp.isNeverSuspendMode() && (PluviaApp.isOverlayPaused || !PluviaApp.isActivityInForeground)) {
            SteamService.onGameProcessesSuspended()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Timber.tag("WebViewScreen").w(t, "Steam playing-state announce failed for appId=%d", steamAppId)
    }
}
