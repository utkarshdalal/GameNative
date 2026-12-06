package app.gamenative.ui.model

import app.gamenative.service.store.StoreGames
import android.content.Context
import android.os.Process
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.gamenative.BuildConfig
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.billing.Membership
import app.gamenative.data.BootAdRepository
import app.gamenative.data.GameProcessInfo
import app.gamenative.data.GameSource
import app.gamenative.data.LibraryPlayHistory
import app.gamenative.db.dao.LibraryPlayHistoryDao
import app.gamenative.di.IAppTheme
import app.gamenative.enums.AppTheme
import app.gamenative.enums.LoginResult
import app.gamenative.enums.PathType
import app.gamenative.display.GameNativeDrm
import app.gamenative.events.AndroidEvent
import app.gamenative.events.SteamEvent
import app.gamenative.ui.enums.Orientation
import java.util.EnumSet
import app.gamenative.service.ActiveGameRegistry
import app.gamenative.service.SteamService
import app.gamenative.service.amazon.AmazonService
import app.gamenative.service.epic.EpicCloudSavesManager
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.utils.BootAdView
import app.gamenative.utils.ConversionTracker
import app.gamenative.utils.CustomGameScanner
import app.gamenative.ui.data.MainState
import app.gamenative.ui.enums.ConnectionState
import app.gamenative.ui.screen.PluviaScreen
import app.gamenative.ui.screen.support.SupportAppliedRun
import app.gamenative.utils.BootProgress
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.PreInstallSteps
import app.gamenative.utils.DebugReportUtils
import app.gamenative.utils.DebugRunParamsHolder
import app.gamenative.utils.IntentLaunchManager
import app.gamenative.utils.SteamUtils
import app.gamenative.utils.UpdateInfo
import app.gamenative.utils.WineProcessSnapshotHelper
import com.materialkolor.PaletteStyle
import com.winlator.xserver.Window
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import `in`.dragonbra.javasteam.steam.handlers.steamapps.AppProcessInfo
import java.io.File
import java.nio.file.Paths
import javax.inject.Inject
import kotlin.io.path.name
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import app.gamenative.service.cloud.CloseSyncTracker
import app.gamenative.shadercache.FossilizeManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val savedStateHandle: SavedStateHandle,
    private val appTheme: IAppTheme,
    private val libraryPlayHistoryDao: LibraryPlayHistoryDao,
) : ViewModel() {

    companion object {
        private const val KEY_CURRENT_SCREEN_ROUTE = "current_screen_route"
        private const val MIN_WARM_PITCH_SESSION_MS = 7 * 60 * 1000L
        private const val WARM_PITCH_COOLDOWN_MS = 3 * 24 * 60 * 60 * 1000L
        private const val SHORT_SESSION_MS = 90 * 1000L
        private const val AI_DEBUG_OFFER_INTERVAL_MS = 3 * 24 * 60 * 60 * 1000L
        private const val BOOT_GAME_SEEN_GRACE_MS = 15_000L
        private const val LOW_RATING_MAX = 3
        private val FAILURE_TAGS = setOf("does_not_open", "no_graphics", "directx_error")
        private const val BOOT_AD_REUSE_WINDOW_MS = 2 * 60 * 1000L

        var gamePlayedThisSession = false
            private set
    }

    private var gameSessionStartTime = 0L
    private var bootAdShownAtMs = 0L
    private var bootAdHiddenAtMs = 0L
    private var bootAdDismissedAtMs = 0L
    private var bootAdDwellReported = false
    private var bootAwaitingGameWindow = false
    private var gameWindowSeen = false
    private var pendingWarmPitch: Pair<String, Boolean>? = null

    private fun warmPitchAllowed(): Boolean {
        if (!Membership.canPitch()) return false
        return System.currentTimeMillis() - PrefManager.lastWarmPitchTime >= WARM_PITCH_COOLDOWN_MS
    }

    fun onGameFeedbackResolved(context: Context, rating: Int?, tags: Set<String> = emptySet()) {
        val (appId, sessionLongEnough) = pendingWarmPitch ?: return
        pendingWarmPitch = null
        if (rating != null && (rating <= LOW_RATING_MAX || tags.any { it in FAILURE_TAGS })) {
            viewModelScope.launch { offerAiDebugRun(context, appId, "low_rating") }
            return
        }
        val trigger = when {
            rating == 5 -> "five_star"
            rating == null && sessionLongEnough -> "long_session"
            else -> return
        }
        if (!warmPitchAllowed()) return
        viewModelScope.launch {
            _uiEvent.send(MainUiEvent.ShowMembershipPitch(appId, trigger))
        }
    }

    sealed class MainUiEvent {
        data object OnBackPressed : MainUiEvent()
        data object OnLoggedOut : MainUiEvent()
        data object LaunchApp : MainUiEvent()
        data class ExternalGameLaunch(val appId: String, val execArgs: String?) : MainUiEvent()
        data class OnLogonEnded(val result: LoginResult) : MainUiEvent()
        data class SteamDisconnected(val isTerminal: Boolean) : MainUiEvent()
        data object ShowDiscordSupportDialog : MainUiEvent()
        data class ShowGameFeedbackDialog(val appId: String) : MainUiEvent()
        data class ShowMembershipPitch(val appId: String, val trigger: String) : MainUiEvent()
        data class ShowDebugReportDialog(val appId: String) : MainUiEvent()
        data class ShowAiDebugOffer(val appId: String, val trigger: String) : MainUiEvent()
        data class UbisoftExit(val appId: String, val outcome: app.gamenative.service.ubisoft.UbisoftExitOutcome) : MainUiEvent()
        data object ServiceReady : MainUiEvent()
    }

    private val _state = MutableStateFlow(MainState())
    val state: StateFlow<MainState> = _state.asStateFlow()

    private val _uiEvent = Channel<MainUiEvent>()
    val uiEvent = _uiEvent.receiveAsFlow()

    private val pendingDebugReports = mutableMapOf<String, Deferred<File?>>()

    fun pendingDebugReport(appId: String): Deferred<File?>? = pendingDebugReports[appId]

    private val _offline = MutableStateFlow(false)
    val isOffline: StateFlow<Boolean> get() = _offline

    fun setOffline(value: Boolean) {
        _offline.value = value
    }

    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    fun setUpdateInfo(info: UpdateInfo?) {
        _updateInfo.value = info
    }

    private val onSteamConnected: (SteamEvent.Connected) -> Unit = {
        Timber.i("Received is connected")
        _state.update {
            it.copy(
                isSteamConnected = true,
                connectionState = ConnectionState.CONNECTED,
            )
        }
    }

    private val onSteamDisconnected: (SteamEvent.Disconnected) -> Unit = { event ->
        Timber.i("Received disconnected from Steam (terminal=${event.isTerminal})")
        _state.update {
            it.copy(
                isSteamConnected = false,
                connectionState = if (it.connectionState != ConnectionState.OFFLINE_MODE) {
                    ConnectionState.DISCONNECTED
                } else {
                    it.connectionState // Keep offline mode if user chose it
                },
                connectionMessage = null,
            )
        }
        viewModelScope.launch { _uiEvent.send(MainUiEvent.SteamDisconnected(event.isTerminal)) }
    }

    private val onRemotelyDisconnected: (SteamEvent.RemotelyDisconnected) -> Unit = {
        Timber.i("Received remotely disconnected from Steam")
        _state.update {
            it.copy(
                isSteamConnected = false,
                connectionState = if (it.connectionState != ConnectionState.OFFLINE_MODE) {
                    ConnectionState.DISCONNECTED
                } else {
                    it.connectionState // Keep offline mode if user chose it
                },
                connectionMessage = null,
            )
        }
        viewModelScope.launch { _uiEvent.send(MainUiEvent.SteamDisconnected(isTerminal = false)) }
    }

    private val onLoggingIn: (SteamEvent.LogonStarted) -> Unit = {
        Timber.i("Received logon started")
        _state.update {
            it.copy(
                connectionMessage = null,
                isSteamConnected = true,
            )
        }
    }

    private val onBackPressed: (AndroidEvent.BackPressed) -> Unit = {
        viewModelScope.launch {
            _uiEvent.send(MainUiEvent.OnBackPressed)
        }
    }

    private val onLogonEnded: (SteamEvent.LogonEnded) -> Unit = { event ->
        Timber.tag("MainViewModel").i("Received logon ended")
        viewModelScope.launch {
            _uiEvent.send(MainUiEvent.OnLogonEnded(event.loginResult))
        }
        // Update connection state based on login result
        when (event.loginResult) {
            LoginResult.Success -> {
                _state.update {
                    it.copy(
                        connectionMessage = null,
                        connectionTimeoutSeconds = 0,
                    )
                }
            }

            LoginResult.Failed -> {
                _state.update {
                    it.copy(
                        connectionMessage = event.message, // null falls back to UI string resource
                    )
                }
            }

            else -> {
                // DeviceAuth, DeviceConfirm, EmailAuth, InProgress - keep connecting state
            }
        }
    }

    private val onLoggedOut: (SteamEvent.LoggedOut) -> Unit = {
        Timber.tag("MainViewModel").i("Received logged out")
        viewModelScope.launch {
            _uiEvent.send(MainUiEvent.OnLoggedOut)
        }
        // Session expired or user logged out - must re-authenticate
        _state.update {
            it.copy(
                connectionState = ConnectionState.LOGGED_OUT,
                connectionMessage = null,
                isSteamConnected = false,
            )
        }
    }

    private val onExternalGameLaunch: (AndroidEvent.ExternalGameLaunch) -> Unit = {
        Timber.tag("MainViewModel").i("Received external game launch event for app ${it.appId}")
        viewModelScope.launch {
            Timber.tag("MainViewModel").i("Sending ExternalGameLaunch UI event for app ${it.appId}")
            _uiEvent.send(MainUiEvent.ExternalGameLaunch(it.appId, it.execArgs))
        }
    }

    private val onServiceReady: (AndroidEvent.ServiceReady) -> Unit = {
        viewModelScope.launch {
            _uiEvent.send(MainUiEvent.ServiceReady)
        }
    }

    private val onSetBootingSplashText: (AndroidEvent.SetBootingSplashText) -> Unit = {
        setBootingSplashText(it.text)
        _state.update { state -> state.copy(bootingSplashProgress = it.progress) }
        if (!_state.value.alreadyClearedBootingSplash)
            setShowBootingSplash(true)
    }

    /**
     * The gamescope counterpart of [onWindowMapped]'s application-window check: the game maps its
     * window on gamescope's Xwayland, which this X server never sees, so the daemon's published
     * frames stand in for the map (see [GameNativeDrm.GAME_CONTENT_FRAMES]). Without this every
     * gamescope quit looked like "no window" to [maybeOfferAiDebugRun] and to game_exited.
     */
    private val onGamescopeGameContent: (AndroidEvent.GamescopeGameContent) -> Unit = {
        if (!gameWindowSeen) Timber.i("gamescope session published game content; counting the game window as seen")
        gameWindowSeen = true
        announceGamescopeGameToSteam()
    }

    private val onWebViewGameContent: (AndroidEvent.WebViewGameContent) -> Unit = {
        announceWebViewGameToSteam()
    }

    private val onClearBootingSplash: (AndroidEvent.ClearBootingSplash) -> Unit = {
        bootAwaitingGameWindow = false
        bootingSplashTimeoutJob?.cancel()
        bootingSplashTimeoutJob = null
        bootAwaitingGameWindow = false
        setShowBootingSplash(false)
    }

    private var bootingSplashTimeoutJob: Job? = null
    private var connectionTimeoutJob: Job? = null

    init {
        // Restore persisted screen from SavedStateHandle if available
        val persistedRoute = savedStateHandle.get<String>(KEY_CURRENT_SCREEN_ROUTE)
        val restoredScreen = when (persistedRoute) {
            PluviaScreen.Home.route -> PluviaScreen.Home
            PluviaScreen.XServer.route -> PluviaScreen.XServer
            PluviaScreen.Settings.route -> PluviaScreen.Settings
            PluviaScreen.Support.route -> PluviaScreen.Support
            PluviaScreen.Chat.route -> PluviaScreen.Chat
            else -> null
        }

        // Determine initial connection state based on service state
        val initialConnectionState = when {
            SteamService.isConnected -> ConnectionState.CONNECTED
            else -> ConnectionState.CONNECTING
        }

        _state.update {
            it.copy(
                isSteamConnected = SteamService.isConnected,
                hasCrashedLastStart = PrefManager.recentlyCrashed,
                launchedAppId = "",
                currentScreen = restoredScreen,
                connectionState = initialConnectionState,
            )
        }

        // A debug run the previous process never finished: offer its recovered report once.
        viewModelScope.launch {
            DebugReportUtils.recovery?.let { recovered ->
                recovered.await()
                if (DebugReportUtils.recovery === recovered) DebugReportUtils.recovery = null
            }
            withContext(Dispatchers.IO) { DebugReportUtils.takePendingOffer(appContext) }
                ?.let { _uiEvent.send(MainUiEvent.ShowDebugReportDialog(it)) }
        }

        // Register event handlers
        PluviaApp.events.on<AndroidEvent.BackPressed, Unit>(onBackPressed)
        PluviaApp.events.on<AndroidEvent.ExternalGameLaunch, Unit>(onExternalGameLaunch)
        PluviaApp.events.on<AndroidEvent.SetBootingSplashText, Unit>(onSetBootingSplashText)
        PluviaApp.events.on<AndroidEvent.ClearBootingSplash, Unit>(onClearBootingSplash)
        PluviaApp.events.on<AndroidEvent.GamescopeGameContent, Unit>(onGamescopeGameContent)
        PluviaApp.events.on<AndroidEvent.WebViewGameContent, Unit>(onWebViewGameContent)
        PluviaApp.events.on<SteamEvent.Connected, Unit>(onSteamConnected)
        PluviaApp.events.on<SteamEvent.Disconnected, Unit>(onSteamDisconnected)
        PluviaApp.events.on<SteamEvent.RemotelyDisconnected, Unit>(onRemotelyDisconnected)
        PluviaApp.events.on<SteamEvent.LogonStarted, Unit>(onLoggingIn)
        PluviaApp.events.on<SteamEvent.LogonEnded, Unit>(onLogonEnded)
        PluviaApp.events.on<SteamEvent.LoggedOut, Unit>(onLoggedOut)
        PluviaApp.events.on<AndroidEvent.ServiceReady, Unit>(onServiceReady)

        // Collect theme preferences
        viewModelScope.launch {
            appTheme.themeFlow.collect { value ->
                _state.update { it.copy(appTheme = value) }
            }
        }

        viewModelScope.launch {
            appTheme.paletteFlow.collect { value ->
                _state.update { it.copy(paletteStyle = value) }
            }
        }
    }

    override fun onCleared() {
        PluviaApp.events.off<AndroidEvent.BackPressed, Unit>(onBackPressed)
        PluviaApp.events.off<AndroidEvent.ExternalGameLaunch, Unit>(onExternalGameLaunch)
        PluviaApp.events.off<AndroidEvent.SetBootingSplashText, Unit>(onSetBootingSplashText)
        PluviaApp.events.off<AndroidEvent.ClearBootingSplash, Unit>(onClearBootingSplash)
        PluviaApp.events.off<AndroidEvent.GamescopeGameContent, Unit>(onGamescopeGameContent)
        PluviaApp.events.off<AndroidEvent.WebViewGameContent, Unit>(onWebViewGameContent)
        PluviaApp.events.off<SteamEvent.Connected, Unit>(onSteamConnected)
        PluviaApp.events.off<SteamEvent.Disconnected, Unit>(onSteamDisconnected)
        PluviaApp.events.off<SteamEvent.RemotelyDisconnected, Unit>(onRemotelyDisconnected)
        PluviaApp.events.off<SteamEvent.LogonStarted, Unit>(onLoggingIn)
        PluviaApp.events.off<SteamEvent.LogonEnded, Unit>(onLogonEnded)
        PluviaApp.events.off<SteamEvent.LoggedOut, Unit>(onLoggedOut)
        PluviaApp.events.off<AndroidEvent.ServiceReady, Unit>(onServiceReady)
        connectionTimeoutJob?.cancel()
        BootProgress.stop()
    }

    fun setTheme(value: AppTheme) {
        appTheme.currentTheme = value
    }

    fun setPalette(value: PaletteStyle) {
        appTheme.currentPalette = value
    }

    fun setAnnoyingDialogShown(value: Boolean) {
        _state.update { it.copy(annoyingDialogShown = value) }
    }

    fun setLoadingDialogVisible(value: Boolean) {
        _state.update { it.copy(loadingDialogVisible = value) }
    }

    fun setLoadingDialogProgress(value: Float) {
        _state.update { it.copy(loadingDialogProgress = value) }
    }

    fun setLoadingDialogMessage(value: String) {
        _state.update { it.copy(loadingDialogMessage = value) }
    }

    fun setHasLaunched(value: Boolean) {
        _state.update { it.copy(hasLaunched = value) }
    }

    fun setShowBootingSplash(value: Boolean) {
        // Single choke point for every dismissal path, so boot reporting can never outlive the splash.
        if (!value) BootProgress.stop()
        val wasShowing = _state.value.showBootingSplash
        if (value && !wasShowing) {
            // The splash hides and re-shows between boot phases; a quick re-show is the same
            // impression. Re-querying here would record extra shows and null the ad mid-boot
            // once the daily cap is crossed, unmounting the sponsor card while the splash is up.
            val held = _state.value.bootAd
            val heldAllowed = held != null &&
                (if (held.sponsored) PrefManager.bootScreenAdsEnabled else PrefManager.bootScreenRecommendationsEnabled)
            val reuse = heldAllowed && System.currentTimeMillis() - bootAdHiddenAtMs < BOOT_AD_REUSE_WINDOW_MS
            val dismissed = System.currentTimeMillis() - bootAdDismissedAtMs < BOOT_AD_REUSE_WINDOW_MS
            val ad = if (reuse || dismissed) {
                held
            } else {
                BootAdRepository.pickBootCard()?.also {
                    bootAdShownAtMs = System.currentTimeMillis()
                    bootAdDwellReported = false
                    BootAdView.begin(it)
                    if (it.sponsored) BootAdRepository.recordShown(it.campaignId) else BootAdRepository.noteShown(it.campaignId)
                }
            }
            Timber.tag("BootAdTrace").i("show: wasShowing=false held=%s reuse=%s ad=%s", held != null, reuse, ad?.campaignId)
            PluviaApp.isBootingSplashShowing = true
            _state.update { it.copy(showBootingSplash = true, bootAd = ad) }
            // Resolve after publishing so an instant cache hit can't race the state write.
            if (ad != null && !ad.sponsored && !reuse) {
                viewModelScope.launch(Dispatchers.IO) {
                    val upgraded = BootAdRepository.resolveHouseTrailer(ad) ?: return@launch
                    _state.update { s -> if (s.bootAd?.campaignId == upgraded.campaignId) s.copy(bootAd = upgraded) else s }
                }
            }
        } else if (!value && wasShowing) {
            Timber.tag("BootAdTrace").i("hide: ad=%s", _state.value.bootAd?.campaignId)
            bootAdHiddenAtMs = System.currentTimeMillis()
            _state.value.bootAd?.let { ad ->
                if (!bootAdDwellReported) {
                    bootAdDwellReported = true
                    val dwellSeconds = (System.currentTimeMillis() - bootAdShownAtMs) / 1000L
                    if (ad.sponsored) {
                        ConversionTracker.bootAdShown(campaignId = ad.campaignId, dwellSeconds = dwellSeconds)
                    } else {
                        ConversionTracker.bootRecShown(campaignId = ad.campaignId, dwellSeconds = dwellSeconds)
                    }
                }
            }
            // bootAd stays in state so the exit fade keeps rendering it; the next show replaces it.
            PluviaApp.isBootingSplashShowing = false
            _state.update { it.copy(showBootingSplash = false, alreadyClearedBootingSplash = true, bootingSplashProgress = MainState().bootingSplashProgress) }
        } else {
            PluviaApp.isBootingSplashShowing = value
            if (!value) {
                _state.update { it.copy(showBootingSplash = false, alreadyClearedBootingSplash = true, bootingSplashProgress = MainState().bootingSplashProgress) }
            } else {
                _state.update { it.copy(showBootingSplash = true) }
            }
        }
    }

    fun setBootingSplashText(value: String) {
        _state.update { it.copy(bootingSplashText = value) }
    }

    fun setBootingSplashHeroImageUrl(url: String) {
        _state.update { it.copy(bootingSplashHeroImageUrl = url) }
    }

    // Connection state management

    /**
     * Called when starting a reconnection attempt.
     * Sets state to CONNECTING and starts a timeout counter.
     */
    fun startConnecting(message: String? = null) {
        connectionTimeoutJob?.cancel()
        _state.update {
            it.copy(
                connectionState = ConnectionState.CONNECTING,
                connectionMessage = message,
                connectionTimeoutSeconds = 0,
            )
        }

        // Start timeout counter
        connectionTimeoutJob = viewModelScope.launch {
            var seconds = 0
            while (seconds < 30 && _state.value.connectionState == ConnectionState.CONNECTING) {
                delay(1000)
                seconds++
                _state.update { it.copy(connectionTimeoutSeconds = seconds) }
            }
        }
    }

    /**
     * Called when user chooses to continue in offline mode.
     * Stops reconnection attempts and allows app to function offline.
     */
    fun continueOffline() {
        connectionTimeoutJob?.cancel()
        _state.update {
            it.copy(
                connectionState = ConnectionState.OFFLINE_MODE,
                connectionMessage = null,
                connectionTimeoutSeconds = 0,
            )
        }
    }

    /**
     * Called when user wants to retry connection.
     * Resets offline mode and triggers reconnection.
     */
    fun retryConnection() {
        if (_state.value.connectionState == ConnectionState.OFFLINE_MODE ||
            _state.value.connectionState == ConnectionState.DISCONNECTED
        ) {
            startConnecting()
        }
    }

    fun setCurrentScreen(currentScreen: String?) {
        // Route matching accounts for query params and path params in templates
        // e.g., "home?offline={offline}" should match Home, "chat/{id}" should match Chat
        val screen = when {
            currentScreen == null -> PluviaScreen.LoginUser
            currentScreen == PluviaScreen.LoginUser.route -> PluviaScreen.LoginUser
            currentScreen.startsWith(PluviaScreen.Home.route) -> PluviaScreen.Home
            currentScreen == PluviaScreen.XServer.route -> PluviaScreen.XServer
            currentScreen == PluviaScreen.Settings.route -> PluviaScreen.Settings
            currentScreen == PluviaScreen.Support.route -> PluviaScreen.Support
            currentScreen.startsWith("chat") -> PluviaScreen.Chat
            else -> PluviaScreen.LoginUser
        }

        setCurrentScreen(screen)
    }

    fun setCurrentScreen(value: PluviaScreen) {
        _state.update { it.copy(currentScreen = value) }
        savedStateHandle[KEY_CURRENT_SCREEN_ROUTE] = value.route
    }

    /**
     * Gets the persisted route from SavedStateHandle
     *
     * Returns the route the user was on before process death, or null if:
     * - No route was persisted
     * - The persisted route is LoginUser (not meaningful to restore)
     * - The persisted route is XServer (game session is gone after process death)
     * - The persisted route is Chat (dynamic IDs require special handling)
     *
     * Navigation decisions should be made by the caller based on the current
     * NavController destination, not by tracking internal flags.
     *
     * TODO: reconsider this approach when merging GOG and Epic
     */
    fun getPersistedRoute(): String? {
        val persistedRoute = savedStateHandle.get<String>(KEY_CURRENT_SCREEN_ROUTE)
        return when {
            persistedRoute == null -> null
            persistedRoute == PluviaScreen.LoginUser.route -> null
            persistedRoute == PluviaScreen.XServer.route -> null
            persistedRoute.startsWith("chat") -> null
            else -> persistedRoute
        }
    }

    fun clearPersistedRoute() {
        savedStateHandle[KEY_CURRENT_SCREEN_ROUTE] = PluviaScreen.LoginUser.route
    }

    fun setHasCrashedLastStart(value: Boolean) {
        if (value.not()) {
            PrefManager.recentlyCrashed = false
        }
        _state.update { it.copy(hasCrashedLastStart = value) }
    }

    fun setScreen() {
        _state.update { it.copy(resettedScreen = it.currentScreen) }
    }

    fun setLaunchedAppId(value: String) {
        // A dismissed card stays gone for the rest of that boot only.
        bootAdDismissedAtMs = 0L
        _state.update { it.copy(launchedAppId = value) }
    }

    fun setExecArgs(value: String?) {
        _state.update { it.copy(execArgs = value) }
    }

    fun setBootToContainer(value: Boolean) {
        _state.update { it.copy(bootToContainer = value) }
    }

    fun setTestGraphics(value: Boolean) {
        _state.update { it.copy(testGraphics = value) }
    }

    fun setDiagnostics(value: Boolean) {
        _state.update { it.copy(diagnostics = value) }
    }

    fun setDebugRun(value: Boolean) {
        _state.update { it.copy(debugRun = value) }
    }

    fun launchApp(context: Context, appId: String) {
        launchAppWithArgs(context, appId, null)
    }

    fun launchAppWithArgs(context: Context, appId: String, execArgs: String?) {
        gameSessionStartTime = System.currentTimeMillis()
        gameWindowSeen = false
        gamePlayedThisSession = true
        PrefManager.hasAttemptedGameLaunch = true
        // Show booting splash before launching the app
        viewModelScope.launch {
            _state.value.takeIf { !it.debugRun && !it.bootToContainer && !it.testGraphics && !it.diagnostics }?.let {
                withContext(Dispatchers.IO) { SupportAppliedRun.pending(context, appId) }?.let { pending ->
                    DebugRunParamsHolder.set(appId, pending.run)
                    setDebugRun(true)
                }
            }
            viewModelScope.launch(Dispatchers.IO) {
                libraryPlayHistoryDao.upsert(
                    LibraryPlayHistory(
                        appId = appId,
                        lastPlayed = System.currentTimeMillis(),
                    ),
                )
            }

            // A new launch is a new impression: never reuse the previous launch's ad.
            bootAdHiddenAtMs = 0L
            setShowBootingSplash(true)
            setExecArgs(execArgs)
            bootAwaitingGameWindow = _state.value.bootAd != null
            if (bootAwaitingGameWindow) startBootGameExitWatch(context, appId)
            PluviaApp.events.emit(AndroidEvent.SetAllowedOrientation(PrefManager.allowedOrientation))

            // html5 dismisses the splash here: there's no onWindowMapped equivalent. Open Container FORCES
            // wine prep even for html5 so the user can browse saves in the wine file manager.
            val forceWineForOpenContainer = _state.value.bootToContainer
            if (!forceWineForOpenContainer &&
                withContext(Dispatchers.IO) { app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId) }
            ) {
                delay(100)
                _uiEvent.send(MainUiEvent.LaunchApp)
                setShowBootingSplash(false)
                return@launch
            }

            val heroUrl = withContext(Dispatchers.IO) {
                val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
                val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
                when (gameSource) {
                    GameSource.STEAM -> {
                        val steamApp = SteamService.getAppInfoOf(gameId)
                        steamApp?.getHeroUrl()?.ifEmpty { steamApp.headerUrl } ?: ""
                    }
                    GameSource.GOG -> {
                        val game = GOGService.getGOGGameOf(gameId.toString())
                        game?.backgroundUrl?.ifEmpty { game.imageUrl } ?: ""
                    }
                    GameSource.EPIC -> {
                        val game = EpicService.getEpicGameOf(gameId)
                        game?.artPortrait?.ifEmpty { game.artCover.ifEmpty { game.artSquare } } ?: ""
                    }
                    GameSource.AMAZON -> {
                        val game = AmazonService.getAmazonGameByAppId(gameId)
                        game?.heroUrl?.ifEmpty { game.artUrl } ?: ""
                    }
                    GameSource.EA, GameSource.UBISOFT -> StoreGames.game(gameId)?.let { it.heroUrl.ifEmpty { it.coverUrl } }.orEmpty()
                    GameSource.CUSTOM_GAME -> {
                        val folderPath = CustomGameScanner.getFolderPathFromAppId(appId) ?: return@withContext ""
                        val folder = java.io.File(folderPath)
                        val heroFile = folder.listFiles()?.firstOrNull { file ->
                            file.isFile &&
                                file.name.startsWith("steamgriddb_hero", ignoreCase = true) &&
                                !file.name.contains("grid_", ignoreCase = true) &&
                                (file.name.endsWith(".png", ignoreCase = true) ||
                                    file.name.endsWith(".jpg", ignoreCase = true) ||
                                    file.name.endsWith(".webp", ignoreCase = true))
                        }
                        heroFile?.let { android.net.Uri.fromFile(it).toString() } ?: ""
                    }
                }
            }
            setBootingSplashHeroImageUrl(heroUrl)

            val apiJob = viewModelScope.async(Dispatchers.IO) {
                val container = ContainerUtils.getOrCreateContainer(context, appId)
                val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
                if (gameSource == GameSource.STEAM) {
                    if (container.isLaunchRealSteam() || container.isLaunchBionicSteam()) {
                        SteamUtils.restoreSteamApi(context, appId)
                    } else {
                        val offline = _offline.value
                        if (container.isUseLegacyDRM) {
                            SteamUtils.replaceSteamApi(context, appId, offline)
                        } else {
                            SteamUtils.replaceSteamclientDll(context, appId, offline)
                        }
                    }
                }
                container
            }

            // Small delay to ensure the splash screen is visible before proceeding
            delay(100)

            val container = apiJob.await()
            if (container.isLaunchHeadlessSteam && !bootAwaitingGameWindow) {
                bootAwaitingGameWindow = true
                startBootGameExitWatch(context, appId)
            }

            if (app.gamenative.BuildConfig.XR_BUILD &&
                container.isLaunchImmersiveMode() &&
                app.gamenative.MainActivity.isHeadset(context)
            ) {
                bootingSplashTimeoutJob?.cancel()
                bootingSplashTimeoutJob = null
                setShowBootingSplash(false)
                SteamService.keepAlive = true
                app.gamenative.ui.screen.xr.ImmersiveXrActivity.start(context, appId, _offline.value)
            } else {
                _uiEvent.send(MainUiEvent.LaunchApp)
            }
        }
    }

    fun exitSteamApp(context: Context, appId: String, onComplete: (() -> Unit)? = null) {
        // the close-time sync uploads straight out of the install dir, so the store's delete joins this.
        // reserved HERE, before the launch, so an uninstall started right after exit can't miss it.
        val closeSyncKey = runCatching {
            CloseSyncTracker.keyOf(
                ContainerUtils.extractGameSourceFromContainerId(appId),
                ContainerUtils.extractGameIdFromContainerId(appId),
            )
        }.getOrDefault(appId)
        val closeSync = CloseSyncTracker.reserve(closeSyncKey)
        viewModelScope.launch {
            try {
                Timber.tag("Exit").i("Exiting, getting feedback for appId: $appId")
                bootAwaitingGameWindow = false
                bootingSplashTimeoutJob?.cancel()
                bootingSplashTimeoutJob = null
                setShowBootingSplash(false)
                PluviaApp.events.emit(AndroidEvent.ClearBootingSplash)
                // Check if we have a temporary override before doing anything
                val hadTemporaryOverride = IntentLaunchManager.hasTemporaryOverride(appId)

                val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
                Timber.tag("Exit").i("Got game id: $gameId")
                ActiveGameRegistry.clearIfMatches(gameId)
                SteamService.notifyRunningProcesses()

                val steamHostFailure = app.gamenative.ui.screen.xserver.SteamHostStatusWatch.takeFailure()
                val debugRun = _state.value.debugRun
                if (debugRun) {
                    setDebugRun(false)
                    pendingDebugReports[appId] = viewModelScope.async {
                        DebugReportUtils.createPendingReport(context, appId)
                    }
                    _uiEvent.send(MainUiEvent.ShowDebugReportDialog(appId))
                }

                runCatching {
                    withContext(Dispatchers.IO) { ContainerUtils.getContainer(context, appId) }
                }.getOrNull()?.let { FossilizeManager.uploadPendingAsync(context, it, closeSyncKey) }
                handleExitCloudSync(context, appId, gameId)
                closeSync.complete()

                // Prompt user to save temporary container configuration if one was applied
                if (hadTemporaryOverride) {
                    PluviaApp.events.emit(AndroidEvent.PromptSaveContainerConfig(appId))
                    // Dialog handler in PluviaMain manages the save/discard logic
                }

                // After app closes, check if we need to show the feedback dialog
                // Show feedback if: first time running this game OR config was changed
                val sessionLengthMs = if (gameSessionStartTime > 0) {
                    System.currentTimeMillis() - gameSessionStartTime
                } else {
                    0L
                }
                val sessionLongEnough = sessionLengthMs >= MIN_WARM_PITCH_SESSION_MS
                gameSessionStartTime = 0L

                if (debugRun) {
                    return@launch
                }

                // the game screen already showed why steamhost gave up; no crash-help offer for it.
                if (steamHostFailure != null) return@launch

                // The Ubisoft stand-in reports a refused session or an error after the run.
                val exitSource = ContainerUtils.extractGameSourceFromContainerId(appId)
                if (exitSource == GameSource.STEAM || exitSource == GameSource.UBISOFT) {
                    val ubisoftOutcome = withContext(Dispatchers.IO) {
                        runCatching {
                            if (exitSource == GameSource.UBISOFT) {
                                app.gamenative.service.ubisoft.UbisoftStore.takeExitOutcome(ContainerUtils.getContainer(context, appId))
                            } else {
                                app.gamenative.service.ubisoft.UbisoftLaunchSupport.takeExitOutcome(context, appId, gameId)
                            }
                        }
                            .onFailure { Timber.tag("Exit").w(it, "Ubisoft status not read for $appId") }
                            .getOrNull()
                    }
                    if (ubisoftOutcome != null) {
                        _uiEvent.send(MainUiEvent.UbisoftExit(appId, ubisoftOutcome))
                        return@launch
                    }
                }

                val aiOfferRequested = maybeOfferAiDebugRun(context, appId, sessionLengthMs)
                if (aiOfferRequested) {
                    return@launch
                }

                var feedbackRequested = false
                try {
                    // Show feedback for all stores except custom games.
                    val feedbackGameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
                    if (feedbackGameSource != GameSource.CUSTOM_GAME) {
                        val container = ContainerUtils.getContainer(context, appId)

                        val shown = container.getExtra("discord_support_prompt_shown", "false") == "true"
                        val configChanged = container.getExtra("config_changed", "false") == "true"
                        if (!shown) {
                            container.putExtra("discord_support_prompt_shown", "true")
                            container.saveData()
                            feedbackRequested = true
                            _uiEvent.send(MainUiEvent.ShowGameFeedbackDialog(appId))
                        }

                        // Only show feedback if container config was changed before this game run
                        if (configChanged) {
                            // Clear the flag
                            container.putExtra("config_changed", "false")
                            container.saveData()
                            // Show the feedback dialog
                            feedbackRequested = true
                            _uiEvent.send(MainUiEvent.ShowGameFeedbackDialog(appId))
                        }
                    } else {
                        Timber.d("Custom game detected, not showing feedback")
                    }
                } catch (e: Exception) {
                    Timber.w(e, "Failed to check/update feedback dialog state for $appId")
                }

                if (feedbackRequested) {
                    pendingWarmPitch = appId to sessionLongEnough
                } else if (sessionLongEnough && warmPitchAllowed()) {
                    _uiEvent.send(MainUiEvent.ShowMembershipPitch(appId, "long_session"))
                }
            } finally {
                onComplete?.invoke()
            }
        }.invokeOnCompletion {
            // backstop: a launch cancelled before it runs, or one that throws before the sync, must not
            // leave the delete waiting forever.
            closeSync.complete()
        }
    }

    private suspend fun maybeOfferAiDebugRun(context: Context, appId: String, sessionLengthMs: Long): Boolean {
        val trigger = when {
            !gameWindowSeen -> "no_window"
            sessionLengthMs in 1 until SHORT_SESSION_MS -> "short_session"
            else -> return false
        }
        // html5 never maps an X window, so without this the "no_window" offer would fire after every
        // html5 session.
        if (withContext(Dispatchers.IO) { app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId) }) return false
        return offerAiDebugRun(context, appId, trigger)
    }

    private suspend fun offerAiDebugRun(context: Context, appId: String, trigger: String): Boolean {
        if (PrefManager.hideAiFeatures) return false
        return try {
            val container = ContainerUtils.getContainer(context, appId)
            val now = System.currentTimeMillis()
            val lastShownForGame = container.getExtra("ai_debug_offer_last_shown", "0").toLongOrNull() ?: 0L
            if (now - lastShownForGame < AI_DEBUG_OFFER_INTERVAL_MS) return false

            container.putExtra("ai_debug_offer_last_shown", now.toString())
            container.saveData()
            _uiEvent.send(MainUiEvent.ShowAiDebugOffer(appId, trigger))
            true
        } catch (e: Exception) {
            Timber.w(e, "Failed to evaluate AI debug offer for $appId")
            false
        }
    }

    private suspend fun handleExitCloudSync(context: Context, appId: String, gameId: Int) {
        val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
        val storeGame = if (StoreGames.isStore(gameSource)) StoreGames.game(gameId) else null
        if (storeGame != null) {
            try {
                withContext(Dispatchers.IO) {
                    StoreGames.adapter(storeGame)?.afterExit(context, ContainerUtils.getContainer(context, appId), storeGame)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.tag("Exit").w(t, "Store exit handling failed for $appId")
            }
            return
        }
        // isOffline is derived from Steam's login state (see PluviaMain's startDestination / onClickPlay)
        // and is meaningless for GOG/Epic, which check their own auth internally — only gate Steam on it.
        val isLocalSavesOnly = ContainerUtils.isLocalSavesOnly(context, appId)
        if (isLocalSavesOnly || (gameSource == GameSource.STEAM && isOffline.value)) {
            Timber.tag("Exit").i("Local saves only or offline mode enabled for $appId — skipping cloud sync on exit")
            if (!isLocalSavesOnly && gameSource == GameSource.STEAM) {
                pushEaCloudSaves(context, appId, gameId)
                pushRockstarCloudSaves(context, appId, gameId)
                pushUbisoftCloudSaves(context, appId, gameId)
            }
            return
        }

        if (gameSource == GameSource.GOG) {
            Timber.tag("GOG").i("[Cloud Saves] GOG Game detected for $appId — syncing cloud saves after close")
            withContext(Dispatchers.IO) {
                try {
                    Timber.tag("GOG").d("[Cloud Saves] Starting post-game upload sync for $appId")
                    // mirror-delete only for html5; wine stays accretive.
                    val isHtml5 = app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId)
                    val syncSuccess = app.gamenative.service.gog.GOGService.syncCloudSaves(
                        context = context,
                        appId = appId,
                        preferredAction = "upload",
                        chromiumProfileSync = isHtml5,
                    )
                    if (syncSuccess) {
                        Timber.tag("GOG").i("[Cloud Saves] Upload sync completed successfully for $appId")
                    } else {
                        Timber.tag("GOG").w("[Cloud Saves] Upload sync failed for $appId")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag("GOG").e(e, "[Cloud Saves] Exception during upload sync for $appId")
                }
            }
            return
        }

        if (gameSource == GameSource.EPIC) {
            Timber.tag("Epic").i("[Cloud Saves] Epic Game detected for $appId — syncing cloud saves after close")
            withContext(Dispatchers.IO) {
                try {
                    Timber.tag("Epic").d("[Cloud Saves] Starting post-game upload sync for $gameId")
                    // mirror-delete + chromium-internal filter only for html5; wine stays unfiltered.
                    val isHtml5 = app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId)
                    val syncSuccess = EpicCloudSavesManager.syncCloudSaves(
                        context = context,
                        appId = gameId,
                        preferredAction = "upload",
                        chromiumProfileSync = isHtml5,
                    )
                    if (syncSuccess) {
                        Timber.tag("Epic").i("[Cloud Saves] Upload sync completed successfully for $gameId")
                    } else {
                        Timber.tag("Epic").w("[Cloud Saves] Upload sync failed for $gameId")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag("Epic").e(e, "[Cloud Saves] Exception during upload sync for $gameId")
                }
            }
            return
        }

        if (gameSource == GameSource.STEAM) {
            try {
                val container = withContext(Dispatchers.IO) {
                    ContainerUtils.getContainer(context, appId)
                }
                // leveldb churns files on compaction; propagate deletes so cloud doesn't keep stale
                // .ldb/MANIFEST-* that break desktop. wine keeps the accretive default.
                val isHtml5 = container.runtime == com.winlator.container.Container.RUNTIME_WEBVIEW
                SteamService.closeApp(context, gameId, isOffline.value, chromiumProfileSync = isHtml5) { prefix ->
                    PathType.from(prefix).toAbsPath(container, gameId, SteamService.userSteamId!!.accountID)
                }.await()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.tag("Steam").e(t, "[Cloud Saves] Exception during close app sync for $gameId")
            }
            pushEaCloudSaves(context, appId, gameId)
            pushRockstarCloudSaves(context, appId, gameId)
            pushUbisoftCloudSaves(context, appId, gameId)
        }
    }

    private suspend fun pushEaCloudSaves(context: Context, appId: String, gameId: Int) {
        try {
            withContext(Dispatchers.IO) {
                val container = ContainerUtils.getContainer(context, appId)
                app.gamenative.service.ea.EaCloudSavesManager.syncAfterExit(context, container, gameId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.tag("EA").w("Cloud save push failed for $gameId: ${t.javaClass.simpleName}")
        }
    }

    private suspend fun pushRockstarCloudSaves(context: Context, appId: String, gameId: Int) {
        try {
            withContext(Dispatchers.IO) {
                val gameDir = File(SteamService.getAppDirPath(gameId))
                if (!app.gamenative.service.rockstar.RockstarLaunchSupport.isRockstarTitle(gameDir)) return@withContext
                val container = ContainerUtils.getContainer(context, appId)
                app.gamenative.service.rockstar.RockstarCloudSavesManager.syncAfterExit(context, container, gameDir)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.tag("RockstarCloud").w("Cloud save push failed for $gameId: ${t.javaClass.simpleName}")
        }
    }

    private suspend fun pushUbisoftCloudSaves(context: Context, appId: String, gameId: Int) {
        try {
            withContext(Dispatchers.IO) {
                if (!app.gamenative.service.ubisoft.UbisoftLaunchSupport.isUbisoftTitle(File(SteamService.getAppDirPath(gameId)))) return@withContext
                val container = ContainerUtils.getContainer(context, appId)
                app.gamenative.service.ubisoft.UbisoftCloudSavesManager.syncAfterExit(context, container, gameId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.tag("UbisoftCloud").w("Cloud save push failed for $gameId: ${t.javaClass.simpleName}")
        }
    }

    private fun startBootGameExitWatch(context: Context, appId: String) = viewModelScope.launch(Dispatchers.IO) {
        val exe = runCatching { ContainerUtils.getContainer(context, appId) }.getOrNull()?.executablePath
            ?.substringAfterLast('/')?.substringAfterLast('\\')?.lowercase() ?: return@launch
        if (!exe.endsWith(".exe")) return@launch
        var seenAt = 0L
        while (bootAwaitingGameWindow) {
            delay(200)
            val running = WineProcessSnapshotHelper.readFromProc().any { it.name.lowercase().endsWith(exe) }
            if (running && seenAt == 0L) seenAt = System.currentTimeMillis()
            if (seenAt != 0L && (!running || System.currentTimeMillis() - seenAt >= BOOT_GAME_SEEN_GRACE_MS)) {
                PluviaApp.events.emit(AndroidEvent.ClearBootingSplash)
                return@launch
            }
        }
    }

    fun onWindowMapped(context: Context, window: Window, appId: String) {
        viewModelScope.launch {
            // Hide the booting splash when a window is mapped. While a boot card is showing,
            // explorer's desktop window maps long before the game renders, so it must not
            // end it; with no card (or outside boot) any window map hides it as before.
            if (window.isApplicationWindow() && !WineProcessSnapshotHelper.isSystemProcessName(window.className)) {
                gameWindowSeen = true
            }
            val windowClass = window.className.trim().lowercase()
            if (PreInstallSteps.keepsBootSplash()) {
                Timber.tag("BootAdTrace").i("ignoring window map during a pre-install step: %s", window.className)
            } else if (bootAwaitingGameWindow && (windowClass.isEmpty() || windowClass == "explorer.exe")) {
                Timber.tag("BootAdTrace").i("ignoring shell window map: %s", window.className)
            } else {
                bootAwaitingGameWindow = false
                bootingSplashTimeoutJob?.cancel()
                bootingSplashTimeoutJob = null
                setShowBootingSplash(false)
                // See onClearBootingSplash's kdoc — broadcast so MainActivity's own instance clears
                // too when this call is actually running on ImmersiveXrActivity's separate instance.
                PluviaApp.events.emit(AndroidEvent.ClearBootingSplash)
            }

            if (ContainerUtils.extractGameSourceFromContainerId(appId) != GameSource.STEAM) {
                return@launch
            }

            val gameId = ContainerUtils.extractGameIdFromContainerId(appId)

            SteamService.getAppInfoOf(gameId)?.let { appInfo ->
                if (ActiveGameRegistry.get()?.appId == gameId) {
                    return@launch
                }

                val matchesLaunchConfig = SteamService.getWindowsLaunchInfos(gameId).any {
                    val gameExe = Paths.get(it.executable.replace('\\', '/')).name.lowercase()
                    val windowExe = window.className.lowercase()
                    gameExe == windowExe
                }
                val isGameWindow = matchesLaunchConfig ||
                    (window.isApplicationWindow() && !WineProcessSnapshotHelper.isSystemProcessName(window.className))

                if (isGameWindow) {
                    val steamProcessId = Process.myPid()
                    val processes = mutableListOf<AppProcessInfo>()
                    var currentWindow: Window = window
                    do {
                        var parentWindow: Window? = currentWindow.parent
                        val process = if (parentWindow != null && parentWindow.className.lowercase() != "explorer.exe") {
                            val processId = currentWindow.processId
                            val parentProcessId = parentWindow.processId
                            currentWindow = parentWindow

                            AppProcessInfo(processId, parentProcessId, false)
                        } else {
                            parentWindow = null

                            AppProcessInfo(currentWindow.processId, steamProcessId, true)
                        }
                        processes.add(process)
                    } while (parentWindow != null)

                    announceSteamGame(context, appId, gameId, processes)
                }
            }
        }
    }

    /**
     * The gamescope counterpart of [onWindowMapped]'s Steam report: no game window maps on this X
     * server, so the game's process comes from the Wine process list once gamescope shows content.
     */
    private fun announceGamescopeGameToSteam() {
        viewModelScope.launch {
            announceWindowlessGameToSteam { steamProcessId ->
                withContext(Dispatchers.IO) { WineProcessSnapshotHelper.readFromProc() }
                    .filterNot { WineProcessSnapshotHelper.isSystemProcessName(it.name) }
                    .take(1)
                    .map { AppProcessInfo(it.pid, steamProcessId, true) }
            }
        }
    }

    /**
     * The WebView counterpart of [onWindowMapped]'s Steam report: an HTML5 game runs in this app's own
     * process, which stands in for the game's.
     */
    private fun announceWebViewGameToSteam() {
        viewModelScope.launch {
            announceWindowlessGameToSteam { pid -> listOf(AppProcessInfo(pid, pid, true)) }
            // A pause before the first paint found no active game, so its countdown never started
            if (!PluviaApp.isNeverSuspendMode() && (PluviaApp.isOverlayPaused || !PluviaApp.isActivityInForeground)) {
                SteamService.onGameProcessesSuspended()
            }
        }
    }

    private suspend fun announceWindowlessGameToSteam(processes: suspend (steamProcessId: Int) -> List<AppProcessInfo>) {
        val appId = _state.value.launchedAppId
        if (appId.isEmpty() || ContainerUtils.extractGameSourceFromContainerId(appId) != GameSource.STEAM) {
            return
        }
        val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
        if (SteamService.getAppInfoOf(gameId) == null || ActiveGameRegistry.get()?.appId == gameId) {
            return
        }
        announceSteamGame(appContext, appId, gameId, processes(Process.myPid()))
    }

    private suspend fun announceSteamGame(context: Context, appId: String, gameId: Int, processes: List<AppProcessInfo>) {
        val installedBranch = SteamService.getInstalledApp(gameId)?.branch ?: "public"
        val game = GameProcessInfo(appId = gameId, branch = installedBranch, processes = processes)
        // Only notify Steam if we're not using real Steam
        // When launchRealSteam is true, let the real Steam client handle the "game is running" notification
        val shouldLaunchRealSteam = try {
            val container = ContainerUtils.getContainer(context, appId)
            // an html5 session never runs a Steam client; the wine flags survive a switch to html5 untouched.
            // Open Container boots wine even for html5, so it keeps the wine rule.
            val html5Session = container.runtime == com.winlator.container.Container.RUNTIME_WEBVIEW &&
                !_state.value.bootToContainer
            !html5Session && (container.isLaunchRealSteam() || container.isLaunchBionicSteam())
        } catch (e: Exception) {
            // Container might not exist, default to notifying Steam
            false
        }

        if (!shouldLaunchRealSteam) {
            ActiveGameRegistry.set(game)
            SteamService.notifyRunningProcesses(game)
        } else {
            ActiveGameRegistry.clear()
            Timber.tag("MainViewModel").i("Skipping Steam process notification - real Steam will handle this")
        }
    }

    fun onGameLaunchError(error: String) {
        viewModelScope.launch {
            // Hide the splash screen if it's still showing
            bootAwaitingGameWindow = false
            bootingSplashTimeoutJob?.cancel()
            bootingSplashTimeoutJob = null
            setShowBootingSplash(false)
            // See onClearBootingSplash's kdoc — broadcast so MainActivity's own instance clears
            // too when this call is actually running on ImmersiveXrActivity's separate instance.
            PluviaApp.events.emit(AndroidEvent.ClearBootingSplash)

            // You could also show an error dialog here if needed
            Timber.tag("MainViewModel").e("Game launch error: $error")
        }
    }

    /** The card's close control: drop the boot card for this boot, optionally turning the channel off. */
    fun dismissBootAd(optOut: Boolean) {
        val ad = _state.value.bootAd ?: return
        val now = System.currentTimeMillis()
        val dwellMs = now - bootAdShownAtMs
        Timber.tag("BootAdTrace").i("dismiss: ad=%s optOut=%s dwellMs=%d", ad.campaignId, optOut, dwellMs)
        ConversionTracker.track(
            "boot_ad_dismissed",
            mapOf(
                "campaign_id" to ad.campaignId,
                "sponsored" to ad.sponsored,
                "template" to ad.template,
                "opt_out" to optOut,
                "dwell_ms" to dwellMs,
            ),
        )
        if (optOut) {
            if (ad.sponsored) PrefManager.bootScreenAdsEnabled = false else PrefManager.bootScreenRecommendationsEnabled = false
            ConversionTracker.track(
                "boot_ad_opted_out",
                mapOf(
                    "campaign_id" to ad.campaignId,
                    "sponsored" to ad.sponsored,
                    "\$set" to mapOf((if (ad.sponsored) "boot_ads_enabled" else "boot_recs_enabled") to false),
                ),
            )
        }
        if (!bootAdDwellReported) {
            bootAdDwellReported = true
            val dwellSeconds = dwellMs / 1000L
            if (ad.sponsored) {
                ConversionTracker.bootAdShown(campaignId = ad.campaignId, dwellSeconds = dwellSeconds)
            } else {
                ConversionTracker.bootRecShown(campaignId = ad.campaignId, dwellSeconds = dwellSeconds)
            }
        }
        bootAdDismissedAtMs = now
        _state.update { it.copy(bootAd = null) }
    }

    /** The splash's back button: hide the splash and close the guest the way a blocked session does. */
    fun abortBoot() {
        viewModelScope.launch {
            Timber.tag("MainViewModel").i("Boot aborted from the splash")
            bootAwaitingGameWindow = false
            bootingSplashTimeoutJob?.cancel()
            bootingSplashTimeoutJob = null
            setShowBootingSplash(false)
            PluviaApp.events.emit(AndroidEvent.ClearBootingSplash)
            PluviaApp.events.emit(SteamEvent.ForceCloseApp)
        }
    }

}
