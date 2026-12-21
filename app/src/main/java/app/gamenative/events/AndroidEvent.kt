package app.gamenative.events

import app.gamenative.data.GameSource
import app.gamenative.ui.enums.LibraryTab
import app.gamenative.ui.enums.Orientation
import java.util.EnumSet

interface AndroidEvent<T> : Event<T> {
    data object BackPressed : AndroidEvent<Unit>
    data class SetSystemUIVisibility(val visible: Boolean) : AndroidEvent<Unit>
    data class SetAllowedOrientation(val orientations: EnumSet<Orientation>) : AndroidEvent<Unit>
    data object StartOrientator : AndroidEvent<Unit>

    /** Advances the launcher orientation to the next state of its cycle; handled by MainActivity. */
    data object RotateLauncherOrientation : AndroidEvent<Unit>
    data object ActivityDestroyed : AndroidEvent<Unit>
    data object GuestProgramTerminated : AndroidEvent<Unit>
    data class SteamHostFailed(val message: String) : AndroidEvent<Unit>

    // fires after webView.destroy() returns; save-sync waits on it because the leveldb lock releases post-destroy.
    data object WebViewDestroyed : AndroidEvent<Unit>
    data class KeyEvent(val event: android.view.KeyEvent) : AndroidEvent<Boolean>
    data class MotionEvent(val event: android.view.MotionEvent?) : AndroidEvent<Boolean>
    data object EndProcess : AndroidEvent<Unit>
    data class ExternalGameLaunch(val appId: String, val execArgs: String? = null) : AndroidEvent<Unit>
    data class PromptSaveContainerConfig(val appId: String) : AndroidEvent<Unit>
    data class ShowGameFeedback(val appId: String) : AndroidEvent<Unit>
    /** Shows the AI help offer for a game the user asked help with. */
    data class ShowAiHelpOffer(val appId: String, val trigger: String) : AndroidEvent<Unit>
    data class ShowLaunchingOverlay(val appName: String) : AndroidEvent<Unit>
    data object HideLaunchingOverlay : AndroidEvent<Unit>
    data class SetBootingSplashText @JvmOverloads constructor(val text: String, val progress: Float = -1f) : AndroidEvent<Unit>
    data object ClearBootingSplash : AndroidEvent<Unit>
    /** A gamescope session has published enough distinct frames to count as game content (see GameNativeDrm). */
    data object GamescopeGameContent : AndroidEvent<Unit>
    /** An HTML5 game's page has painted its first content in the WebView. */
    data object WebViewGameContent : AndroidEvent<Unit>
    data class DownloadPausedDueToConnectivity(val appId: Int) : AndroidEvent<Unit>
    data class DownloadStatusChanged(val appId: Int, val isDownloading: Boolean) : AndroidEvent<Unit>
    data class PostInstallSyncStatusChanged(val appId: Int, val isSyncing: Boolean) : AndroidEvent<Unit>
    data class LibraryInstallStatusChanged(val appId: Int, val source: GameSource) : AndroidEvent<Unit>
    data class PreferredCopyChanged(val appId: Int) : AndroidEvent<Unit>

    /** Opens a Steam app's library page and its install dialog when it can be installed. */
    data class OpenLibraryApp(val steamAppId: Int) : AndroidEvent<Unit>
    data class CustomGameImagesFetched(val appId: String) : AndroidEvent<Unit>
    data object RecommendationToggleChanged : AndroidEvent<Unit>
    data object AllowedAppsLoaded : AndroidEvent<Unit>
    data class HiddenGamesSettingChanged(val showHiddenGamesByDefault: Boolean) : AndroidEvent<Unit>
    data class LibraryTabsChanged(val visibleTabs: List<LibraryTab>) : AndroidEvent<Unit>
    data class GOGAuthCodeReceived(val authCode: String) : AndroidEvent<Unit>
    data class EpicAuthCodeReceived(val authCode: String) : AndroidEvent<Unit>
    data object ServiceReady : AndroidEvent<Unit>
    // data class SetAppBarVisibility(val visible: Boolean) : AndroidEvent<Unit>
}
