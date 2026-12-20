package app.gamenative.ui

import app.gamenative.service.store.StoreLaunchPrep
import app.gamenative.service.store.StoreGames
import android.content.Context
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.FileProvider
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import app.gamenative.BuildConfig
import app.gamenative.Constants
import app.gamenative.MainActivity
import app.gamenative.NetworkMonitor
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.enums.AppTheme
import app.gamenative.enums.LoginResult
import app.gamenative.enums.PathType
import app.gamenative.enums.SaveLocation
import app.gamenative.enums.SyncResult
import app.gamenative.events.AndroidEvent
import app.gamenative.filedetect.GameFileDetection
import app.gamenative.gamefixes.GameFixesRegistry
import app.gamenative.neuralscale.NeuralScalePayload
import app.gamenative.optimize.OptimizeController
import app.gamenative.service.ActiveGameRegistry
import app.gamenative.service.SteamService
import app.gamenative.service.download.SteamDownloadMode
import app.gamenative.service.ea.EaCloudPreference
import app.gamenative.service.ea.EaCloudSavesManager
import app.gamenative.service.ea.EaLaunchSupport
import app.gamenative.service.ea.EaLoginGate
import app.gamenative.service.rockstar.RockstarCloudPreference
import app.gamenative.service.rockstar.RockstarCloudSavesManager
import app.gamenative.service.rockstar.RockstarLaunchSupport
import app.gamenative.service.ubisoft.UbisoftCloudPreference
import app.gamenative.service.ubisoft.UbisoftCloudSavesManager
import app.gamenative.service.ubisoft.UbisoftExitOutcome
import app.gamenative.service.ubisoft.UbisoftLaunchSupport
import app.gamenative.service.ubisoft.UbisoftLoginGate
import app.gamenative.service.ubisoft.UbisoftAuthManager
import app.gamenative.service.ubisoft.UbisoftConstants
import app.gamenative.service.amazon.AmazonService
import app.gamenative.theme.ThemeManager
import app.gamenative.utils.ConversionTracker
import com.posthog.PostHog
import app.gamenative.ui.component.AchievementOverlay
import app.gamenative.ui.component.ConnectionStatusBanner
import app.gamenative.ui.component.GameInviteOverlay
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.api.AccountApi
import app.gamenative.billing.Membership
import app.gamenative.billing.PlayBilling
import app.gamenative.api.DebugReportApi
import app.gamenative.api.SupportApi
import app.gamenative.ui.component.dialog.AccountSignInDialog
import app.gamenative.ui.component.dialog.OptimizeCardHost
import app.gamenative.ui.component.dialog.ContainerConfigDialog
import app.gamenative.ui.component.dialog.DebugPreRunDialog
import app.gamenative.ui.component.dialog.DebugReportDialog
import app.gamenative.ui.component.dialog.DebugReportSignInBenefits
import app.gamenative.ui.component.dialog.DebugReportSignInHero
import app.gamenative.ui.component.dialog.debugReportUsesApp
import app.gamenative.ui.component.dialog.GameFeedbackDialog
import app.gamenative.ui.component.dialog.LoadingDialog
import app.gamenative.ui.component.dialog.MessageDialog
import app.gamenative.ui.component.dialog.state.DebugReportDialogState
import app.gamenative.ui.component.dialog.state.GameFeedbackDialogState
import app.gamenative.ui.component.dialog.state.MessageDialogState
import app.gamenative.ui.components.BootingSplash
import app.gamenative.ui.enums.AppOptionMenuType
import app.gamenative.ui.enums.ConnectionState
import app.gamenative.launch.AnticheatGate
import app.gamenative.launch.BaseGameGate
import app.gamenative.launch.LaunchReadiness
import app.gamenative.launch.SteamAgreementGate
import app.gamenative.ui.enums.DialogType
import app.gamenative.ui.enums.Orientation
import app.gamenative.ui.model.MainViewModel
import app.gamenative.ui.screen.DebugPaywallScreen
import app.gamenative.ui.screen.HomeScreen
import app.gamenative.ui.screen.PluviaScreen
import app.gamenative.ui.screen.login.UserLoginScreen
import app.gamenative.ui.screen.settings.SettingsScreen
import app.gamenative.ui.screen.support.SnackbarActionContent
import app.gamenative.ui.screen.support.SupportAppliedRun
import app.gamenative.ui.screen.support.SupportReplyEffects
import app.gamenative.ui.screen.support.SupportReportSubmitter
import app.gamenative.ui.screen.support.SupportScreen
import app.gamenative.ui.screen.support.SupportRunFollowUp
import app.gamenative.ui.screen.support.SupportSession
import app.gamenative.ui.screen.support.SupportUpgradeDialog
import app.gamenative.ui.screen.xserver.XServerScreen
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.util.LocalSnackbarHostController
import app.gamenative.ui.util.ErrorSoundOnDialog
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.ui.util.UiSoundCues
import app.gamenative.ui.util.UiSoundLifecycle
import app.gamenative.utils.BestConfigService
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.DebugReportUtils
import app.gamenative.utils.DebugRunParamsHolder
import app.gamenative.utils.HardwareUtils
import app.gamenative.utils.GameSessionId
import app.gamenative.utils.SessionReport
import app.gamenative.utils.PlatformAuthUtils
import app.gamenative.utils.CustomGameScanner
import app.gamenative.utils.ManifestInstaller
import app.gamenative.utils.GameFeedbackUtils
import app.gamenative.utils.IntentLaunchManager
import app.gamenative.utils.SteamUtils
import app.gamenative.utils.UpdateChecker
import app.gamenative.utils.UpdateInfo
import app.gamenative.utils.UpdateInstaller
import app.gamenative.utils.LaunchDependencies
import app.gamenative.utils.LaunchSkip
import app.gamenative.workshop.WorkshopManager
import app.gamenative.workshop.compatibility.SlayTheSpireModTheSpireCompatibility
import com.google.android.play.core.splitcompat.SplitCompat
import com.winlator.container.Container
import com.winlator.container.ContainerData
import com.winlator.container.ContainerManager
import com.winlator.core.StringUtils
import com.winlator.core.TarCompressorUtils
import com.winlator.xenvironment.ImageFSLegacyMigrator
import com.winlator.xenvironment.ImageFs
import com.winlator.xenvironment.ImageFsInstaller
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientObjects.ECloudPendingRemoteOperation
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import java.util.Date
import java.util.EnumSet
import kotlin.reflect.KFunction2
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

private const val PENDING_LAUNCH_TIMEOUT_MS = 10_000L
private const val STEAM_APP_INFO_AWAIT_MS = 30_000L
private const val PENDING_AFTER_SIGN_IN = "user is now logged in"
private const val SNACKBAR_SHOW_TIMEOUT_MS = 15_000L

/** Live offline flag of the Home entry; starts from its `offline` argument. */
private const val HOME_OFFLINE_STATE_KEY = "home_offline"

/** Used to suspend preLaunchApp while the user decides on large workshop updates. */
private var workshopUpdateDeferred: CompletableDeferred<Boolean>? = null

/** Used to suspend preLaunchApp while the user decides on a pending update for a real-Steam launch. */
private var steamUpdateDeferred: CompletableDeferred<Boolean>? = null

/** Valve Windows client tree (build 1788652215, 2026-09-03) + headless steam.exe for Real Steam mode; see extractSteamFiles. */
const val REAL_STEAM_CLIENT_ARCHIVE = "steamhost-20261214.tzst"

/** gbe_fork release-2026_09_27 experimental steamclient + ColdClientLoader, plus StubDRM64; see SteamUtils.replaceSteamclientDll. */
const val STEAM_EMULATOR_ARCHIVE = "experimental-drm-20261029.tzst"

private fun NavHostController.navigateFromLoginIfNeeded(
    targetRoute: String,
    logTag: String = "PluviaMain",
) {
    val currentRoute = currentDestination?.route
    if (currentRoute == PluviaScreen.LoginUser.route) {
        Timber.tag(logTag).i("Navigating from LoginUser to $targetRoute")
        navigate(targetRoute) {
            popUpTo(PluviaScreen.LoginUser.route) {
                inclusive = true
            }
        }
    }
}

private sealed class GameResolutionResult {
    data class Success(
        val finalAppId: String,
        val gameId: Int,
        val isSteamInstalled: Boolean,
        val isCustomGame: Boolean,
    ) : GameResolutionResult()
    data class NotFound(
        val gameId: Int,
        val originalAppId: String,
    ) : GameResolutionResult()
}

private fun resolveGameAppId(context: Context, appId: String): GameResolutionResult {
    val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
    val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
    val isInstalled = when (gameSource) {
        GameSource.STEAM -> {
            // isAppInstalled uses getAppInfoOf internally to derive the game dir name.
            // if the service hasn't started yet (instance==null), getAppInfoOf returns
            // null → empty dir name → marker check fails → false negative.
            // skip the redundant DB query and fall back to container existence.
            if (SteamService.getAppInfoOf(gameId) != null) {
                SteamService.isAppInstalled(gameId)
            } else {
                ContainerUtils.hasContainer(context, appId)
            }
        }

        GameSource.GOG -> {
            GOGService.isGameInstalled(gameId.toString())
        }

        GameSource.EPIC -> {
            EpicService.isGameInstalled(context, gameId)
        }

        GameSource.AMAZON -> {
            AmazonService.isGameInstalledByAppId(context, gameId)
        }

        GameSource.CUSTOM_GAME -> {
            CustomGameScanner.isGameInstalled(gameId)
        }

        else -> StoreGames.isInstalled(gameId)
    }

    if (!isInstalled) {
        return GameResolutionResult.NotFound(
            gameId = gameId,
            originalAppId = appId,
        )
    }

    val isSteamInstalled = gameSource == GameSource.STEAM && isInstalled
    val isCustomGame = gameSource == GameSource.CUSTOM_GAME

    return GameResolutionResult.Success(
        finalAppId = appId,
        gameId = gameId,
        isSteamInstalled = isSteamInstalled,
        isCustomGame = isCustomGame,
    )
}


/** Check if launch should be deferred — Steam needs login, GOG/Epic/Amazon need service startup */
private fun needsDeferLaunch(context: Context, appId: String): Boolean {
    val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
    return when (gameSource) {
        // with saved creds the launch path waits for the login itself and can fall back to offline
        GameSource.STEAM -> !SteamService.isLoggedIn && !SteamUtils.hasStoredCredentials()
        GameSource.GOG -> !GOGService.isRunning
        GameSource.EPIC -> !EpicService.isRunning
        GameSource.AMAZON -> !AmazonService.isRunning
        else -> false
    }
}

/** Store name when a deferred launch waits on a sign-in only the user can do, else null. */
private fun signInNeededFor(context: Context, appId: String): String? =
    when (ContainerUtils.extractGameSourceFromContainerId(appId)) {
        GameSource.STEAM -> "Steam".takeIf { !SteamService.isLoggedIn && !SteamUtils.hasStoredCredentials() }
        GameSource.GOG -> "GOG".takeIf { !GOGService.hasStoredCredentials(context) }
        GameSource.EPIC -> "Epic Games".takeIf { !EpicService.hasStoredCredentials(context) }
        GameSource.AMAZON -> "Amazon Games".takeIf { !AmazonService.hasStoredCredentials(context) }
        else -> null
    }

/** Show snackbar for a deferred launch based on what it waits for. Returns true if shown. */
private fun showDeferredLaunchSnackbar(context: Context, appId: String): Boolean {
    val store = signInNeededFor(context, appId)
    SnackbarManager.show(
        if (store != null) {
            context.getString(R.string.intent_launch_sign_in_required, store)
        } else {
            context.getString(R.string.intent_launch_service_pending)
        },
    )
    return true
}

/** Consume pending launch request only if it's a Steam login failure, and show failure snackbar. */
private fun consumePendingSteamLoginError(context: Context, preserveForResolution: Boolean = false) {
    val request = MainActivity.peekPendingLaunchRequest() ?: return
    val gameSource = ContainerUtils.extractGameSourceFromContainerId(request.appId)
    if (gameSource != GameSource.STEAM || SteamService.isLoggedIn) return
    if (!preserveForResolution) MainActivity.consumePendingLaunchRequest()
    SnackbarManager.show(context.getString(R.string.intent_launch_steam_login_failed))
}

private const val LAUNCH_PITCH_COOLDOWN_MS = 5 * 24 * 60 * 60 * 1000L

private fun trackMembershipPrompt(event: String, trigger: String) {
    if (PrefManager.usageAnalyticsEnabled) {
        PostHog.capture(
            event = event,
            properties = mapOf("trigger" to trigger),
        )
    }
}

private const val SUPPORT_PROMPT_SIGN_IN = "sign_in"

private fun trackAiDebugOffer(event: String, appId: String, trigger: String) {
    if (PrefManager.usageAnalyticsEnabled) {
        PostHog.capture(
            event = event,
            properties = mapOf(
                "game_name" to ContainerUtils.resolveGameName(appId),
                "game_store" to ContainerUtils.extractGameSourceFromContainerId(appId).name,
                "trigger" to trigger,
            ) + aiDebugContext(),
        )
    }
}

private fun aiDebugContext(): Map<String, Any> = mapOf(
    "install_source" to if (PlayBilling.isPlayInstall()) "play" else "other",
    "signed_in" to PrefManager.gameNativeSignedIn.value,
    "plan" to Membership.aiPlan(),
)

fun trackAiDebug(event: String, properties: Map<String, Any> = emptyMap()) {
    if (PrefManager.usageAnalyticsEnabled) {
        PostHog.capture(event = event, properties = properties + aiDebugContext())
    }
}

private fun trackGameLaunched(context: Context, appId: String) {
    val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
    val gameName = ContainerUtils.resolveGameName(appId)
    val attribution = if (gameSource == GameSource.STEAM) {
        ConversionTracker.campaignAttribution(runCatching { ContainerUtils.extractGameIdFromContainerId(appId) }.getOrNull())
    } else {
        emptyMap()
    }
    PostHog.capture(
        event = "game_launched",
        properties = mapOf(
            "game_name" to gameName,
            "game_store" to gameSource.name,
            "key_attestation_available" to PrefManager.keyAttestationAvailable,
            "play_integrity_available" to PrefManager.playIntegrityAvailable,
            "session_uuid" to GameSessionId.newLaunch(),
            "config_source" to SessionReport.launchConfigSource(context, appId),
        ) + attribution,
    )
}

private fun CoroutineScope.markAppliedReported(context: Context, state: DebugReportDialogState) {
    if (state.phase != DebugReportDialogState.PHASE_COMPOSE && state.phase != DebugReportDialogState.PHASE_ERROR) return
    launch(Dispatchers.IO) { SupportAppliedRun.markReported(context, state.appId) }
}

private data class LaunchIdentity(val appId: String, val instanceId: String)

private enum class IntentLaunchDisposition {
    ACCEPTED,
    BLOCKED,
    FAILED,
}

private fun startDebugRun(
    context: Context,
    viewModel: MainViewModel,
    appId: String,
    isOffline: Boolean,
    setMessageDialogState: (MessageDialogState) -> Unit,
) {
    if (appId.isEmpty()) return
    trackGameLaunched(context, appId)
    viewModel.setLaunchedAppId(appId)
    viewModel.setBootToContainer(false)
    viewModel.setTestGraphics(false)
    viewModel.setDiagnostics(false)
    viewModel.setDebugRun(true)
    val offline = isLaunchOffline(isOffline)
    viewModel.setOffline(offline)
    preLaunchApp(
        context = context,
        appId = appId,
        setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
        setLoadingProgress = viewModel::setLoadingDialogProgress,
        setLoadingMessage = viewModel::setLoadingDialogMessage,
        setMessageDialogState = setMessageDialogState,
        onSuccess = viewModel::launchApp,
        isOffline = offline,
        bootToContainer = false,
        launchInstanceId = viewModel.currentLaunchInstanceId(),
    )
}

/** Starts the game again after the Ubisoft stand-in asked for a new session. */
private fun relaunchUbisoft(
    context: Context,
    viewModel: MainViewModel,
    appId: String,
    setMessageDialogState: (MessageDialogState) -> Unit,
) {
    viewModel.setLaunchedAppId(appId)
    viewModel.setBootToContainer(false)
    preLaunchApp(
        context = context,
        appId = appId,
        setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
        setLoadingProgress = viewModel::setLoadingDialogProgress,
        setLoadingMessage = viewModel::setLoadingDialogMessage,
        setMessageDialogState = setMessageDialogState,
        onSuccess = viewModel::launchApp,
        isOffline = viewModel.isOffline.value,
        launchInstanceId = viewModel.currentLaunchInstanceId(),
    )
}

private fun ubisoftErrorMessage(context: Context, outcome: UbisoftExitOutcome): String = when {
    outcome !is UbisoftExitOutcome.Failed -> context.getString(R.string.ubisoft_error_session)
    outcome.exitCode == UbisoftConstants.EXIT_NOT_OWNED -> context.getString(R.string.ubisoft_error_not_owned)
    outcome.exitCode == UbisoftConstants.EXIT_ACTIVATION_REFUSED -> context.getString(R.string.ubisoft_error_activation)
    else -> context.getString(R.string.ubisoft_error_generic, outcome.exitCode)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PluviaMain(
    viewModel: MainViewModel = hiltViewModel(),
    navController: NavHostController = rememberNavController(),
    lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    val state by viewModel.state.collectAsStateWithLifecycle()

    var msgDialogState by rememberSaveable(stateSaver = MessageDialogState.Saver) {
        mutableStateOf(MessageDialogState(false))
    }
    var pendingSaveAppId by rememberSaveable { mutableStateOf<String?>(null) }
    var launchResolutionInProgress by remember { mutableStateOf(false) }
    var launchResolutionGeneration by remember { mutableIntStateOf(0) }
    var launchPreparationInProgress by remember { mutableStateOf(false) }
    val finishLaunchPreparation: () -> Unit = {
        scope.launch(Dispatchers.Main.immediate) { launchPreparationInProgress = false }
    }
    val setMessageDialogState: (MessageDialogState) -> Unit = { msgDialogState = it }
    LaunchedEffect(state.ubisoftJournalRecoveryMessage, state.ubisoftJournalRecoverySucceeded) {
        val message = state.ubisoftJournalRecoveryMessage ?: return@LaunchedEffect
        val succeeded = state.ubisoftJournalRecoverySucceeded == true
        setMessageDialogState(
            MessageDialogState(
                visible = true,
                type = if (succeeded) DialogType.NONE else DialogType.SYNC_FAIL,
                title = context.getString(
                    if (succeeded) R.string.downloads_status_complete else R.string.sync_error_title,
                ),
                message = message,
                dismissBtnText = context.getString(R.string.ok),
            ),
        )
        viewModel.clearUbisoftJournalRecoveryMessage()
    }
    var membershipPitchTrigger by rememberSaveable { mutableStateOf("launch") }

    var gameFeedbackState by rememberSaveable(stateSaver = GameFeedbackDialogState.Saver) {
        mutableStateOf(GameFeedbackDialogState(false))
    }

    var debugReportState by rememberSaveable(stateSaver = DebugReportDialogState.Saver) {
        mutableStateOf(DebugReportDialogState(false))
    }
    var debugPaywallReason by rememberSaveable { mutableStateOf<String?>(null) }
    var membershipPlansVisible by rememberSaveable { mutableStateOf(false) }
    var membershipSignInVisible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { Membership.refresh() }
    val plansRequested by Membership.plansRequested
    LaunchedEffect(plansRequested) {
        if (plansRequested) {
            Membership.plansRequested.value = false
            membershipPlansVisible = true
        }
    }
    var debugAccountPrompt by rememberSaveable { mutableStateOf<String?>(null) }
    var aiDebugOfferAppId by rememberSaveable { mutableStateOf("") }
    var aiDebugOfferTrigger by rememberSaveable { mutableStateOf("") }
    var debugPreRunVisible by rememberSaveable { mutableStateOf(false) }
    var debugPreRunAppId by rememberSaveable { mutableStateOf("") }
    var debugPreRunOffline by rememberSaveable { mutableStateOf(false) }
    val discordTokenPresent by PrefManager.discordRelayTokenPresent
    // "Use Discord instead" applies to the report being written; it is reset whenever the dialog opens.
    var debugReportUseDiscord by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!PrefManager.discordRelayTokenPresent.value) {
            PrefManager.discordRelayTokenPresent.value = withContext(Dispatchers.IO) {
                PrefManager.discordRelayToken.isNotEmpty()
            }
        }
    }

    var hasBack by rememberSaveable { mutableStateOf(navController.previousBackStackEntry?.destination?.route != null) }

    var isConnecting by rememberSaveable { mutableStateOf(false) }
    var shownPendingLaunchSnackbar by rememberSaveable { mutableStateOf(false) }
    // incremented each time a launch is deferred, so the timeout restarts per request
    var pendingLaunchGeneration by rememberSaveable { mutableIntStateOf(0) }

    var gameBackAction by remember { mutableStateOf<() -> Unit?>({}) }

    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }

    var openContainerConfigForAppId by rememberSaveable { mutableStateOf<String?>(null) }

    // Track if connection banner was dismissed by user
    var connectionBannerDismissed by rememberSaveable { mutableStateOf(false) }

    // suppress CONNECTING banner during first attempt; DISCONNECTED always shows
    var initialConnectDone by rememberSaveable { mutableStateOf(SteamService.isConnected) }

    // Track previous connection state to detect actual changes (not just recomposition)
    val previousConnectionState = remember { mutableStateOf(state.connectionState) }

    // Reset dismissed state only when connection state actually changes
    LaunchedEffect(state.connectionState) {
        if (previousConnectionState.value != state.connectionState) {
            connectionBannerDismissed = false
            previousConnectionState.value = state.connectionState
        }
        // first attempt resolved (connected or failed)
        if (state.connectionState != ConnectionState.CONNECTING) {
            initialConnectDone = true
        }
    }

    // Check for updates on app start
    LaunchedEffect(Unit) {
        if (BuildConfig.MODERN_ANDROID) return@LaunchedEffect
        val checkedUpdateInfo = UpdateChecker.checkForUpdate(context)
        if (checkedUpdateInfo != null) {
            val appVersionCode = BuildConfig.VERSION_CODE
            val serverVersionCode = checkedUpdateInfo.versionCode
            Timber.i("Update check: app versionCode=$appVersionCode, server versionCode=$serverVersionCode")
            if (appVersionCode < serverVersionCode) {
                updateInfo = checkedUpdateInfo
                viewModel.setUpdateInfo(checkedUpdateInfo)
            }
        }
    }

    // shared intent-launch path. resolves isOffline at the call site because intent launches can
    // arrive pre-login (cold-boot via stored creds) and downstream cloud-sync needs a settled answer.
    val launchIntentApp: (resolvedAppId: String, containerOverride: ContainerData?, execArgs: String?, temporaryOverrideAppId: String?) -> IntentLaunchDisposition = { resolvedAppId, containerOverride, execArgs, temporaryOverrideAppId ->
        val hasTemporaryOverride = containerOverride != null ||
            IntentLaunchManager.hasTemporaryOverride(temporaryOverrideAppId ?: resolvedAppId)
        fun discardTemporaryOverride() {
            if (!hasTemporaryOverride) return
            val overrideAppId = temporaryOverrideAppId ?: resolvedAppId
            if (overrideAppId == state.launchedAppId || overrideAppId == pendingSaveAppId) return
            IntentLaunchManager.restoreOriginalConfiguration(context, overrideAppId)
            IntentLaunchManager.clearTemporaryOverride(overrideAppId)
        }

        val requestedGameId = runCatching { ContainerUtils.extractGameIdFromContainerId(resolvedAppId) }.getOrNull()
        if (SteamService.keepAlive && requestedGameId != null && ActiveGameRegistry.get()?.appId == requestedGameId) {
            Timber.i("[PluviaMain]: Game $resolvedAppId already running; bringing XServer screen forward")
            discardTemporaryOverride()
            val currentRoute = navController.currentDestination?.route
            if (currentRoute != PluviaScreen.XServer.route && currentRoute != PluviaScreen.WebView.route) {
                navController.navigate(PluviaScreen.XServer.route)
            }
            IntentLaunchDisposition.ACCEPTED
        } else if (
            (SteamService.keepAlive && (PluviaApp.xEnvironment != null || PluviaApp.activeWebView != null)) ||
            debugReportState.visible || debugPaywallReason != null || membershipPlansVisible ||
            msgDialogState.visible || pendingSaveAppId != null ||
            launchResolutionInProgress || launchPreparationInProgress ||
            (state.launchedAppId.isNotBlank() &&
                navController.currentDestination?.route in setOf(PluviaScreen.XServer.route, PluviaScreen.WebView.route))
        ) {
            val pendingRequest = MainActivity.peekPendingLaunchRequest()
            val isPendingRequest = pendingRequest?.appId == resolvedAppId ||
                pendingRequest?.appId == temporaryOverrideAppId
            if (!isPendingRequest) discardTemporaryOverride()
            if (pendingSaveAppId != null) {
                SnackbarManager.show(context.getString(R.string.optimize_game_running))
            } else {
                msgDialogState = MessageDialogState(
                    visible = true,
                    type = DialogType.SYNC_FAIL,
                    title = context.getString(R.string.main_app_running_title),
                    message = context.getString(R.string.optimize_game_running),
                    dismissBtnText = context.getString(R.string.ok),
                )
            }
            IntentLaunchDisposition.BLOCKED
        } else {
            val overrideAppId = temporaryOverrideAppId ?: resolvedAppId
            val overrideApplied = try {
                containerOverride?.let { override ->
                    IntentLaunchManager.applyTemporaryConfigOverride(context, overrideAppId, override)
                }
                true
            } catch (e: Exception) {
                Timber.tag("IntentLaunch").e(e, "Failed to apply container config override for $overrideAppId")
                IntentLaunchManager.restoreOriginalConfiguration(context, overrideAppId)
                IntentLaunchManager.clearTemporaryOverride(overrideAppId)
                viewModel.setLoadingDialogVisible(false)
                SnackbarManager.show(context.getString(R.string.intent_launch_failed))
                false
            }
            if (overrideApplied) {
                val homeRoute = PluviaScreen.Home.route + "?offline={offline}"
                if (navController.currentDestination?.route != homeRoute) {
                    val homeEntry = listOfNotNull(
                        navController.currentBackStackEntry,
                        navController.previousBackStackEntry,
                    ).firstOrNull { it.destination.route == homeRoute }
                    val homeOffline = homeEntry?.savedStateHandle?.get<Boolean>(HOME_OFFLINE_STATE_KEY)
                        ?: homeEntry?.arguments?.getBoolean("offline")
                        ?: false
                    navController.navigate(PluviaScreen.Home.route + "?offline=$homeOffline") {
                        popUpTo(navController.graph.startDestinationId) { saveState = false }
                    }
                }
                MainActivity.wasLaunchedViaExternalIntent = true
                launchPreparationInProgress = true
                trackGameLaunched(context, resolvedAppId)
                viewModel.setLaunchedAppId(resolvedAppId)
                val launchInstanceId = viewModel.currentLaunchInstanceId()
                viewModel.setLoadingDialogVisible(true)
                viewModel.setBootToContainer(false)
                scope.launch(Dispatchers.IO) {
                    try {
                        val gameSource = ContainerUtils.extractGameSourceFromContainerId(resolvedAppId)
                        // resolveIntentLaunch already gave Steam its chance to log in
                        val isOffline = isLaunchOffline(gameSource == GameSource.STEAM && !SteamService.isLoggedIn)
                        // sync viewModel — dialog retries + replaceSteamApi read isOffline.value
                        viewModel.setOffline(isOffline)
                        preLaunchApp(
                            context = context,
                            appId = resolvedAppId,
                            useTemporaryOverride = hasTemporaryOverride,
                            setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                            setLoadingProgress = viewModel::setLoadingDialogProgress,
                            setLoadingMessage = viewModel::setLoadingDialogMessage,
                            setMessageDialogState = setMessageDialogState,
                            onSuccess = { launchContext, launchAppId, launchInstanceId ->
                                viewModel.launchAppWithArgs(launchContext, launchAppId, execArgs, launchInstanceId)
                            },
                            onPreparationFinished = finishLaunchPreparation,
                            isOffline = isOffline,
                            launchInstanceId = launchInstanceId,
                        )
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main.immediate) { launchPreparationInProgress = false }
                        throw e
                    }
                }
            }
            if (overrideApplied) IntentLaunchDisposition.ACCEPTED else IntentLaunchDisposition.FAILED
        }
    }

    // Steam answers "is it installed" from its service, so a launch with saved creds waits for
    // the login first; before that a game with no container yet reads as not installed.
    // afterSignIn: the library is still syncing right after a sign-in, and a launch before the
    // game's info arrives starts the container with no executable.
    val resolveIntentLaunch: (
        appId: String,
        afterSignIn: Boolean,
        onInstalled: (finalAppId: String) -> Unit,
        onResolutionFailed: () -> Unit,
    ) -> Unit = resolveIntentLaunch@{ appId, afterSignIn, onInstalled, onResolutionFailed ->
        if (launchResolutionInProgress || launchPreparationInProgress) {
            SnackbarManager.show(context.getString(R.string.optimize_game_running))
            return@resolveIntentLaunch
        }
        launchResolutionGeneration++
        val resolutionGeneration = launchResolutionGeneration
        launchResolutionInProgress = true
        var isWaitingForResolution = false
        val resolve = resolve@{
            if (launchResolutionGeneration != resolutionGeneration) return@resolve
            when (val resolution = resolveGameAppId(context, appId)) {
                is GameResolutionResult.Success -> {
                    if (isWaitingForResolution) viewModel.setLoadingDialogVisible(false)
                    if (launchResolutionGeneration == resolutionGeneration) launchResolutionInProgress = false
                    onInstalled(resolution.finalAppId)
                }

                is GameResolutionResult.NotFound -> {
                    if (launchResolutionGeneration == resolutionGeneration) launchResolutionInProgress = false
                    onResolutionFailed()
                    val appName = ContainerUtils.resolveGameName(resolution.originalAppId)
                    Timber.tag("IntentLaunch").w("Game not installed: $appName ($appId)")
                    viewModel.setLoadingDialogVisible(false)
                    msgDialogState = MessageDialogState(
                        visible = true,
                        type = DialogType.SYNC_FAIL,
                        title = context.getString(R.string.game_not_installed_title),
                        message = context.getString(R.string.game_not_installed_message, appName),
                        dismissBtnText = context.getString(R.string.ok),
                    )
                }
            }
        }
        val isSteam = ContainerUtils.extractGameSourceFromContainerId(appId) == GameSource.STEAM
        val waitForLogin = isSteam && !SteamService.isLoggedIn && NetworkMonitor.hasInternet.value
        val waitForAppInfo = isSteam && afterSignIn
        isWaitingForResolution = waitForLogin || waitForAppInfo
        if (isWaitingForResolution) {
            viewModel.setLoadingDialogVisible(true)
            viewModel.setLoadingDialogMessage(context.getString(R.string.connecting_to_steam))
            viewModel.setLoadingDialogProgress(-1f)
            scope.launch {
                try {
                    if (waitForLogin) SteamUtils.awaitSteamLogin()
                    if (waitForAppInfo) {
                        val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
                        withTimeoutOrNull(STEAM_APP_INFO_AWAIT_MS) {
                            while (withContext(Dispatchers.IO) { SteamService.getAppInfoOf(gameId)?.receivedPICS } != true) {
                                delay(500)
                            }
                        }
                    }
                    resolve()
                } finally {
                    if (launchResolutionGeneration == resolutionGeneration && launchResolutionInProgress) {
                        launchResolutionInProgress = false
                        viewModel.setLoadingDialogVisible(false)
                    }
                }
            }
        } else {
            try {
                resolve()
            } finally {
                if (launchResolutionGeneration == resolutionGeneration) launchResolutionInProgress = false
            }
        }
    }

    // process pending launch request from cold start (event bus has no replay)
    LaunchedEffect(Unit) {
        if (launchResolutionInProgress || launchPreparationInProgress) return@LaunchedEffect
        val launchRequest = MainActivity.peekPendingLaunchRequest() ?: return@LaunchedEffect
        Timber.i("[PluviaMain]: Processing pending launch request for app ${launchRequest.appId}")
        if (needsDeferLaunch(context, launchRequest.appId)) {
            pendingLaunchGeneration++
            shownPendingLaunchSnackbar = showDeferredLaunchSnackbar(context, launchRequest.appId)
            return@LaunchedEffect
        }
        resolveIntentLaunch(
            launchRequest.appId,
            false,
            { finalAppId ->
                val accepted = launchIntentApp(
                    finalAppId,
                    launchRequest.containerConfig,
                    launchRequest.execArgs,
                    launchRequest.appId.takeIf { launchRequest.containerConfig != null },
                )
                if (accepted != IntentLaunchDisposition.BLOCKED) {
                    MainActivity.consumePendingLaunchRequest(launchRequest)
                }
            },
            { MainActivity.consumePendingLaunchRequest(launchRequest) },
        )
    }

    // timeout stale pending requests — if service never starts, don't hang indefinitely
    // keyed on generation so timeout restarts each time a new request is deferred
    LaunchedEffect(pendingLaunchGeneration, launchResolutionInProgress, launchPreparationInProgress) {
        if (pendingLaunchGeneration == 0) return@LaunchedEffect
        delay(PENDING_LAUNCH_TIMEOUT_MS)
        if (launchResolutionInProgress || launchPreparationInProgress) return@LaunchedEffect
        MainActivity.peekPendingLaunchRequest()?.let { request ->
            val waitsOnSignIn = signInNeededFor(context, request.appId) != null
            // a Steam sign-in takes the user longer than this; the request stays until they finish
            if (waitsOnSignIn && ContainerUtils.extractGameSourceFromContainerId(request.appId) == GameSource.STEAM) return@let
            if (needsDeferLaunch(context, request.appId)) {
                Timber.tag("IntentLaunch").w("Pending launch timed out for ${request.appId}")
                MainActivity.consumePendingLaunchRequest()
                // the sign-in snackbar already named the cause
                if (!waitsOnSignIn) SnackbarManager.show(context.getString(R.string.intent_launch_service_timeout))
            }
        }
    }

    // shared handler for deferred intent launches (Steam login, GOG/Epic/Amazon service startup)
    val processPendingLaunch: (String) -> Unit = processPendingLaunch@{ reason ->
        // Leave the request pending until resolution succeeds or reports that the game is unavailable.
        if (launchResolutionInProgress || launchPreparationInProgress) return@processPendingLaunch
        val launchRequest = MainActivity.peekPendingLaunchRequest() ?: return@processPendingLaunch
        resolveIntentLaunch(
            launchRequest.appId,
            reason == PENDING_AFTER_SIGN_IN,
            { finalAppId ->
                // finalAppId — track what actually launched (may differ from launchRequest.appId after resolution)
                val accepted = launchIntentApp(
                    finalAppId,
                    launchRequest.containerConfig,
                    launchRequest.execArgs,
                    launchRequest.appId.takeIf { launchRequest.containerConfig != null },
                )
                if (accepted != IntentLaunchDisposition.BLOCKED) {
                    MainActivity.consumePendingLaunchRequest(launchRequest)
                }
            },
            { MainActivity.consumePendingLaunchRequest(launchRequest) },
        )
    }

    LaunchedEffect(
        launchResolutionInProgress,
        launchPreparationInProgress,
        pendingLaunchGeneration,
        state.launchedAppId,
        msgDialogState.visible,
        pendingSaveAppId,
        debugReportState.visible,
        debugPaywallReason,
        membershipPlansVisible,
    ) {
        if (launchResolutionInProgress || launchPreparationInProgress ||
            msgDialogState.visible || pendingSaveAppId != null ||
            debugReportState.visible || debugPaywallReason != null || membershipPlansVisible
        ) return@LaunchedEffect
        val pending = MainActivity.peekPendingLaunchRequest() ?: return@LaunchedEffect
        if (needsDeferLaunch(context, pending.appId)) return@LaunchedEffect
        // Let the resolver own Steam's login wait and offline fallback for deferred requests too.
        processPendingLaunch("launch became available")
    }

    LaunchedEffect(Unit) {
        viewModel.uiEvent.collect { event ->
            when (event) {
                MainViewModel.MainUiEvent.LaunchPreparationFinished -> {
                    launchPreparationInProgress = false
                }

                MainViewModel.MainUiEvent.LaunchApp -> {
                    launchPreparationInProgress = false
                    // bootToContainer (Open Container) forces wine routing for html5.
                    if (!state.bootToContainer &&
                        withContext(Dispatchers.IO) {
                            app.gamenative.html5.host.Html5Routing.isHtml5App(context, state.launchedAppId)
                        }
                    ) {
                        navController.navigate(PluviaScreen.WebView.route)
                        return@collect
                    }
                    navController.navigate(PluviaScreen.XServer.route)
                }

                is MainViewModel.MainUiEvent.ExternalGameLaunch -> {
                    Timber.i("[PluviaMain]: Received ExternalGameLaunch UI event for app ${event.appId}")

                    val serviceUnavailable = needsDeferLaunch(context, event.appId)
                    if (launchResolutionInProgress && !launchPreparationInProgress) {
                        launchResolutionGeneration++
                        launchResolutionInProgress = false
                        viewModel.setLoadingDialogVisible(false)
                    }
                    val launchBusy = launchResolutionInProgress || launchPreparationInProgress
                    if (serviceUnavailable || launchBusy) {
                        MainActivity.setPendingLaunchRequest(
                            IntentLaunchManager.LaunchRequest(
                                appId = event.appId,
                                containerConfig = event.containerConfig,
                                execArgs = event.execArgs,
                            )
                        )
                        pendingLaunchGeneration++
                        shownPendingLaunchSnackbar = if (serviceUnavailable) {
                            showDeferredLaunchSnackbar(context, event.appId)
                        } else {
                            SnackbarManager.show(context.getString(R.string.optimize_game_running))
                            false
                        }
                        return@collect
                    }

                    resolveIntentLaunch(
                        event.appId,
                        false,
                        { finalAppId ->
                            val disposition = launchIntentApp(
                                finalAppId,
                                event.containerConfig,
                                event.execArgs,
                                event.appId.takeIf { event.containerConfig != null },
                            )
                            if (disposition == IntentLaunchDisposition.BLOCKED) {
                                MainActivity.setPendingLaunchRequest(
                                    IntentLaunchManager.LaunchRequest(
                                        appId = event.appId,
                                        containerConfig = event.containerConfig,
                                        execArgs = event.execArgs,
                                    )
                                )
                                pendingLaunchGeneration++
                            }
                        },
                        {},
                    )
                }

                MainViewModel.MainUiEvent.OnBackPressed -> {
                    if (debugPaywallReason != null) {
                        debugPaywallReason = null
                        debugReportState = debugReportState.copy(
                            visible = true,
                            phase = DebugReportDialogState.PHASE_COMPOSE,
                        )
                    } else if (debugReportState.visible) {
                        if (debugReportState.phase != DebugReportDialogState.PHASE_SENDING) {
                            debugReportState = debugReportState.copy(visible = false)
                            SteamService.keepAlive = false
                            scope.markAppliedReported(context, debugReportState)
                        }
                    } else if (SteamService.keepAlive){
                        gameBackAction?.invoke() ?: run { navController.popBackStack() }
                    } else if (hasBack) {
                        // TODO: check if back leads to log out and present confidence modal
                        navController.popBackStack()
                    } else {
                        // TODO: quit app?
                    }
                }

                MainViewModel.MainUiEvent.OnLoggedOut -> {
                    // Clear persisted route so next login starts fresh from Home
                    viewModel.clearPersistedRoute()
                    // Pop stack and go back to login
                    navController.popBackStack(
                        route = PluviaScreen.LoginUser.route,
                        inclusive = false,
                        saveState = false,
                    )
                }

                is MainViewModel.MainUiEvent.OnLogonEnded -> {
                    when (event.result) {
                        LoginResult.Success -> {
                            val pending = MainActivity.peekPendingLaunchRequest()
                            if (pending != null && !needsDeferLaunch(context, pending.appId)) {
                                processPendingLaunch(PENDING_AFTER_SIGN_IN)
                            } else if (pending == null && PluviaApp.xEnvironment == null) {
                                val currentRoute = navController.currentDestination?.route
                                val targetRoute = viewModel.getPersistedRoute() ?: PluviaScreen.Home.route
                                if (currentRoute == PluviaScreen.LoginUser.route) {
                                    navController.navigateFromLoginIfNeeded(targetRoute, "LogonEnded")
                                } else if (currentRoute == PluviaScreen.Home.route + "?offline={offline}") {
                                    // Go online in place: re-navigating would rebuild Home and
                                    // flash the library back to its loading state.
                                    val homeEntry = navController.currentBackStackEntry
                                    val isCurrentlyOffline = homeEntry?.savedStateHandle?.get<Boolean>(HOME_OFFLINE_STATE_KEY)
                                        ?: homeEntry?.arguments?.getBoolean("offline")
                                        ?: false
                                    if (isCurrentlyOffline) {
                                        homeEntry?.savedStateHandle?.set(HOME_OFFLINE_STATE_KEY, false)
                                    }
                                }
                            }
                        }

                        LoginResult.Failed -> {
                            Timber.i("Login failed: ${event.result}")
                            consumePendingSteamLoginError(context, preserveForResolution = launchResolutionInProgress)
                        }

                        else -> {
                            Timber.i("Received non-result: ${event.result}")
                        }
                    }
                }

                is MainViewModel.MainUiEvent.SteamDisconnected -> {
                    if (event.isTerminal) {
                        shownPendingLaunchSnackbar = false
                        consumePendingSteamLoginError(context, preserveForResolution = launchResolutionInProgress)
                    } else if (!shownPendingLaunchSnackbar) {
                        val appId = MainActivity.peekPendingLaunchRequest()?.appId
                        if (appId != null && needsDeferLaunch(context, appId)) {
                            shownPendingLaunchSnackbar = true
                            SnackbarManager.show(context.getString(R.string.intent_launch_steam_pending))
                        }
                    }
                }

                MainViewModel.MainUiEvent.ServiceReady -> {
                    val pending = MainActivity.peekPendingLaunchRequest()
                    // a Steam request is released by the logon result, not by a store service starting
                    // mid sign-in (creds are saved before the logon completes)
                    if (pending != null && !needsDeferLaunch(context, pending.appId) &&
                        ContainerUtils.extractGameSourceFromContainerId(pending.appId) != GameSource.STEAM
                    ) {
                        processPendingLaunch("service now ready")
                    }
                }

                MainViewModel.MainUiEvent.ShowDiscordSupportDialog -> {
                    msgDialogState = MessageDialogState(
                        visible = true,
                        type = DialogType.DISCORD,
                        title = context.getString(R.string.main_discord_support_title),
                        message = context.getString(R.string.main_discord_support_message),
                        confirmBtnText = context.getString(R.string.main_open_discord),
                        dismissBtnText = context.getString(R.string.close),
                    )
                }

                is MainViewModel.MainUiEvent.ShowGameFeedbackDialog -> {
                    gameFeedbackState = GameFeedbackDialogState(
                        visible = true,
                        appId = event.appId,
                    )
                }

                is MainViewModel.MainUiEvent.ShowMembershipPitch -> {
                    val gameName = ContainerUtils.resolveGameName(event.appId)
                    PrefManager.lastWarmPitchTime = System.currentTimeMillis()
                    membershipPitchTrigger = event.trigger
                    trackMembershipPrompt("membership_prompt_shown", event.trigger)
                    msgDialogState = MessageDialogState(
                        visible = true,
                        type = DialogType.SUPPORT,
                        title = if (event.trigger == "five_star") {
                            context.getString(R.string.pitch_five_star_title, gameName)
                        } else {
                            context.getString(R.string.pitch_session_title, gameName)
                        },
                        message = Membership.pitchMessage(context),
                        confirmBtnText = context.getString(R.string.main_join_kofi),
                        dismissBtnText = context.getString(R.string.close),
                    )
                }

                is MainViewModel.MainUiEvent.ShowDebugReportDialog -> {
                    val runConversationId = SupportSession.conversationForRun(event.appId)
                    if (runConversationId != null) {
                        SupportRunFollowUp.start(context, event.appId, runConversationId, viewModel.pendingDebugReport(event.appId))
                        SupportSession.pendingConversationId.value = runConversationId
                    } else {
                        debugReportState = DebugReportDialogState(
                            visible = true,
                            appId = event.appId,
                            gameName = withContext(Dispatchers.IO) { ContainerUtils.resolveGameName(event.appId) },
                            deviceName = HardwareUtils.getMachineName(),
                            issueText = withContext(Dispatchers.IO) { SupportAppliedRun.pending(context, event.appId)?.issueText }.orEmpty(),
                            preparing = true,
                        )
                        scope.launch {
                            AccountApi.loadSignedInState()
                            SupportApi.checkAvailability()
                        }
                        trackAiDebug(
                            "ai_debug_report_shown",
                            mapOf("discord_linked" to PrefManager.discordRelayTokenPresent.value),
                        )
                    }
                }

                is MainViewModel.MainUiEvent.UbisoftExit -> {
                    val outcome = event.outcome
                    if (outcome !is UbisoftExitOutcome.Failed &&
                        UbisoftLaunchSupport.shouldRetrySignIn(ContainerUtils.extractGameIdFromContainerId(event.appId))
                    ) {
                        if (outcome == UbisoftExitOutcome.SessionRejected) {
                            Timber.i("Ubisoft session refused by the launcher, signing in again")
                            withContext(Dispatchers.IO) { UbisoftAuthManager.logout(context) }
                        }
                        relaunchUbisoft(context, viewModel, event.appId, setMessageDialogState)
                    } else {
                        msgDialogState = MessageDialogState(
                            visible = true,
                            type = DialogType.SYNC_FAIL,
                            title = context.getString(R.string.ubisoft_error_title),
                            message = ubisoftErrorMessage(context, outcome),
                            dismissBtnText = context.getString(R.string.ok),
                        )
                    }
                }

                is MainViewModel.MainUiEvent.ShowAiDebugOffer -> {
                    aiDebugOfferAppId = event.appId
                    aiDebugOfferTrigger = event.trigger
                    AccountApi.loadSignedInState()
                    trackAiDebugOffer("ai_debug_offer_shown", event.appId, event.trigger)
                    val offerMessage = context.getString(
                        R.string.debug_offer_message,
                        ContainerUtils.resolveGameName(event.appId),
                    )
                    val trialNote = if (Membership.aiTrialOffered()) " " + context.getString(R.string.debug_trial_note) else ""
                    msgDialogState = MessageDialogState(
                        visible = true,
                        type = DialogType.AI_DEBUG_OFFER,
                        title = context.getString(R.string.debug_offer_title),
                        message = offerMessage + trialNote,
                        confirmBtnText = context.getString(R.string.debug_offer_confirm),
                        dismissBtnText = context.getString(R.string.close),
                    )
                }
            }
        }
    }

    LaunchedEffect(navController) {
        Timber.i("navController changed")

        if (!state.hasLaunched) {
            viewModel.setHasLaunched(true)

            Timber.i("Creating on destination changed listener")

            PluviaApp.onDestinationChangedListener = NavController.OnDestinationChangedListener { _, destination, _ ->
                Timber.i("onDestinationChanged to ${destination.route}")
                // in order not to trigger the screen changed launch effect
                viewModel.setCurrentScreen(destination.route)
            }
            PluviaApp.events.emit(AndroidEvent.StartOrientator)
        } else {
            PluviaApp.onDestinationChangedListener?.let {
                navController.removeOnDestinationChangedListener(it)
            }
        }

        PluviaApp.onDestinationChangedListener?.let {
            navController.addOnDestinationChangedListener(it)
        }
    }

    // TODO merge to VM?
    LaunchedEffect(state.currentScreen) {
        // do the following each time we navigate to a new screen
        if (state.resettedScreen != state.currentScreen) {
            viewModel.setScreen()
            // Log.d("PluviaMain", "Screen changed to $currentScreen, resetting some values")
            // TODO: remove this if statement once XServerScreen orientation change bug is fixed
            if (state.currentScreen != PluviaScreen.XServer) {
                // Hide or show status bar based on if in game or not
                val shouldShowStatusBar = !PrefManager.hideStatusBarWhenNotInGame
                PluviaApp.events.emit(AndroidEvent.SetSystemUIVisibility(shouldShowStatusBar))

                // reset system ui visibility based on user preference
                // TODO: add option for user to set
                // reset available orientations
                PluviaApp.events.emit(AndroidEvent.SetAllowedOrientation(EnumSet.of(Orientation.UNSPECIFIED)))
            }
            // find out if back is available
            hasBack = navController.previousBackStackEntry?.destination?.route != null
        }
    }

    LaunchedEffect(Unit) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Only attempt reconnection if not already connected/connecting and not in offline mode
            val shouldAttemptReconnect = !state.isSteamConnected &&
                !isConnecting &&
                !SteamService.keepAlive

            if (shouldAttemptReconnect) {
                Timber.d("[PluviaMain]: Steam not connected - attempting reconnection")
                isConnecting = true
                viewModel.startConnecting()
                context.startForegroundService(Intent(context, SteamService::class.java))
            }

            // Start GOGService if user has GOG
            if (app.gamenative.service.gog.GOGService.hasStoredCredentials(context) &&
                !app.gamenative.service.gog.GOGService.isRunning
            ) {
                Timber.tag("GOG").d("[PluviaMain]: Starting GOGService for logged-in user")
                app.gamenative.service.gog.GOGService.start(context)
            } else {
                Timber.tag("GOG").d("GOG SERVICE Not going to start: ${app.gamenative.service.gog.GOGService.isRunning}")
            }

            // Start EpicService if user has Epic credentials
            if (app.gamenative.service.epic.EpicService.hasStoredCredentials(context) &&
                !app.gamenative.service.epic.EpicService.isRunning
            ) {
                Timber.d("[PluviaMain]: Starting EpicService for logged-in user")
                app.gamenative.service.epic.EpicService.start(context)
            }

            // Start AmazonService if user has Amazon credentials
            if (AmazonService.hasStoredCredentials(context) &&
                !AmazonService.isRunning
            ) {
                Timber.d("[PluviaMain]: Starting AmazonService for logged-in user")
                AmazonService.start(context)
            }

            // Handle navigation when already logged in (e.g., app resumed with active session)
            // Only navigate if currently on LoginUser screen to avoid disrupting user's current view
            if (PlatformAuthUtils.isSignedInToAnyPlatform(context) && !SteamService.keepAlive) {
                val baseRoute = viewModel.getPersistedRoute() ?: PluviaScreen.Home.route
                val targetRoute = if (SteamService.isLoggedIn) {
                    baseRoute
                } else {
                    // Non-Steam platforms: ensure offline param for Home
                    if (baseRoute.startsWith(PluviaScreen.Home.route)) {
                        PluviaScreen.Home.route + "?offline=true"
                    } else {
                        baseRoute
                    }
                }
                navController.navigateFromLoginIfNeeded(targetRoute, "ResumeSession")
            }
        }
    }

    // Listen for connection state changes - reset local isConnecting flag
    LaunchedEffect(state.isSteamConnected) {
        if (state.isSteamConnected) {
            isConnecting = false
        }
    }

    // Listen for save container config prompt
    val onPromptSaveConfig: (AndroidEvent.PromptSaveContainerConfig) -> Unit = { event ->
        pendingSaveAppId = event.appId
        msgDialogState = MessageDialogState(
            visible = true,
            type = DialogType.SAVE_CONTAINER_CONFIG,
            title = context.getString(R.string.save_container_settings_title),
            message = context.getString(R.string.save_container_settings_message),
            confirmBtnText = context.getString(R.string.save),
            dismissBtnText = context.getString(R.string.discard),
        )
    }

    // Listen for game feedback request
    val onShowGameFeedback: (AndroidEvent.ShowGameFeedback) -> Unit = { event ->
        gameFeedbackState = GameFeedbackDialogState(
            visible = true,
            appId = event.appId,
        )
    }

    LaunchedEffect(Unit) {
        PluviaApp.events.on<AndroidEvent.PromptSaveContainerConfig, Unit>(onPromptSaveConfig)
        PluviaApp.events.on<AndroidEvent.ShowGameFeedback, Unit>(onShowGameFeedback)
    }

    DisposableEffect(Unit) {
        onDispose {
            PluviaApp.events.off<AndroidEvent.PromptSaveContainerConfig, Unit>(onPromptSaveConfig)
            PluviaApp.events.off<AndroidEvent.ShowGameFeedback, Unit>(onShowGameFeedback)
        }
    }

    ErrorSoundOnDialog(msgDialogState.visible, msgDialogState.type)
    val onDismissRequest: (() -> Unit)?
    val onDismissClick: (() -> Unit)?
    val onConfirmClick: (() -> Unit)?
    var onActionClick: (() -> Unit)? = null
    when (msgDialogState.type) {
        DialogType.DISCORD -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                uriHandler.openUri("https://discord.gg/2hKv4VfZfE")
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.SUPPORT -> {
            onConfirmClick = {
                trackMembershipPrompt("membership_prompt_clicked", membershipPitchTrigger)
                msgDialogState = MessageDialogState(visible = false)
                membershipPlansVisible = true
            }
            onDismissRequest = {
                msgDialogState = MessageDialogState(visible = false)
            }
            onDismissClick = {
                msgDialogState = MessageDialogState(visible = false)
            }
        }

        DialogType.SYNC_CONFLICT -> {
            onConfirmClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    preferredSave = SaveLocation.Remote,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    preferredSave = SaveLocation.Local,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissRequest = {
                msgDialogState = MessageDialogState(false)
            }
        }

        DialogType.EA_SYNC_CONFLICT -> {
            onConfirmClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    eaPreferredSave = SaveLocation.Remote,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    eaPreferredSave = SaveLocation.Local,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissRequest = {
                msgDialogState = MessageDialogState(false)
            }
        }

        DialogType.ROCKSTAR_SYNC_CONFLICT -> {
            onConfirmClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    rockstarPreferredSave = SaveLocation.Remote,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    rockstarPreferredSave = SaveLocation.Local,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissRequest = {
                msgDialogState = MessageDialogState(false)
            }
        }

        DialogType.UBISOFT_SYNC_CONFLICT -> {
            onConfirmClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    ubisoftPreferredSave = SaveLocation.Remote,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissClick = {
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    ubisoftPreferredSave = SaveLocation.Local,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
                msgDialogState = MessageDialogState(false)
            }
            onDismissRequest = {
                msgDialogState = MessageDialogState(false)
            }
        }

        DialogType.UBISOFT_JOURNAL_RECOVERY -> {
            onConfirmClick = confirm@{
                val recoveryAppId = msgDialogState.targetAppId
                if (recoveryAppId == null) {
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.SYNC_FAIL,
                            title = context.getString(R.string.sync_error_title),
                            message = context.getString(R.string.ubisoft_journal_recovery_failed),
                            dismissBtnText = context.getString(R.string.ok),
                        ),
                    )
                    return@confirm
                }
                setMessageDialogState(MessageDialogState(false))
                viewModel.recoverUnreadableUbisoftJournal(recoveryAppId)
            }
            onDismissClick = { setMessageDialogState(MessageDialogState(false)) }
            onDismissRequest = { setMessageDialogState(MessageDialogState(false)) }
        }

        DialogType.SYNC_FAIL -> {
            onConfirmClick = null
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }


        DialogType.EXECUTABLE_NOT_FOUND -> {
            onConfirmClick = null
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
            onActionClick = {
                setMessageDialogState(MessageDialogState(false))
                openContainerConfigForAppId = state.launchedAppId
            }
        }

        DialogType.SYNC_IN_PROGRESS -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    skipCloudSync = true,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.PENDING_UPLOAD_IN_PROGRESS -> {
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
            onConfirmClick = null
        }

        DialogType.PENDING_UPLOAD -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    ignorePendingOperations = true,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.APP_SESSION_ACTIVE -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    ignorePendingOperations = true,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.ACCOUNT_SESSION_ACTIVE -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                viewModel.viewModelScope.launch {
                    // Kick only the game on the other device and wait briefly for confirmation
                    SteamService.kickPlayingSession(onlyGame = true)
                    preLaunchApp(
                        context = context,
                        appId = state.launchedAppId,
                        setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                        setLoadingProgress = viewModel::setLoadingDialogProgress,
                        setLoadingMessage = viewModel::setLoadingDialogMessage,
                        setMessageDialogState = setMessageDialogState,
                        onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                        isOffline = viewModel.isOffline.value,
                        launchInstanceId = viewModel.currentLaunchInstanceId(),
                    )
                }
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.APP_SESSION_SUSPENDED -> {
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
            onConfirmClick = null
        }

        DialogType.PENDING_OPERATION_NONE -> {
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
            onConfirmClick = null
        }

        DialogType.MULTIPLE_PENDING_OPERATIONS -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                preLaunchApp(
                    context = context,
                    appId = state.launchedAppId,
                    ignorePendingOperations = true,
                    setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                    setLoadingProgress = viewModel::setLoadingDialogProgress,
                    setLoadingMessage = viewModel::setLoadingDialogMessage,
                    setMessageDialogState = setMessageDialogState,
                    onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                    isOffline = viewModel.isOffline.value,
                    bootToContainer = state.bootToContainer,
                    launchInstanceId = viewModel.currentLaunchInstanceId(),
                )
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.CRASH -> {
            onDismissClick = null
            onDismissRequest = {
                viewModel.setHasCrashedLastStart(false)
                setMessageDialogState(MessageDialogState(false))
            }
            onConfirmClick = {
                viewModel.setHasCrashedLastStart(false)
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.SAVE_CONTAINER_CONFIG -> {
            onConfirmClick = {
                // Save the container config permanently
                pendingSaveAppId?.let { appId ->
                    IntentLaunchManager.getEffectiveContainerConfig(context, appId)?.let { config ->
                        ContainerUtils.applyToContainer(context, appId, config)
                        Timber.i("[PluviaMain]: Saved container configuration for app $appId")
                    }
                    // Clear the temporary override after saving
                    IntentLaunchManager.clearTemporaryOverride(appId)
                }
                pendingSaveAppId = null
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissClick = {
                // Discard the temporary config and restore original
                pendingSaveAppId?.let { appId ->
                    IntentLaunchManager.restoreOriginalConfiguration(context, appId)
                    IntentLaunchManager.clearTemporaryOverride(appId)
                    Timber.i("[PluviaMain]: Discarded temporary config and restored original for app $appId")
                }
                pendingSaveAppId = null
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                // Treat closing dialog as discard
                pendingSaveAppId?.let { appId ->
                    IntentLaunchManager.restoreOriginalConfiguration(context, appId)
                    IntentLaunchManager.clearTemporaryOverride(appId)
                }
                pendingSaveAppId = null
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.APP_UPDATE -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                val updateInfo = viewModel.updateInfo.value
                if (updateInfo != null) {
                    scope.launch {
                        viewModel.setLoadingDialogVisible(true)
                        viewModel.setLoadingDialogMessage("Downloading update...")
                        viewModel.setLoadingDialogProgress(0f)

                        val success = UpdateInstaller.downloadAndInstall(
                            context = context,
                            downloadUrl = updateInfo.downloadUrl,
                            versionName = updateInfo.versionName,
                            onProgress = { progress ->
                                viewModel.setLoadingDialogProgress(progress)
                            },
                        )

                        viewModel.setLoadingDialogVisible(false)
                        if (!success) {
                            msgDialogState = MessageDialogState(
                                visible = true,
                                type = DialogType.SYNC_FAIL,
                                title = context.getString(R.string.main_update_failed_title),
                                message = context.getString(R.string.main_update_failed_message),
                                dismissBtnText = context.getString(R.string.ok),
                            )
                        }
                    }
                }
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
            }
        }

        DialogType.AI_DEBUG_OFFER -> {
            onConfirmClick = {
                setMessageDialogState(MessageDialogState(false))
                if (aiDebugOfferAppId.isNotEmpty()) {
                    trackAiDebugOffer("ai_debug_offer_accepted", aiDebugOfferAppId, aiDebugOfferTrigger)
                    SupportSession.clearRun(aiDebugOfferAppId)
                    debugPreRunAppId = aiDebugOfferAppId
                    debugPreRunOffline = viewModel.isOffline.value
                    debugPreRunVisible = true
                }
            }
            onDismissClick = {
                setMessageDialogState(MessageDialogState(false))
                if (aiDebugOfferAppId.isNotEmpty()) {
                    trackAiDebugOffer("ai_debug_offer_dismissed", aiDebugOfferAppId, aiDebugOfferTrigger)
                }
            }
            onDismissRequest = {
                setMessageDialogState(MessageDialogState(false))
                if (aiDebugOfferAppId.isNotEmpty()) {
                    trackAiDebugOffer("ai_debug_offer_dismissed", aiDebugOfferAppId, aiDebugOfferTrigger)
                }
            }
        }

        DialogType.WORKSHOP_UPDATE_PROMPT -> {
            onConfirmClick = {
                workshopUpdateDeferred?.complete(true)
            }
            onDismissClick = {
                workshopUpdateDeferred?.complete(false)
            }
            onDismissRequest = {
                workshopUpdateDeferred?.complete(false)
            }
        }

        DialogType.STEAM_UPDATE_PROMPT -> {
            onConfirmClick = {
                steamUpdateDeferred?.complete(true)
            }
            onDismissClick = {
                steamUpdateDeferred?.complete(false)
            }
            onDismissRequest = {
                steamUpdateDeferred?.complete(false)
            }
        }

        DialogType.NONE -> {
            onConfirmClick = null
            onDismissClick = { setMessageDialogState(MessageDialogState(false)) }
            onDismissRequest = { setMessageDialogState(MessageDialogState(false)) }
        }

        else -> {
            onDismissRequest = null
            onDismissClick = null
            onConfirmClick = null
        }
    }

    val snackbarController = LocalSnackbarHostController.current
    var exitSnackbarVisible by remember { mutableStateOf(false) }

    LaunchedEffect(snackbarController) {
        SnackbarManager.messages.collect { message ->
            if (
                withTimeoutOrNull(SNACKBAR_SHOW_TIMEOUT_MS) {
                    snackbarController.hostState.showSnackbar(message)
                } == null
            ) {
                Timber.w("[Snackbar]: Display timed out before dismissal")
            }
            // snackbar dismissed (timeout or new message) — reset exit flag
            exitSnackbarVisible = false
        }
    }

    UiSoundLifecycle(gameRunning = state.currentScreen == PluviaScreen.XServer)
    LaunchedEffect(state.currentScreen == PluviaScreen.XServer) {
        ThemeManager.setGameRunning(state.currentScreen == PluviaScreen.XServer)
    }
    SupportReplyEffects(
        gameRunning = state.currentScreen == PluviaScreen.XServer,
        canOpenSupport = state.currentScreen == PluviaScreen.Home ||
            state.currentScreen == PluviaScreen.Settings ||
            state.currentScreen == PluviaScreen.Chat,
        hostState = snackbarController.hostState,
        onOpenConversation = { conversationId ->
            SupportSession.pendingConversationId.value = conversationId
            navController.navigate(PluviaScreen.Support.route) { launchSingleTop = true }
        },
    )

    BackHandler(enabled = state.loadingDialogVisible && !SteamService.keepAlive) {
        // TODO: Make prelaunch/loading operations cancellable so Back can exit safely.
    }

    PluviaTheme(
        isDark = when (state.appTheme) {
            AppTheme.AUTO -> isSystemInDarkTheme()
            AppTheme.DAY -> false
            AppTheme.NIGHT -> true
            AppTheme.AMOLED -> true
        },
        isAmoled = (state.appTheme == AppTheme.AMOLED),
        style = state.paletteStyle,
        spec = ThemeManager.activeSpec.collectAsStateWithLifecycle().value,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            LoadingDialog(
                visible = state.loadingDialogVisible,
                progress = state.loadingDialogProgress,
                message = state.loadingDialogMessage,
                onSkip = LaunchSkip.action.collectAsStateWithLifecycle().value,
            )

            MessageDialog(
                visible = msgDialogState.visible,
                onDismissRequest = {
                    val dismissedType = msgDialogState.type
                    onDismissRequest?.invoke()
                    if (launchPreparationInProgress && dismissedType !in setOf(
                            DialogType.WORKSHOP_UPDATE_PROMPT,
                            DialogType.STEAM_UPDATE_PROMPT,
                        )
                    ) {
                        launchPreparationInProgress = false
                    }
                },
                onConfirmClick = onConfirmClick,
                confirmBtnText = msgDialogState.confirmBtnText,
                onDismissClick = {
                    val dismissedType = msgDialogState.type
                    onDismissClick?.invoke()
                    if (launchPreparationInProgress && dismissedType !in setOf(
                            DialogType.WORKSHOP_UPDATE_PROMPT,
                            DialogType.STEAM_UPDATE_PROMPT,
                            DialogType.SYNC_CONFLICT,
                            DialogType.EA_SYNC_CONFLICT,
                            DialogType.ROCKSTAR_SYNC_CONFLICT,
                            DialogType.UBISOFT_SYNC_CONFLICT,
                        )
                    ) {
                        launchPreparationInProgress = false
                    }
                },
                dismissBtnText = msgDialogState.dismissBtnText,
                onActionClick = {
                    val actionType = msgDialogState.type
                    onActionClick?.invoke()
                    if (launchPreparationInProgress && actionType == DialogType.EXECUTABLE_NOT_FOUND) {
                        finishLaunchPreparation()
                    }
                },
                actionBtnText = msgDialogState.actionBtnText,
                icon = msgDialogState.type.icon,
                title = msgDialogState.title,
                message = msgDialogState.message,
                defaultFocus = msgDialogState.type.defaultFocus,
            )

            SteamAgreementGate.Prompt()
            BaseGameGate.Prompt()
            AnticheatGate.Prompt()

            val scope = rememberCoroutineScope()
            var containerConfigForDialog by remember(openContainerConfigForAppId) { mutableStateOf<ContainerData?>(null) }
            LaunchedEffect(openContainerConfigForAppId) {
                val appId = openContainerConfigForAppId
                if (appId == null) {
                    containerConfigForDialog = null
                    return@LaunchedEffect
                }
                containerConfigForDialog = withContext(Dispatchers.IO) {
                    val container = ContainerUtils.getOrCreateContainer(context, appId)
                    GameFileDetection.ensure(context, container)
                    NeuralScalePayload.ensureForContainer(context, container)
                    ContainerUtils.toContainerData(container)
                }
            }
            openContainerConfigForAppId?.let { appId ->
                containerConfigForDialog?.let { config ->
                    ContainerConfigDialog(
                        visible = true,
                        title = context.getString(R.string.container_config_title),
                        initialConfig = config,
                        onDismissRequest = { openContainerConfigForAppId = null },
                        onSave = { newConfig ->
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    ContainerUtils.applyToContainer(context, appId, newConfig)
                                }
                                openContainerConfigForAppId = null
                            }
                        },
                        // not probed here: the html5 entry shows only for a container that is already html5.
                        html5 = app.gamenative.ui.component.dialog.Html5DialogOptions(
                            appId = appId,
                            available = false,
                            onSave = { newConfig, onComplete ->
                                // the helper shows the rejection snackbar; the caller only decides dialog fate.
                                scope.launch {
                                    try {
                                        if (ContainerUtils.applyToContainerGated(context, appId, newConfig)) {
                                            openContainerConfigForAppId = null
                                        }
                                    } finally {
                                        onComplete()
                                    }
                                }
                            },
                        ),
                    )
                }
            }

            GameFeedbackDialog(
                state = gameFeedbackState,
                onStateChange = { gameFeedbackState = it },
                onSubmit = { feedbackState ->
                    Timber.d(
                        "GameFeedback: onSubmit called with rating=${feedbackState.rating}, tags=${feedbackState.selectedTags}, text=${
                            feedbackState.feedbackText.take(
                                20,
                            )
                        }",
                    )
                    try {
                        // Get the container for the app
                        val appId = feedbackState.appId
                        Timber.d("GameFeedback: Got appId=$appId")

                        // Submit feedback via worker API
                        Timber.d("GameFeedback: Starting coroutine for submission")
                        viewModel.viewModelScope.launch {
                            Timber.d("GameFeedback: Inside coroutine scope")
                            try {
                                Timber.d("GameFeedback: Calling submitGameFeedback with rating=${feedbackState.rating}")
                                val result = GameFeedbackUtils.submitGameFeedback(
                                    context = context,
                                    appId = appId,
                                    rating = feedbackState.rating,
                                    tags = feedbackState.selectedTags.toList(),
                                    notes = feedbackState.feedbackText.takeIf { it.isNotBlank() },
                                )

                                Timber.d("GameFeedback: Submission returned $result")
                                if (result) {
                                    Timber.d("GameFeedback: Showing success snackbar")
                                    SnackbarManager.show("Thank you for your feedback!")
                                } else {
                                    Timber.d("GameFeedback: Showing failure snackbar")
                                    SnackbarManager.show("Failed to submit feedback")
                                }
                            } catch (e: Exception) {
                                Timber.e(e, "GameFeedback: Error submitting game feedback")
                                SnackbarManager.show("Error submitting feedback")
                            }
                        }
                    } catch (e: Exception) {
                        Timber.e(e, "GameFeedback: Error preparing game feedback")
                        SnackbarManager.show("Failed to submit feedback")
                    } finally {
                        // Close the dialog regardless of success
                        Timber.d("GameFeedback: Closing dialog")
                        gameFeedbackState = GameFeedbackDialogState(visible = false)
                        viewModel.onGameFeedbackResolved(context, feedbackState.rating, feedbackState.selectedTags)
                    }
                },
                onDismiss = {
                    gameFeedbackState = GameFeedbackDialogState(visible = false)
                    viewModel.onGameFeedbackResolved(context, null)
                },
                onDiscordSupport = {
                    uriHandler.openUri("https://discord.gg/2hKv4VfZfE")
                },
            )

            val openDiscordConnect: () -> Unit = {
                val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
                    .joinToString("") { "%02x".format(it) }
                PrefManager.discordOauthNonce = nonce
                trackAiDebug(
                    "ai_debug_discord_connect_clicked",
                    mapOf("surface" to if (debugPaywallReason != null) "paywall" else "report"),
                )
                CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build()
                    .launchUrl(context, Uri.parse("${DebugReportApi.OAUTH_START_URL}?app_state=$nonce"))
            }

            val shareDebugLog: () -> Unit = {
                val reportDir = File(debugReportState.reportDir)
                val files = listOf(
                    DebugReportUtils.logFile(reportDir),
                    DebugReportUtils.perfFile(reportDir),
                    DebugReportUtils.logcatFile(reportDir),
                    DebugReportUtils.cpuProfileFile(reportDir),
                    DebugReportUtils.exitTraceFile(reportDir),
                )
                    .filter { it.exists() }
                if (files.isNotEmpty()) {
                    val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
                    val intent = if (uris.size == 1) {
                        Intent(Intent.ACTION_SEND).apply {
                            type = if (files.single().name.endsWith(".gz")) "application/gzip" else "application/json"
                            putExtra(Intent.EXTRA_STREAM, uris.single())
                        }
                    } else {
                        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                            type = "*/*"
                            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                        }
                    }
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(
                        Intent.createChooser(intent, context.getString(R.string.debug_report_share_log_title)),
                    )
                }
            }

            val submitViaDiscord: () -> Unit = submit@{
                val current = debugReportState
                if (current.reportDir.isEmpty()) return@submit
                debugReportState = current.copy(visible = true, phase = DebugReportDialogState.PHASE_SENDING)
                scope.launch {
                    val dir = File(current.reportDir)
                    val header = withContext(Dispatchers.IO) {
                        if (DebugReportUtils.writeIssueText(dir, current.issueText)) {
                            DebugReportUtils.readHeader(dir)
                        } else {
                            null
                        }
                    }
                    val logFile = DebugReportUtils.logFile(dir)
                    if (header == null || !logFile.exists()) {
                        debugReportState = debugReportState.copy(phase = DebugReportDialogState.PHASE_ERROR)
                        return@launch
                    }
                    val perfFile = DebugReportUtils.perfFile(dir)
                    val logcatFile = DebugReportUtils.logcatFile(dir)
                    when (val result = DebugReportApi.submit(header, logFile, PrefManager.discordRelayToken, perfFile, logcatFile)) {
                        is DebugReportApi.SubmitResult.Success -> {
                            trackAiDebug("ai_debug_report_result", mapOf("result" to "success", "path" to "discord"))
                            withContext(Dispatchers.IO) {
                                DebugReportUtils.deleteReport(dir)
                                SupportAppliedRun.recordReportedRun(context, current.appId, header)
                            }
                            debugReportState = debugReportState.copy(
                                phase = DebugReportDialogState.PHASE_SUCCESS,
                                threadUrl = result.threadUrl,
                            )
                        }

                        is DebugReportApi.SubmitResult.Forbidden -> {
                            debugReportState = debugReportState.copy(visible = false)
                            val reason = result.reason.ifEmpty { "no_subscription" }
                            trackAiDebug(
                                "ai_debug_report_result",
                                mapOf("result" to "forbidden", "reason" to reason, "path" to "discord"),
                            )
                            if (reason == "not_linked" && !PrefManager.discordRelayTokenPresent.value) {
                                debugPaywallReason = reason
                            } else {
                                membershipPlansVisible = true
                            }
                        }

                        is DebugReportApi.SubmitResult.Failure -> {
                            trackAiDebug(
                                "ai_debug_report_result",
                                mapOf("result" to "failure", "reason" to result.message, "path" to "discord"),
                            )
                            debugReportState = debugReportState.copy(phase = DebugReportDialogState.PHASE_ERROR)
                        }
                    }
                }
            }

            val submitDebugReport: () -> Unit = submit@{
                val current = debugReportState
                if (current.reportDir.isEmpty()) return@submit
                if (SupportApi.available.value == false) {
                    submitViaDiscord()
                    return@submit
                }
                if (!PrefManager.gameNativeSignedIn.value) {
                    debugAccountPrompt = SUPPORT_PROMPT_SIGN_IN
                    return@submit
                }
                debugReportState = current.copy(visible = true, phase = DebugReportDialogState.PHASE_SENDING)
                scope.launch {
                    val outcome = SupportReportSubmitter.submit(context, current)
                    val composeAgain = { debugReportState = debugReportState.copy(visible = true, phase = DebugReportDialogState.PHASE_COMPOSE) }
                    when (outcome) {
                        is SupportReportSubmitter.Outcome.Sent -> {
                            trackAiDebug("ai_debug_report_result", mapOf("result" to "success", "path" to "app"))
                            withContext(Dispatchers.IO) {
                                val dir = File(current.reportDir)
                                val header = DebugReportUtils.readHeader(dir)
                                DebugReportUtils.deleteReport(dir)
                                SupportAppliedRun.recordReportedRun(context, current.appId, header)
                            }
                            debugReportState = debugReportState.copy(visible = false)
                            SteamService.keepAlive = false
                            SupportSession.pendingConversationId.value = outcome.conversationId
                            navController.navigate(PluviaScreen.Support.route) { launchSingleTop = true }
                        }
                        SupportReportSubmitter.Outcome.Unavailable -> {
                            if (PrefManager.discordRelayTokenPresent.value) submitViaDiscord() else composeAgain()
                        }
                        SupportReportSubmitter.Outcome.SignedOut -> {
                            composeAgain()
                            debugAccountPrompt = SUPPORT_PROMPT_SIGN_IN
                        }
                        is SupportReportSubmitter.Outcome.Forbidden -> {
                            trackAiDebug(
                                "ai_debug_report_result",
                                mapOf("result" to "forbidden", "reason" to outcome.reason, "path" to "app"),
                            )
                            composeAgain()
                            debugAccountPrompt = outcome.reason
                        }
                        SupportReportSubmitter.Outcome.PlanPending -> {
                            composeAgain()
                            SnackbarManager.show(context.getString(R.string.support_plan_pending))
                        }
                        SupportReportSubmitter.Outcome.LimitReached -> {
                            trackAiDebug(
                                "ai_debug_report_result",
                                mapOf("result" to "failure", "reason" to SupportApi.REASON_FAIR_USE, "path" to "app"),
                            )
                            composeAgain()
                            SnackbarManager.show(SupportReportSubmitter.limitReachedText(context))
                        }
                        SupportReportSubmitter.Outcome.RateLimited -> {
                            trackAiDebug(
                                "ai_debug_report_result",
                                mapOf("result" to "failure", "reason" to SupportApi.REASON_RATE_LIMITED, "path" to "app"),
                            )
                            debugReportState = debugReportState.copy(phase = DebugReportDialogState.PHASE_ERROR)
                            SnackbarManager.show(context.getString(R.string.support_problem_rate_limited))
                        }
                        is SupportReportSubmitter.Outcome.Failed -> {
                            trackAiDebug(
                                "ai_debug_report_result",
                                mapOf("result" to "failure", "reason" to outcome.reason, "path" to "app"),
                            )
                            debugReportState = debugReportState.copy(phase = DebugReportDialogState.PHASE_ERROR)
                        }
                    }
                }
            }

            LaunchedEffect(debugPreRunVisible) {
                if (!debugPreRunVisible) return@LaunchedEffect
                if (AccountApi.loadSignedInState() && AccountApi.account.value == null) AccountApi.fetchAccount()
                SupportApi.checkAvailability()
            }

            DebugPreRunDialog(
                visible = debugPreRunVisible,
                runParams = DebugRunParamsHolder.get(debugPreRunAppId),
                onStart = {
                    debugPreRunVisible = false
                    startDebugRun(context, viewModel, debugPreRunAppId, debugPreRunOffline, setMessageDialogState)
                },
                onDismiss = {
                    debugPreRunVisible = false
                    DebugRunParamsHolder.clear(debugPreRunAppId)
                },
            )

            LaunchedEffect(debugReportState.preparing, debugReportState.appId) {
                if (!debugReportState.preparing) return@LaunchedEffect
                val appId = debugReportState.appId
                val pending = viewModel.pendingDebugReport(appId)
                val dir = if (pending != null) {
                    pending.await()
                } else {
                    withContext(Dispatchers.IO) { DebugReportUtils.newestReport(context, appId) }
                }
                val header = dir?.let { withContext(Dispatchers.IO) { DebugReportUtils.readHeader(it) } }
                if (debugReportState.appId != appId) return@LaunchedEffect
                debugReportState = if (dir == null) {
                    debugReportState.copy(preparing = false, phase = DebugReportDialogState.PHASE_NO_LOG)
                } else {
                    debugReportState.copy(
                        preparing = false,
                        reportDir = dir.absolutePath,
                        gameName = header?.optString("gameName").takeUnless { it.isNullOrEmpty() } ?: debugReportState.gameName,
                        deviceName = header?.optString("deviceName").takeUnless { it.isNullOrEmpty() } ?: debugReportState.deviceName,
                    )
                }
            }

            LaunchedEffect(debugReportState.visible) {
                if (debugReportState.visible) debugReportUseDiscord = false
            }

            val debugFlowActive = debugReportState.visible || debugPaywallReason != null
            LaunchedEffect(debugFlowActive) {
                if (debugFlowActive) {
                    SteamService.keepAlive = true
                } else if (PluviaApp.xEnvironment == null && PluviaApp.activeWebView == null) {
                    SteamService.keepAlive = false
                }
            }

            DebugReportDialog(
                state = debugReportState,
                hasDiscordToken = discordTokenPresent,
                appChatEnabled = SupportApi.available.value != false,
                accountSignedIn = PrefManager.gameNativeSignedIn.value,
                useDiscord = debugReportUseDiscord,
                sendProgress = SupportReportSubmitter.progress.value,
                onStateChange = { debugReportState = it },
                onSend = {
                    val usesApp = debugReportUsesApp(
                        appChatEnabled = SupportApi.available.value != false,
                        accountSignedIn = PrefManager.gameNativeSignedIn.value,
                        hasDiscordToken = discordTokenPresent,
                        useDiscord = debugReportUseDiscord,
                    )
                    if (usesApp) submitDebugReport() else submitViaDiscord()
                },
                onShare = shareDebugLog,
                onConnectDiscord = openDiscordConnect,
                onSignInForApp = {
                    debugReportUseDiscord = false
                    submitDebugReport()
                },
                onUseDiscordChange = { debugReportUseDiscord = it },
                onOpenThread = {
                    if (debugReportState.threadUrl.isNotEmpty()) {
                        uriHandler.openUri(debugReportState.threadUrl)
                    }
                },
                onDismiss = {
                    debugReportState = debugReportState.copy(visible = false)
                    scope.markAppliedReported(context, debugReportState)
                    if (debugPaywallReason == null) {
                        SteamService.keepAlive = false
                    }
                },
            )

            AccountSignInDialog(
                visible = debugAccountPrompt == SUPPORT_PROMPT_SIGN_IN,
                hero = { DebugReportSignInHero() },
                benefits = { DebugReportSignInBenefits() },
                onSignedIn = {
                    debugAccountPrompt = null
                    submitDebugReport()
                },
                onDismiss = { debugAccountPrompt = null },
            )

            SupportUpgradeDialog(
                visible = debugAccountPrompt != null && debugAccountPrompt != SUPPORT_PROMPT_SIGN_IN,
                reason = debugAccountPrompt,
                onPlanChanged = {
                    debugAccountPrompt = null
                    submitDebugReport()
                },
                onDismiss = { debugAccountPrompt = null },
                onConnectDiscord = openDiscordConnect,
            )

            // Discord linked while the plan picker is up: resend the report at once. The create
            // call carries the relay token, so the server merges the Discord plan into the
            // account and judges it in the same request; a 403 simply reopens the picker.
            LaunchedEffect(discordTokenPresent) {
                val prompt = debugAccountPrompt
                if (!discordTokenPresent || prompt == null || prompt == SUPPORT_PROMPT_SIGN_IN) return@LaunchedEffect
                if (!withContext(Dispatchers.IO) { PrefManager.discordMergePending }) return@LaunchedEffect
                Timber.i("[AiSupport] Discord linked with the plan picker open (reason=%s); resending the report", prompt)
                debugAccountPrompt = null
                submitDebugReport()
            }

            SupportUpgradeDialog(
                visible = membershipPlansVisible,
                reason = SupportApi.REASON_MEMBERSHIP,
                onPlanChanged = { membershipPlansVisible = false },
                onDismiss = { membershipPlansVisible = false },
                onSignIn = {
                    membershipPlansVisible = false
                    membershipSignInVisible = true
                },
                onConnectDiscord = openDiscordConnect,
            )

            AccountSignInDialog(
                visible = membershipSignInVisible,
                onSignedIn = {
                    membershipSignInVisible = false
                    if (!Membership.isMember()) membershipPlansVisible = true
                },
                onDismiss = {
                    membershipSignInVisible = false
                    if (!Membership.isMember()) membershipPlansVisible = true
                },
            )

            OptimizeCardHost(
                gameRunning = state.currentScreen == PluviaScreen.XServer,
                blocked = msgDialogState.visible || gameFeedbackState.visible || debugReportState.visible ||
                    membershipPlansVisible || membershipSignInVisible || debugAccountPrompt != null,
            )

            debugPaywallReason?.let { reason ->
                Box(modifier = Modifier.zIndex(5f)) {
                    DebugPaywallScreen(
                        gameName = debugReportState.gameName,
                        deviceName = debugReportState.deviceName,
                        reason = reason,
                        hasDiscordToken = discordTokenPresent,
                        onSubscribe = {
                            trackAiDebug("ai_debug_paywall_subscribe_clicked", mapOf("store" to "plans", "reason" to reason))
                            debugPaywallReason = null
                            membershipPlansVisible = true
                        },
                        onConnectDiscord = openDiscordConnect,
                        onRetry = {
                            debugPaywallReason = null
                            submitViaDiscord()
                        },
                        onDismiss = {
                            debugPaywallReason = null
                            debugReportState = debugReportState.copy(
                                visible = true,
                                phase = DebugReportDialogState.PHASE_COMPOSE,
                            )
                        },
                    )
                }
            }

            Box(modifier = Modifier.zIndex(10f)) {
                BootingSplash(
                    visible = state.showBootingSplash,
                    text = state.bootingSplashText,
                    progress = state.bootingSplashProgress,
                    heroImageUrl = state.bootingSplashHeroImageUrl,
                    bootAd = state.bootAd,
                    onAbort = { viewModel.abortBoot() },
                    onDismissAd = { optOut -> viewModel.dismissBootAd(optOut) },
                )
            }

            // Connection status banner (overlay) - dismissible so users can access navigation
            if (state.currentScreen != PluviaScreen.LoginUser && !connectionBannerDismissed && initialConnectDone && !state.isSteamConnected &&
                SteamUtils.hasStoredCredentials() && PrefManager.enable_network_launcher_connectivity_notification) {
                Box(modifier = Modifier.zIndex(5f)) {
                    ConnectionStatusBanner(
                        connectionState = state.connectionState,
                        connectionMessage = state.connectionMessage,
                        timeoutSeconds = state.connectionTimeoutSeconds,
                        onContinueOffline = {
                            viewModel.continueOffline()
                        },
                        onRetry = {
                            viewModel.retryConnection()
                            context.startForegroundService(Intent(context, SteamService::class.java))
                        },
                        onDismiss = {
                            connectionBannerDismissed = true
                        },
                    )
                }
            }

            val startDestination = rememberSaveable {
                when {
                    SteamService.isLoggedIn -> PluviaScreen.Home.route + "?offline=false"
                    // skip login screen if any service has stored credentials
                    SteamUtils.hasStoredCredentials() ||
                        GOGService.hasStoredCredentials(context) ||
                        EpicService.hasStoredCredentials(context) ||
                        AmazonService.hasStoredCredentials(context) ||
                        StoreGames.anySignedIn(context) ->
                        PluviaScreen.Home.route + "?offline=true"
                    else -> PluviaScreen.LoginUser.route
                }
            }

            NavHost(
                navController = navController,
                startDestination = startDestination,
            ) {
                /** Login **/
                composable(route = PluviaScreen.LoginUser.route) {
                    UserLoginScreen(
                        connectionState = state.connectionState,
                        onRetryConnection = viewModel::retryConnection,
                        onContinueOffline = {
                            navController.navigate(PluviaScreen.Home.route + "?offline=true")
                        },
                        onPlatformSignedIn = {
                            navController.navigate(PluviaScreen.Home.route + "?offline=true") {
                                popUpTo(PluviaScreen.LoginUser.route) { inclusive = true }
                            }
                        },
                    )
                }
                /** Library, Downloads **/
                composable(
                    route = PluviaScreen.Home.route + "?offline={offline}",
                    deepLinks = listOf(navDeepLink { uriPattern = "pluvia://home" }),
                    arguments = listOf(
                        navArgument("offline") {
                            type = NavType.BoolType
                            defaultValue = false // default when the query param isn’t present
                        },
                    ),
                ) { backStackEntry ->
                    val offlineArg = backStackEntry.arguments?.getBoolean("offline") ?: false
                    // Steam signing in flips this in place (see OnLogonEnded), so the library
                    // keeps its view model, list, scroll and focus instead of being rebuilt.
                    val isOffline by backStackEntry.savedStateHandle
                        .getStateFlow(HOME_OFFLINE_STATE_KEY, offlineArg)
                        .collectAsStateWithLifecycle()

                    // Show update/crash/support dialogs when Home is first displayed
                    // Skip when offline with Steam credentials (avoid flash when Steam reconnects)
                    LaunchedEffect(isOffline) {
                        val shouldShowDialogs = !isOffline || !SteamUtils.hasStoredCredentials()

                        if (shouldShowDialogs && !state.annoyingDialogShown && PluviaApp.xEnvironment == null && !SteamService.keepAlive && !MainActivity.wasLaunchedViaExternalIntent) {
                            val currentUpdateInfo = updateInfo
                            if (currentUpdateInfo != null) {
                                viewModel.setAnnoyingDialogShown(true)
                                msgDialogState = MessageDialogState(
                                    visible = true,
                                    type = DialogType.APP_UPDATE,
                                    title = context.getString(R.string.main_update_available_title),
                                    message = context.getString(
                                        R.string.main_update_available_message,
                                        currentUpdateInfo.versionName,
                                        currentUpdateInfo.releaseNotes?.let { "\n\n$it" } ?: "",
                                    ),
                                    confirmBtnText = context.getString(R.string.main_update_button),
                                    dismissBtnText = context.getString(R.string.main_later_button),
                                )
                            } else if (state.hasCrashedLastStart) {
                                viewModel.setAnnoyingDialogShown(true)
                                msgDialogState = MessageDialogState(
                                    visible = true,
                                    type = DialogType.CRASH,
                                    title = context.getString(R.string.main_recent_crash_title),
                                    message = context.getString(R.string.main_recent_crash_message),
                                    confirmBtnText = context.getString(R.string.ok),
                                )
                            } else if (Membership.canPitch() &&
                                PrefManager.hasAttemptedGameLaunch &&
                                !MainViewModel.gamePlayedThisSession &&
                                System.currentTimeMillis() - PrefManager.lastLaunchPitchTime >= LAUNCH_PITCH_COOLDOWN_MS
                            ) {
                                viewModel.setAnnoyingDialogShown(true)
                                PrefManager.lastLaunchPitchTime = System.currentTimeMillis()
                                membershipPitchTrigger = "launch"
                                trackMembershipPrompt("membership_prompt_shown", "launch")
                                msgDialogState = MessageDialogState(
                                    visible = true,
                                    type = DialogType.SUPPORT,
                                    title = context.getString(R.string.main_thank_you_title),
                                    message = Membership.pitchMessage(context),
                                    confirmBtnText = context.getString(R.string.main_join_kofi),
                                    dismissBtnText = context.getString(R.string.close),
                                )
                            }
                        }
                    }

                    HomeScreen(
                        onClickPlay = { appId, asContainer ->
                            trackGameLaunched(context, appId)
                            viewModel.setLaunchedAppId(appId)
                            viewModel.setBootToContainer(asContainer)
                            viewModel.setTestGraphics(false)
                            viewModel.setDiagnostics(false)
                            viewModel.setDebugRun(false)
                            val offline = isLaunchOffline(isOffline)
                            viewModel.setOffline(offline)
                            preLaunchApp(
                                context = context,
                                appId = appId,
                                setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                                setLoadingProgress = viewModel::setLoadingDialogProgress,
                                setLoadingMessage = viewModel::setLoadingDialogMessage,
                                setMessageDialogState = { msgDialogState = it },
                                onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                                isOffline = offline,
                                bootToContainer = asContainer,
                                launchInstanceId = viewModel.currentLaunchInstanceId(),
                            )
                        },
                        onTestGraphics = { appId ->
                            viewModel.setLaunchedAppId(appId)
                            viewModel.setBootToContainer(true)
                            viewModel.setTestGraphics(true)
                            viewModel.setDiagnostics(false)
                            viewModel.setDebugRun(false)
                            val offline = isLaunchOffline(isOffline)
                            viewModel.setOffline(offline)
                            preLaunchApp(
                                context = context,
                                appId = appId,
                                setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                                setLoadingProgress = viewModel::setLoadingDialogProgress,
                                setLoadingMessage = viewModel::setLoadingDialogMessage,
                                setMessageDialogState = { msgDialogState = it },
                                onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                                isOffline = offline,
                                bootToContainer = true,
                                launchInstanceId = viewModel.currentLaunchInstanceId(),
                            )
                        },
                        onPlayWithDiagnostics = { appId ->
                            trackGameLaunched(context, appId)
                            viewModel.setLaunchedAppId(appId)
                            viewModel.setBootToContainer(false)
                            viewModel.setTestGraphics(false)
                            viewModel.setDiagnostics(true)
                            viewModel.setDebugRun(false)
                            val offline = isLaunchOffline(isOffline)
                            viewModel.setOffline(offline)
                            preLaunchApp(
                                context = context,
                                appId = appId,
                                setLoadingDialogVisible = viewModel::setLoadingDialogVisible,
                                setLoadingProgress = viewModel::setLoadingDialogProgress,
                                setLoadingMessage = viewModel::setLoadingDialogMessage,
                                setMessageDialogState = { msgDialogState = it },
                                onPreparationFinished = finishLaunchPreparation,
                    onSuccess = viewModel::launchApp,
                                isOffline = offline,
                                bootToContainer = false,
                                launchInstanceId = viewModel.currentLaunchInstanceId(),
                            )
                        },
                        onAiDebugRun = { appId ->
                            SupportSession.clearRun(appId)
                            debugPreRunAppId = appId
                            debugPreRunOffline = isOffline
                            debugPreRunVisible = true
                        },
                        onClickExit = {
                            if (!PrefManager.warnBeforeExit) {
                                PluviaApp.events.emit(AndroidEvent.EndProcess)
                            } else if (exitSnackbarVisible) {
                                PluviaApp.events.emit(AndroidEvent.EndProcess)
                            } else {
                                exitSnackbarVisible = true
                                SnackbarManager.show(context.getString(R.string.back_press_exit_warning))
                            }
                        },
                        onChat = {
                            navController.navigate(PluviaScreen.Chat.route(it))
                        },
                        onNavigateRoute = {
                            navController.navigate(it)
                        },
                        onLogout = {
                            SteamService.logOut()
                        },
                        onGoOnline = {
                            navController.navigate(
                                if (!SteamService.isLoggedIn) PluviaScreen.LoginUser.route
                                else PluviaScreen.Home.route
                            )
                        },
                        isOffline = isOffline,
                        isSteamConnected = state.isSteamConnected,
                    )
                }

                /** Full Screen Chat **/
                // Chat feature temporarily disabled - screen component removed
                /* composable(
                    route = "chat/{id}",
                    arguments = listOf(
                        navArgument(PluviaScreen.Chat.ARG_ID) {
                            type = NavType.LongType
                        },
                    ),
                ) {
                    val id = it.arguments?.getLong(PluviaScreen.Chat.ARG_ID) ?: throw RuntimeException("Unable to get ID to chat")
                    ChatScreen(
                        friendId = id,
                        onBack = {
                            CoroutineScope(Dispatchers.Main).launch {
                                navController.popBackStack()
                            }
                        },
                    )
                } */

                /** Game Screen **/
                composable(route = PluviaScreen.XServer.route) {
                    val xServerIsOffline by viewModel.isOffline.collectAsStateWithLifecycle()
                    val exitLaunchIdentity = remember(state.launchedAppId, state.launchInstanceId) {
                        LaunchIdentity(state.launchedAppId, state.launchInstanceId)
                    }
                    val launchedAppId = exitLaunchIdentity.appId
                    val hasContainer = remember(launchedAppId) {
                        launchedAppId.isNotEmpty() && ContainerUtils.hasContainer(context, launchedAppId)
                    }
                    if (!hasContainer) {
                        LaunchedEffect(launchedAppId) {
                            Timber.w("XServer route entered without a container for '$launchedAppId', returning home")
                            if (!navController.popBackStack()) {
                                navController.navigate(PluviaScreen.Home.route + "?offline=$xServerIsOffline") {
                                    popUpTo(PluviaScreen.XServer.route) { inclusive = true }
                                }
                            }
                        }
                        return@composable
                    }
                    XServerScreen(
                        appId = launchedAppId,
                        execArgs = state.execArgs,
                        bootToContainer = state.bootToContainer,
                        testGraphics = state.testGraphics,
                        diagnostics = state.diagnostics,
                        debugRun = state.debugRun,
                        isOffline = xServerIsOffline,
                        registerBackAction = { cb ->
                            Timber.d("registerBackAction called: $cb")
                            gameBackAction = cb
                        },
                        navigateBack = {
                            CoroutineScope(Dispatchers.Main).launch {
                                val currentRoute = navController.currentBackStackEntry
                                    ?.destination
                                    ?.route

                                if (currentRoute == PluviaScreen.XServer.route) {
                                    if (MainActivity.wasLaunchedViaExternalIntent) {
                                        Timber.d("[IntentLaunch]: Finishing activity to return to external launcher")
                                        MainActivity.wasLaunchedViaExternalIntent = false
                                        (context as? android.app.Activity)?.finish()
                                    } else {
                                        navController.popBackStack()
                                    }
                                }
                            }
                        },
                        onWindowMapped = { context, window ->
                            viewModel.onWindowMapped(context, window, launchedAppId)
                        },
                        onExit = { onComplete ->
                            viewModel.exitSteamApp(
                                context = context,
                                appId = exitLaunchIdentity.appId,
                                launchInstanceId = exitLaunchIdentity.instanceId,
                                onComplete = onComplete,
                            )
                        },
                        onGameLaunchError = { error ->
                            viewModel.onGameLaunchError(error)
                        },
                    )
                }

                /** HTML5 Game Screen  **/
                composable(route = PluviaScreen.WebView.route) {
                    val webViewExitLaunchIdentity = remember(state.launchedAppId, state.launchInstanceId) {
                        LaunchIdentity(state.launchedAppId, state.launchInstanceId)
                    }
                    app.gamenative.html5.host.WebViewScreen(
                        appId = webViewExitLaunchIdentity.appId,
                        debugRun = state.debugRun,
                        onDebugRunAborted = { viewModel.setDebugRun(false) },
                        navigateBack = {
                            CoroutineScope(Dispatchers.Main).launch {
                                app.gamenative.runtime.dispatchNavigateBack(
                                    expectedRoute = PluviaScreen.WebView.route,
                                    currentRoute = navController.currentBackStackEntry?.destination?.route,
                                    wasLaunchedViaExternalIntent = MainActivity.wasLaunchedViaExternalIntent,
                                    finishActivity = { (context as? android.app.Activity)?.finish() },
                                    popBackStack = { navController.popBackStack() },
                                    clearExternalIntentFlag = { MainActivity.wasLaunchedViaExternalIntent = false },
                                )
                            }
                        },
                        exitSession = {
                            CoroutineScope(Dispatchers.Main).launch {
                                app.gamenative.runtime.dispatchWebViewSessionExit(
                                    expectedRoute = PluviaScreen.WebView.route,
                                    currentRoute = navController.currentBackStackEntry?.destination?.route,
                                    popBackStack = { navController.popBackStack() },
                                )
                            }
                        },
                        onExit = { _ ->
                            // no-op for non-Steam app ids, so safe for custom games.
                            viewModel.exitSteamApp(
                                context = context,
                                appId = webViewExitLaunchIdentity.appId,
                                launchInstanceId = webViewExitLaunchIdentity.instanceId,
                                onComplete = app.gamenative.runtime.webViewExitCompletion(
                                    wasLaunchedViaExternalIntent = MainActivity.wasLaunchedViaExternalIntent,
                                    finishActivity = { (context as? android.app.Activity)?.finish() },
                                    clearExternalIntentFlag = { MainActivity.wasLaunchedViaExternalIntent = false },
                                ),
                            )
                        },
                    )
                }

                /** Settings **/
                composable(route = PluviaScreen.Settings.route) {
                    SettingsScreen(
                        appTheme = state.appTheme,
                        paletteStyle = state.paletteStyle,
                        onAppTheme = viewModel::setTheme,
                        onPaletteStyle = viewModel::setPalette,
                        onBack = { navController.navigateUp() },
                    )
                }

                composable(route = PluviaScreen.Support.route) {
                    SupportScreen(
                        onBack = { navController.navigateUp() },
                        onStartDebugRun = { appId ->
                            startDebugRun(context, viewModel, appId, viewModel.isOffline.value, setMessageDialogState)
                        },
                    )
                }
            }

            if (snackbarController.rootOwnsHost) {
                SnackbarHost(
                    hostState = snackbarController.hostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                        .padding(bottom = 16.dp),
                ) { data ->
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shadowElevation = 4.dp,
                        ) {
                            val actionLabel = data.visuals.actionLabel
                            if (actionLabel == null) {
                                Text(
                                    text = data.visuals.message,
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            } else {
                                SnackbarActionContent(
                                    message = data.visuals.message,
                                    actionLabel = actionLabel,
                                    onAction = { data.performAction() },
                                )
                            }
                        }
                    }
                }
            }

            AchievementOverlay()
            GameInviteOverlay()
        }
    }
}

/**
 * The library's offline flag follows the Steam logon at startup only. A launch also counts as
 * offline when the device has no internet now.
 */
fun isLaunchOffline(isOffline: Boolean): Boolean = isOffline || !NetworkMonitor.hasInternet.value

fun preLaunchApp(
    context: Context,
    appId: String,
    ignorePendingOperations: Boolean = false,
    preferredSave: SaveLocation = SaveLocation.None,
    eaPreferredSave: SaveLocation = SaveLocation.None,
    rockstarPreferredSave: SaveLocation = SaveLocation.None,
    ubisoftPreferredSave: SaveLocation = SaveLocation.None,
    useTemporaryOverride: Boolean = false,
    skipCloudSync: Boolean = false,
    setLoadingDialogVisible: (Boolean) -> Unit,
    setLoadingProgress: (Float) -> Unit,
    setLoadingMessage: (String) -> Unit,
    setMessageDialogState: (MessageDialogState) -> Unit,
    onSuccess: (Context, String, String?) -> Unit,
    launchInstanceId: String? = null,
    retryCount: Int = 0,
    isOffline: Boolean = false,
    bootToContainer: Boolean = false,
    onPreparationFinished: () -> Unit = {},
) {
    if (retryCount == 0) UiSoundCues.launch()
    setLoadingDialogVisible(true)
    // TODO: add a way to cancel
    // TODO: add fail conditions

    // html5 skips wine prep but still needs cloud sync, or the pre-launch conflict dialog never surfaces.
    fun preLaunchHtml5() {
        fun launchHtml5() {
            Timber.tag("preLaunchApp").i("html5 app $appId — bypassing wine prep")
            val html5GameId = ContainerUtils.extractGameIdFromContainerId(appId)
            val html5GameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
            val html5LocalSavesOnly = ContainerUtils.isLocalSavesOnly(context, appId)
            val shouldCloudSync = html5GameSource == GameSource.STEAM &&
                !isOffline &&
                !skipCloudSync &&
                !html5LocalSavesOnly &&
                SteamService.userSteamId != null
            val shouldGogSync = html5GameSource == GameSource.GOG && !isOffline && !html5LocalSavesOnly
            val shouldEpicSync = html5GameSource == GameSource.EPIC && !isOffline && !html5LocalSavesOnly
            if (!shouldCloudSync && !shouldGogSync && !shouldEpicSync) {
                // same EULA/SSA gate as the wine path; html5 branches off before it.
                if (html5GameSource == GameSource.STEAM) {
                    CoroutineScope(Dispatchers.IO).launch {
                        val accepted = SteamAgreementGate.confirm(context, html5GameId, isOffline, setLoadingDialogVisible)
                        setLoadingDialogVisible(false)
                        if (accepted) onSuccess(context, appId, launchInstanceId) else onPreparationFinished()
                    }
                    return
                }
                setLoadingDialogVisible(false)
                onSuccess(context, appId, launchInstanceId)
                return
            }
            // store download-sync into the wine prefix, then mirror it into chromium storage. the exit upload
            // lives in ExitCloudSync.run.
            fun runHtml5InboundSync(tag: String, forceInbound: Boolean = false, downloadSync: suspend () -> Boolean) {
                CoroutineScope(Dispatchers.IO).launch {
                    Timber.tag(tag).i("[Cloud Saves] html5 $tag $appId — pre-launch download sync")
                    val synced = runCatching { downloadSync() }
                        .onFailure { Timber.tag(tag).w(it, "[Cloud Saves] download sync failed for $appId") }
                        .getOrDefault(false)
                    if (synced) {
                        runCatching {
                            val svc = EntryPointAccessors
                                .fromApplication(
                                    context.applicationContext,
                                    ContainerUtils.Html5SaveSyncEntryPoint::class.java,
                                )
                                .html5SaveSyncService()
                            Timber.tag(tag).d("[Cloud Saves] html5 syncInbound for $appId")
                            svc.syncInbound(appId, force = forceInbound)
                        }.onFailure { Timber.tag(tag).w(it, "[Cloud Saves] html5 syncInbound failed for $appId — proceeding") }
                    } else {
                        // the wine prefix may hold a partial download; importing it would roll saves back. the sync
                        // timestamp didn't advance, so the exit upload won't overwrite cloud. log only: false also
                        // means "no cloud saves for this game".
                        Timber.tag(tag).w("[Cloud Saves] sync returned false for $appId — skipping html5 syncInbound")
                    }
                    setLoadingDialogVisible(false)
                    onSuccess(context, appId, launchInstanceId)
                }
            }
            if (shouldGogSync) {
                CoroutineScope(Dispatchers.IO).launch {
                    // without the conflict flow syncSaves would merge leveldb files one by one.
                    val gogAction = when (preferredSave) {
                        SaveLocation.Local -> "forceupload"
                        SaveLocation.Remote -> "download"
                        SaveLocation.None -> null
                    }
                    if (gogAction == null) {
                        val conflict = app.gamenative.service.gog.GOGService.detectCloudSaveConflict(
                            context,
                            appId,
                            chromiumProfileSync = true,
                        )
                        if (conflict != null) {
                            setLoadingDialogVisible(false)
                            setMessageDialogState(
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.SYNC_CONFLICT,
                                    title = context.getString(R.string.main_save_conflict_title),
                                    message = context.getString(
                                        R.string.main_save_conflict_message,
                                        Date(conflict.localTimestamp).toString(),
                                        Date(conflict.remoteTimestamp).toString(),
                                    ),
                                    dismissBtnText = context.getString(R.string.main_keep_local),
                                    confirmBtnText = context.getString(R.string.main_keep_remote),
                                ),
                            )
                            return@launch
                        }
                    }
                    // "keep remote" downloads files stamped with cloud mtimes, which can be older than the
                    // inbound marker -- force the import or the WebView silently keeps local saves.
                    runHtml5InboundSync("GOG", forceInbound = gogAction == "download") {
                        app.gamenative.service.gog.GOGService.syncCloudSaves(
                            context = context,
                            appId = appId,
                            preferredAction = gogAction ?: "none",
                            chromiumProfileSync = true,
                        )
                    }
                }
                return
            }
            if (shouldEpicSync) {
                runHtml5InboundSync("Epic") {
                    app.gamenative.service.epic.EpicCloudSavesManager.syncCloudSaves(
                        context = context,
                        appId = html5GameId,
                        preferredAction = "auto",
                        chromiumProfileSync = true,
                    )
                }
                return
            }
            CoroutineScope(Dispatchers.IO).launch {
                if (!SteamAgreementGate.confirm(context, html5GameId, isOffline, setLoadingDialogVisible)) {
                    setLoadingDialogVisible(false)
                    onPreparationFinished()
                    return@launch
                }
                // activate BEFORE cloud sync so the global `xuser` symlink points at THIS container; otherwise
                // SteamAutoCloud walks the last-launched game's prefix and every download fails.
                val html5ContainerManager = ContainerManager(context)
                val html5Container = ContainerUtils.getOrCreateContainer(context, appId)
                html5ContainerManager.activateContainer(html5Container)
                val html5PrefixToPath: (String) -> String = { prefix ->
                    PathType.from(prefix).toAbsPath(html5Container, html5GameId, SteamService.userSteamId!!.accountID)
                }
                app.gamenative.html5.host.runHtml5SteamCloudSync(
                    context = context,
                    appId = appId,
                    gameId = html5GameId,
                    prefixToPath = html5PrefixToPath,
                    preferredSave = preferredSave,
                    eaPreferredSave = eaPreferredSave,
                    rockstarPreferredSave = rockstarPreferredSave,
                    ignorePendingOperations = ignorePendingOperations,
                    isOffline = isOffline,
                    parentScope = this,
                    setLoadingDialogVisible = setLoadingDialogVisible,
                    setLoadingProgress = setLoadingProgress,
                    setLoadingMessage = setLoadingMessage,
                    setMessageDialogState = setMessageDialogState,
                    onSuccess = onSuccess,
                    onPreparationFinished = onPreparationFinished,
                    useTemporaryOverride = useTemporaryOverride,
                    launchInstanceId = launchInstanceId,
                    retryCount = retryCount,
                    bootToContainer = bootToContainer,
                )
            }
        }
        // html5 process setup runs here, on first use, never at app start; it shows its own failure snackbar.
        CoroutineScope(Dispatchers.IO).launch {
            if (app.gamenative.html5.host.Html5Runtime.ensureInitialized(context)) {
                launchHtml5()
            } else {
                setLoadingDialogVisible(false)
                onPreparationFinished()
            }
        }
    }

    val gameId = ContainerUtils.extractGameIdFromContainerId(appId)

    CoroutineScope(Dispatchers.IO).launch {
        // Open Container forces wine prep so the user can browse the wine save dirs.
        if (!bootToContainer && app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId)) {
            preLaunchHtml5()
            return@launch
        }
        if (LaunchReadiness.pending) {
            setLoadingDialogVisible(false)
            (context as? Activity)?.let { LaunchReadiness.resolve(it) }
            onPreparationFinished()
            return@launch
        }

        if (!bootToContainer && ContainerUtils.extractGameSourceFromContainerId(appId) == GameSource.STEAM &&
            !SteamAgreementGate.confirm(context, gameId, isOffline, setLoadingDialogVisible)
        ) {
            setLoadingDialogVisible(false)
            onPreparationFinished()
            return@launch
        }
        if (!bootToContainer && ContainerUtils.extractGameSourceFromContainerId(appId) == GameSource.STEAM &&
            !BaseGameGate.confirm(context, appId, isOffline, setLoadingDialogVisible)
        ) {
            setLoadingDialogVisible(false)
            onPreparationFinished()
            return@launch
        }
        if (!bootToContainer && ContainerUtils.extractGameSourceFromContainerId(appId) == GameSource.EPIC &&
            !SteamAgreementGate.confirmEpic(context, gameId, isOffline, setLoadingDialogVisible)
        ) {
            setLoadingDialogVisible(false)
            onPreparationFinished()
            return@launch
        }

        // create container if it does not already exist
        // TODO: combine somehow with container creation in HomeLibraryAppScreen
        val containerManager = ContainerManager(context)
        val container = try {
            if (useTemporaryOverride) {
                ContainerUtils.getOrCreateContainerWithOverride(context, appId)
            } else {
                ContainerUtils.getOrCreateContainer(context, appId)
            }
        } catch (e: Exception) {
            // Mostly ENOSPC on small-storage phones: mkdirs() fails and the game has no prefix.
            // Tell the user instead of letting the launch coroutine take the process down.
            Timber.tag("preLaunchApp").e(e, "Could not create the container for $appId")
            if (useTemporaryOverride) {
                IntentLaunchManager.restoreOriginalConfiguration(context, appId)
                IntentLaunchManager.clearTemporaryOverride(appId)
            }
            setLoadingDialogVisible(false)
            setMessageDialogState(
                MessageDialogState(
                    visible = true,
                    type = DialogType.SYNC_FAIL,
                    title = context.getString(R.string.container_create_failed_title),
                    message = context.getString(R.string.container_create_failed_message, e.message ?: e.toString()),
                    dismissBtnText = context.getString(R.string.ok),
                ),
            )
            return@launch
        }
        BaseGameGate.storeAnswer(context, container, useTemporaryOverride)

        // Clear session metadata on every launch to ensure fresh values
        container.clearSessionMetadata()

        // Apply game-specific fixes before anything reads the container config. Some fixes
        // change launch-mode flags (e.g. bionic Steam) that the download/dependency steps
        // below and MainViewModel.launchApp consume, so this must run first.
        try {
            GameFixesRegistry.applyFor(context, appId, container)
        } catch (e: Exception) {
            Timber.tag("GameFixes").w(e, "Game fixes failed in preLaunchApp")
        }

        if (!bootToContainer && !useTemporaryOverride) {
            OptimizeController.beforeLaunch(context, appId, container) { progress, label ->
                setLoadingMessage(context.getString(R.string.main_downloading_entry, label))
                setLoadingProgress(if (progress < 0) -1f else progress)
            }
        } else {
            OptimizeController.resetTelemetry()
        }

        val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
        val isLocalSavesOnly = ContainerUtils.isLocalSavesOnly(context, appId)

        // Migrate legacy on-disk imagefs layout (e.g. legacy Proton → shared paths) before manifest
        // installs or launch deps — resolveMissingManifestInstallRequests can install Proton too.
        val legacyImageFsRoot = File(context.filesDir, "imagefs")
        val migrationOk = ImageFSLegacyMigrator.migrateLegacyDirsIfNeeded(
            context,
            legacyImageFsRoot,
            container.wineVersion,
        )
        if (!migrationOk) {
            Timber.tag("preLaunchApp").e(
                "Legacy ImageFS migration failed: ${legacyImageFsRoot.absolutePath}",
            )
            setLoadingDialogVisible(false)
            setMessageDialogState(
                MessageDialogState(
                    visible = true,
                    type = DialogType.SYNC_FAIL,
                    title = context.getString(R.string.install_failed_title),
                    message = context.getString(R.string.install_failed_message),
                    dismissBtnText = context.getString(R.string.ok),
                ),
            )
            return@launch
        }

        // When "Open container" is used we boot to desktop/file manager only — skip executable check
        if (!bootToContainer) {
            // Verify we have a launch executable for all platforms before proceeding (fail fast, avoid black screen)
            val effectiveExe = when (gameSource) {
                GameSource.STEAM -> SteamService.getLaunchExecutable(appId, container)
                GameSource.GOG -> GOGService.getLaunchExecutable(appId, container)
                GameSource.EPIC -> EpicService.getLaunchExecutable(appId)
                GameSource.CUSTOM_GAME -> CustomGameScanner.getLaunchExecutable(container)
                GameSource.AMAZON -> AmazonService.getLaunchExecutable(appId)
                else -> container.executablePath.ifEmpty { StoreGames.executable(gameId).orEmpty() }
            }
            if (effectiveExe.isBlank()) {
                Timber.tag("preLaunchApp").w("Cannot launch $appId: no executable found (game source: $gameSource)")
                setLoadingDialogVisible(false)
                setMessageDialogState(
                    MessageDialogState(
                        visible = true,
                        type = DialogType.EXECUTABLE_NOT_FOUND,
                        title = context.getString(R.string.game_executable_not_found_title),
                        message = context.getString(R.string.game_executable_not_found),
                        dismissBtnText = context.getString(R.string.ok),
                        actionBtnText = context.getString(AppOptionMenuType.EditContainer.title),
                    ),
                )
                return@launch
            }
        }

        // download any manifest components (wine/proton, dxvk, etc.) the container's config
        // references but that aren't installed yet — all sources, including custom games
        try {
            val configJson = Json.parseToJsonElement(container.containerJson).jsonObject
            val missingRequests = BestConfigService.resolveMissingManifestInstallRequests(
                context, configJson, "exact_gpu_match",
            )
            for (request in missingRequests) {
                setLoadingMessage(context.getString(R.string.main_downloading_entry, request.entry.name))
                try {
                    ManifestInstaller.installManifestEntry(
                        context, request.entry, request.isDriver, request.contentType,
                    ) { progress -> setLoadingProgress(progress.coerceIn(0f, 1f)) }
                } catch (e: Exception) {
                    Timber.e(e, "Failed to install ${request.entry.name}, continuing")
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to install manifest components")
            setLoadingDialogVisible(false)
            onPreparationFinished()
            return@launch
        }

        // Check if this is a Custom Game and validate executable selection before installing components
        // Skip the check if booting to container (Open Container menu option)
        val isCustomGame = gameSource == GameSource.CUSTOM_GAME

        // set up Ubuntu file system — download required files and install
        SplitCompat.install(context)

        if (!bootToContainer && !AnticheatGate.confirm(context, container, gameSource, useTemporaryOverride, setLoadingDialogVisible)) {
            if (useTemporaryOverride) {
                IntentLaunchManager.restoreOriginalConfiguration(context, appId)
                IntentLaunchManager.clearTemporaryOverride(appId)
            }
            setLoadingDialogVisible(false)
            onPreparationFinished()
            return@launch
        }

        try {
            LaunchDependencies().ensureLaunchDependencies(
                context = context,
                container = container,
                gameSource = gameSource,
                gameId = gameId,
                setLoadingMessage = setLoadingMessage,
                setLoadingProgress = setLoadingProgress,
            )
        } catch (e: Exception) {
            Timber.tag("preLaunchApp").e(e, "ensureLaunchDependencies failed")
            setLoadingDialogVisible(false)
            setMessageDialogState(
                MessageDialogState(
                    visible = true,
                    type = DialogType.SYNC_FAIL,
                    title = context.getString(R.string.launch_dependency_failed_title),
                    message = e.message ?: context.getString(R.string.launch_dependency_failed_message),
                    dismissBtnText = context.getString(R.string.ok),
                ),
            )
            return@launch
        }

        try {
            if (!SteamService.isImageFsInstallable(context, container.containerVariant)) {
                setLoadingMessage("Downloading first-time files")
                SteamService.downloadImageFs(
                    onDownloadProgress = { setLoadingProgress(it / 1.0f) },
                    this,
                    variant = container.containerVariant,
                    context = context,
                ).await()
            }
            if (container.containerVariant.equals(Container.GLIBC) &&
                !SteamService.isFileInstallable(context, "imagefs_patches_gamenative.tzst")
            ) {
                setLoadingMessage("Downloading Wine")
                SteamService.downloadImageFsPatches(
                    onDownloadProgress = { setLoadingProgress(it / 1.0f) },
                    this,
                    context = context,
                ).await()
            }

            if (!container.isUseLegacyDRM && !container.isLaunchRealSteam &&
                !SteamService.isFileInstallable(context, STEAM_EMULATOR_ARCHIVE)
            ) {
                setLoadingMessage("Downloading extras")
                SteamService.downloadFile(
                    onDownloadProgress = { setLoadingProgress(it / 1.0f) },
                    this,
                    context = context,
                    STEAM_EMULATOR_ARCHIVE,
                ).await()
            }
            if (gameSource == GameSource.STEAM && container.isLaunchRealSteam && !isOffline && !container.isSteamOfflineMode &&
                SteamService.getInstalledApp(gameId) != null
            ) {
                // The Valve client refuses to start a build behind its own manifest and never
                // downloads itself. Offline launches trust the manifest the app wrote, so they skip this.
                val branch = SteamService.getInstalledApp(gameId)?.branch ?: "public"
                if (SteamService.isUpdatePending(gameId, branch)) {
                    val userChoice = CompletableDeferred<Boolean>()
                    setLoadingDialogVisible(false)
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.STEAM_UPDATE_PROMPT,
                            title = context.getString(R.string.steam_update_required_title),
                            message = context.getString(R.string.steam_update_required_message),
                            confirmBtnText = context.getString(R.string.main_update_button),
                            dismissBtnText = context.getString(R.string.cancel),
                        ),
                    )
                    steamUpdateDeferred = userChoice
                    val update = userChoice.await()
                    steamUpdateDeferred = null
                    setMessageDialogState(MessageDialogState(false))
                    if (update) {
                        val dlcAppIds = SteamService.getInstalledApp(gameId)?.dlcDepots.orEmpty()
                        SteamService.downloadApp(gameId, dlcAppIds, branch = branch, mode = SteamDownloadMode.UPDATE)
                    }
                    onPreparationFinished()
                    return@launch
                }
            }
            if (container.isLaunchHeadlessSteam && !SteamService.isFileInstallable(context, REAL_STEAM_CLIENT_ARCHIVE)) {
                setLoadingMessage(context.getString(R.string.main_downloading_steam))
                SteamService.downloadFile(
                    onDownloadProgress = { setLoadingProgress(it / 1.0f) },
                    this,
                    context = context,
                    REAL_STEAM_CLIENT_ARCHIVE,
                ).await()
            }
            val isHeadlessEaLaunch = EaLaunchSupport.isHeadlessEaLaunch(
                container, gameSource, gameId, File(SteamService.getAppDirPath(gameId)),
            )
            if (isHeadlessEaLaunch) {
                setLoadingMessage(context.getString(R.string.ea_preparing))
                app.gamenative.service.ea.EaHelperArchive.download(context) { setLoadingProgress(it) }
                val signIn = EaLoginGate.ensureSignedIn(context)
                if (signIn.isFailure) {
                    Timber.tag("preLaunchApp").w(signIn.exceptionOrNull(), "EA sign-in did not complete")
                    setLoadingDialogVisible(false)
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.SYNC_FAIL,
                            title = context.getString(R.string.ea_login_required_title),
                            message = context.getString(R.string.ea_login_failed, signIn.exceptionOrNull()?.message ?: ""),
                            dismissBtnText = context.getString(R.string.ok),
                        ),
                    )
                    return@launch
                }
                app.gamenative.service.ea.EaSteamLinkGate.offerSteamLink(context)
            }
            RockstarLaunchSupport.servedLaunch(context.filesDir, container, gameSource, gameId)?.let { (rockstarGameDir, rockstarStore) ->
                val failure = RockstarLaunchSupport.prepareLaunch(
                    context, rockstarGameDir, File(container.rootDir, ".wine/drive_c"), rockstarStore, setLoadingMessage, setLoadingProgress,
                )
                if (failure != null) {
                    setLoadingDialogVisible(false)
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.SYNC_FAIL,
                            title = context.getString(R.string.rockstar_login_required_title),
                            message = failure,
                            dismissBtnText = context.getString(R.string.ok),
                        ),
                    )
                    return@launch
                }
            }
            // Games that ship a Ubisoft Connect loader run against the stand-in; the helper archive and runtime are launch dependencies.
            val ubisoftGameDir = if (gameSource == GameSource.STEAM) File(SteamService.getAppDirPath(gameId)) else null
            if (isHeadlessEaLaunch && ubisoftGameDir != null) {
                UbisoftLaunchSupport.discardPendingStatus(container)
            }
            if (!isHeadlessEaLaunch && ubisoftGameDir != null && UbisoftLaunchSupport.servesLaunch(container, ubisoftGameDir)) {
                setLoadingMessage(context.getString(R.string.ubisoft_preparing))
                val signIn = UbisoftLoginGate.ensureSignedIn(context)
                if (signIn.isFailure) {
                    Timber.tag("preLaunchApp").w(signIn.exceptionOrNull(), "Ubisoft sign-in did not complete")
                    setLoadingDialogVisible(false)
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.SYNC_FAIL,
                            title = context.getString(R.string.ubisoft_login_required_title),
                            message = context.getString(R.string.ubisoft_login_failed, signIn.exceptionOrNull()?.message ?: ""),
                            dismissBtnText = context.getString(R.string.ok),
                        ),
                    )
                    return@launch
                }
                setLoadingMessage(context.getString(R.string.ubisoft_runtime_installing))
                withContext(Dispatchers.IO) {
                    UbisoftLaunchSupport.prepare(context, container, gameId, ubisoftGameDir) { setLoadingProgress(it) }
                }
            }
            if ((container.isLaunchBionicSteam || (container.isLaunchRealSteam && !container.isLaunchHeadlessSteam)) &&
                !SteamService.isFileInstallable(context, "steam.tzst")
            ) {
                setLoadingMessage(context.getString(R.string.main_downloading_steam))
                SteamService.downloadSteam(
                    onDownloadProgress = { setLoadingProgress(it / 1.0f) },
                    this,
                    context = context,
                ).await()
            }
            if ((container.isLaunchRealSteam || container.isLaunchBionicSteam) && !SteamService.isFileInstallable(context, "steam-token.tzst")) {
                setLoadingMessage("Downloading steam-token")
                SteamService.downloadFile(
                    onDownloadProgress = { setLoadingProgress(it / 1.0f) },
                    this,
                    context = context,
                    "steam-token.tzst",
                ).await()
            }
        } catch (e: Exception) {
            Timber.tag("preLaunchApp").e(e, "File download failed")
            setLoadingDialogVisible(false)
            setMessageDialogState(
                MessageDialogState(
                    visible = true,
                    type = DialogType.SYNC_FAIL,
                    title = context.getString(R.string.download_failed_title),
                    message = e.message ?: context.getString(R.string.download_failed_message),
                    dismissBtnText = context.getString(R.string.ok),
                ),
            )
            return@launch
        }

        val loadingMessage = if (container.containerVariant.equals(Container.GLIBC)) {
            context.getString(R.string.main_installing_glibc)
        } else {
            context.getString(R.string.main_installing_bionic)
        }
        setLoadingMessage(loadingMessage)
        val imageFsInstallSuccess =
            ImageFsInstaller.installIfNeededFuture(context, context.assets, container) { progress ->
                setLoadingProgress(progress / 100f)
            }.get()

        if (!imageFsInstallSuccess) {
            Timber.tag("preLaunchApp").e("ImageFS installation failed")
            setLoadingDialogVisible(false)
            setMessageDialogState(
                MessageDialogState(
                    visible = true,
                    type = DialogType.SYNC_FAIL,
                    title = context.getString(R.string.install_failed_title),
                    message = context.getString(R.string.install_failed_message),
                    dismissBtnText = context.getString(R.string.ok),
                ),
            )
            return@launch
        }

        setLoadingMessage(context.getString(R.string.main_loading))
        setLoadingProgress(-1f)

        // must activate container before downloading save files
        containerManager.activateContainer(container)

        // If another Steam game is running on this account elsewhere, prompt the user.
        // Skip the prompt for apps we don't recognise — non-Steam shortcuts on the remote
        // device report synthetic IDs that aren't kickable.
        val isSteamGame = gameSource == GameSource.STEAM
        if (isSteamGame) {
            try {
                val currentPlaying = SteamService.getSelfCurrentlyPlayingAppId()
                if (!isOffline && currentPlaying != null && currentPlaying != gameId) {
                    val otherApp = SteamService.getAppInfoOf(currentPlaying)
                    if (otherApp != null) {
                        setLoadingDialogVisible(false)
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.ACCOUNT_SESSION_ACTIVE,
                                title = context.getString(R.string.main_app_running_title),
                                message = context.getString(R.string.main_app_running_message, otherApp.name),
                                confirmBtnText = context.getString(R.string.main_play_anyway),
                                dismissBtnText = context.getString(R.string.cancel),
                            ),
                        )
                        return@launch
                    }
                }
            } catch (_: Exception) { /* ignore persona read errors */ }
        }

        // For Custom Games, bypass Steam Cloud operations entirely and proceed to launch
        if (isCustomGame) {
            Timber.tag("preLaunchApp").i("Custom Game detected for $appId — skipping Steam Cloud sync and launching container")
            setLoadingDialogVisible(false)
            onSuccess(context, appId, launchInstanceId)
            return@launch
        }

        // For GOG Games, sync cloud saves before launch (executable already verified above via GOGService.getLaunchExecutable)
        val isGOGGame = gameSource == GameSource.GOG
        if (isGOGGame) {
            if (isLocalSavesOnly) {
                Timber.tag("GOG").i("[Cloud Saves] Local saves only enabled for $appId — skipping pre-game cloud sync")
            } else {
                Timber.tag("GOG").i("[Cloud Saves] GOG Game detected for $appId — syncing cloud saves before launch")

                // Map an explicit user choice (from the conflict dialog) to a forced sync direction.
                val gogPreferredAction = when (preferredSave) {
                    SaveLocation.Local -> "forceupload" // "Keep local" -> force local up, past the conflict guard
                    SaveLocation.Remote -> "download" // "Keep remote" -> pull cloud down
                    SaveLocation.None -> null
                }

                // Initial launch (no choice yet): detect a conflict and prompt before syncing.
                if (gogPreferredAction == null) {
                    val conflict = GOGService.detectCloudSaveConflict(context, appId)
                    if (conflict != null) {
                        Timber.tag("GOG").i("[Cloud Saves] Conflict detected for $appId — prompting user")
                        val localDate = Date(conflict.localTimestamp).toString()
                        val remoteDate = Date(conflict.remoteTimestamp).toString()
                        setLoadingDialogVisible(false)
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.SYNC_CONFLICT,
                                title = context.getString(R.string.main_save_conflict_title),
                                message = context.getString(R.string.main_save_conflict_message, localDate, remoteDate),
                                dismissBtnText = context.getString(R.string.main_keep_local),
                                confirmBtnText = context.getString(R.string.main_keep_remote),
                            ),
                        )
                        // Wait for the user; the dialog handlers re-enter preLaunchApp with a SaveLocation.
                        return@launch
                    }
                }

                // No conflict, or the user already chose a side: perform the sync.
                val action = gogPreferredAction ?: "none"
                Timber.tag("GOG").d("[Cloud Saves] Starting pre-game sync for $appId (action: $action)")
                val syncSuccess = GOGService.syncCloudSaves(
                    context = context,
                    appId = appId,
                    preferredAction = action,
                )

                if (!syncSuccess) {
                    Timber.tag("GOG").w("[Cloud Saves] Pre-game sync failed for $appId, proceeding with launch anyway")
                    // Don't block launch on sync failure - log warning and continue
                } else {
                    Timber.tag("GOG").i("[Cloud Saves] Pre-game sync completed successfully for $appId")
                }
            }

            setLoadingDialogVisible(false)
            onSuccess(context, appId, launchInstanceId)
            return@launch
        }

        // For Amazon Games, skip cloud sync entirely (Amazon doesn't support cloud saves)
        val isAmazonGame = gameSource == GameSource.AMAZON
        if (isAmazonGame) {
            Timber.tag("preLaunchApp").i("Amazon Game detected for $appId — skipping cloud sync and launching container")
            setLoadingDialogVisible(false)
            onSuccess(context, appId, launchInstanceId)
            return@launch
        }

        val storeGame = if (StoreGames.isStore(gameSource)) StoreGames.game(gameId) else null
        val store = storeGame?.let { StoreGames.adapter(it) }
        if (storeGame != null && store != null) {
            setLoadingMessage(context.getString(R.string.store_preparing, store.displayName))
            setLoadingProgress(-1f)
            // Save conflicts reuse the store's existing conflict dialog, which relaunches with its preferred save.
            val ubisoft = gameSource == GameSource.UBISOFT
            when (val prep = store.prepareLaunch(context, container, storeGame, if (ubisoft) ubisoftPreferredSave else eaPreferredSave)) {
                is StoreLaunchPrep.Ready -> {
                    setLoadingDialogVisible(false)
                    onSuccess(context, appId, launchInstanceId)
                }
                is StoreLaunchPrep.SaveConflict -> {
                    setLoadingDialogVisible(false)
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = if (ubisoft) DialogType.UBISOFT_SYNC_CONFLICT else DialogType.EA_SYNC_CONFLICT,
                            title = context.getString(R.string.main_save_conflict_title),
                            message = context.getString(
                                R.string.main_save_conflict_message,
                                Date(prep.localMillis).toString(),
                                prep.remoteMillis?.let { Date(it).toString() } ?: context.getString(R.string.container_storage_source_unknown),
                            ),
                            dismissBtnText = context.getString(R.string.main_keep_local),
                            confirmBtnText = context.getString(R.string.main_keep_remote),
                        ),
                    )
                }
                is StoreLaunchPrep.Failed -> {
                    setLoadingDialogVisible(false)
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.SYNC_FAIL,
                            title = context.getString(R.string.store_launch_failed_title, store.displayName),
                            message = prep.message,
                            dismissBtnText = context.getString(R.string.ok),
                        ),
                    )
                }
            }
            return@launch
        }

        // For Epic Games, sync cloud saves before launch (executable already verified above via EpicService.getLaunchExecutable)
        val isEpicGame = gameSource == GameSource.EPIC
        if (isEpicGame) {
            if (isLocalSavesOnly) {
                Timber.tag("Epic").i("[Cloud Saves] Local saves only enabled for $appId — skipping pre-game cloud sync")
            } else {
                // Handle Cloud Saves
                Timber.tag("Epic").i("[Cloud Saves] Epic Game detected for $appId — syncing cloud saves before launch")
                // Sync cloud saves (download latest saves before playing)
                Timber.tag("Epic").d("[Cloud Saves] Starting pre-game download sync for $appId")
                val syncSuccess = app.gamenative.service.epic.EpicCloudSavesManager.syncCloudSaves(
                    context = context,
                    appId = gameId,
                )

                if (!syncSuccess) {
                    Timber.tag("Epic").w("[Cloud Saves] Download sync failed for $appId, proceeding with launch anyway")
                    // Don't block launch on sync failure - log warning and continue
                } else {
                    Timber.tag("Epic").i("[Cloud Saves] Download sync completed successfully for $appId")
                }
            }

            // Delete Ownership Token if exists
            Timber.tag("Epic").i("[Ownership Tokens] Cleaning up launch tokens for Epic games...")
            EpicService.cleanupLaunchTokens(context, container)

            setLoadingDialogVisible(false)
            onSuccess(context, appId, launchInstanceId)
            return@launch
        }

        val ubisoftGameDir = File(SteamService.getAppDirPath(gameId))
        val ubisoftRecoveryFailed = gameSource == GameSource.STEAM &&
            !UbisoftLaunchSupport.recoverBeforeLaunch(container, gameId, ubisoftGameDir)
        val suppressUbisoftExitSync = ubisoftRecoveryFailed && bootToContainer
        if (ubisoftRecoveryFailed) {
            Timber.tag("UbisoftCloud").w("Could not recover an interrupted save apply before launching $appId")
            if (!bootToContainer) {
                UbisoftCloudSavesManager.forgetSession(gameId)
                if (useTemporaryOverride) {
                    IntentLaunchManager.restoreOriginalConfiguration(context, appId)
                    IntentLaunchManager.clearTemporaryOverride(appId)
                }
                if (UbisoftCloudSavesManager.pendingApplyJournalIsUnreadable(container.rootDir, gameId)) {
                    val backupRoot = UbisoftCloudSavesManager.recoveryBackupRoot(container.rootDir, gameId)
                    setLoadingDialogVisible(false)
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.UBISOFT_JOURNAL_RECOVERY,
                            title = context.getString(R.string.ubisoft_error_title),
                            message = context.getString(R.string.ubisoft_journal_recovery_message, backupRoot.absolutePath),
                            confirmBtnText = context.getString(R.string.reset),
                            dismissBtnText = context.getString(R.string.cancel),
                            targetAppId = appId,
                        ),
                    )
                    return@launch
                }
                setLoadingDialogVisible(false)
                setMessageDialogState(
                    MessageDialogState(
                        visible = true,
                        type = DialogType.SYNC_FAIL,
                        title = context.getString(R.string.sync_error_title),
                        message = context.getString(R.string.main_sync_failed, "Ubisoft save recovery"),
                        dismissBtnText = context.getString(R.string.ok),
                    ),
                )
                return@launch
            }
        }

        if (skipCloudSync || isLocalSavesOnly) {
            if (isLocalSavesOnly) {
                Timber.tag("preLaunchApp").i("Local saves only enabled for $appId — skipping Steam Cloud sync")
            } else {
                Timber.tag("preLaunchApp").w("Skipping Steam Cloud sync for $appId by user request")
            }
            runCatching { UbisoftCloudSavesManager.forgetSession(gameId) }
            if (suppressUbisoftExitSync) {
                launchInstanceId?.let { UbisoftCloudSavesManager.suppressExitSyncForLaunch(gameId, it) }
            }
            setLoadingDialogVisible(false)
            onSuccess(context, appId, launchInstanceId)
            return@launch
        }

        // For Steam games, sync save files and check no pending remote operations are running
        val prefixToPath: (String) -> String = { prefix ->
            PathType.from(prefix).toAbsPath(container, gameId, SteamService.userSteamId!!.accountID)
        }

        // Workshop mod sync: check for updates and download if needed
        val appDao = SteamService.instance?.appDao
        val workshopMods = appDao?.getWorkshopMods(gameId) ?: false
        val enabledWorkshopIds = WorkshopManager.parseEnabledIds(
            appDao?.getEnabledWorkshopItemIds(gameId),
        )
        Timber.tag("Workshop").i(
            "Workshop launch check: workshopMods=$workshopMods, enabledIds=${enabledWorkshopIds.size}"
        )
        if (workshopMods && enabledWorkshopIds.isNotEmpty()) {
            try {
                // Skip workshop sync if Steam isn't fully connected yet
                // (can happen if the user taps Play immediately after opening the app).
                if (isOffline || !SteamService.isConnected || !SteamService.isLoggedIn) {
                    Timber.tag("Workshop").w(
                        "Steam not connected/logged in or offline, skipping workshop sync for appId=$gameId"
                    )
                    if (gameId == SlayTheSpireModTheSpireCompatibility.APP_ID) {
                        setLoadingMessage(context.getString(R.string.workshop_processing))
                        setLoadingProgress(-1f)
                        WorkshopManager.configureLocalWorkshopContentForEnabledIds(
                            context = context,
                            appId = gameId,
                            enabledIds = enabledWorkshopIds,
                        )
                    }
                } else {
                // If a background download is still running from the save
                // handler, wait for it to finish so its markers are on disk
                // before we check for updates (avoids false re-download prompt).
                SteamService.getAppDownloadInfo(gameId)?.let { activeDownload ->
                    Timber.tag("Workshop").i(
                        "Active workshop download in progress for appId=$gameId, waiting…"
                    )
                    setLoadingMessage(context.getString(R.string.workshop_checking_mods))
                    setLoadingProgress(-1f)
                    activeDownload.awaitCompletion(timeoutMs = 120_000)
                    Timber.tag("Workshop").i("Active download finished, proceeding with update check")
                }

                setLoadingMessage(context.getString(R.string.workshop_checking_mods))
                setLoadingProgress(-1f)

                val updateCheck = WorkshopManager.checkForWorkshopUpdates(
                    appId = gameId,
                    enabledIds = enabledWorkshopIds,
                    context = context,
                )

                if (updateCheck != null) {
                    val totalBytes = updateCheck.totalUpdateBytes
                    val thresholdBytes = WorkshopManager.getUpdateThresholdBytes()
                    val sizeMB = String.format(Locale.US, "%.0f", totalBytes / 1_048_576.0)
                    Timber.tag("Workshop").i(
                        "${updateCheck.itemsToSync.size} mod update(s), ${sizeMB}MB total"
                    )

                    // Decide whether to download: auto if under threshold, prompt if over
                    val shouldDownload = if (totalBytes > thresholdBytes) {
                        val userChoice = CompletableDeferred<Boolean>()
                        setLoadingDialogVisible(false)
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.WORKSHOP_UPDATE_PROMPT,
                                title = context.getString(R.string.workshop_update_title),
                                message = context.getString(R.string.workshop_update_prompt, sizeMB),
                                confirmBtnText = context.getString(R.string.workshop_download_btn),
                                dismissBtnText = context.getString(R.string.workshop_skip_btn),
                            )
                        )
                        workshopUpdateDeferred = userChoice
                        val result = userChoice.await()
                        workshopUpdateDeferred = null
                        setMessageDialogState(MessageDialogState(false))
                        setLoadingDialogVisible(true)
                        result
                    } else {
                        true // Under threshold, download automatically
                    }

                    var downloadedItems = false

                    if (shouldDownload) {
                        val spaceError = WorkshopManager.checkDiskSpace(
                            updateCheck.workshopContentDir, totalBytes * 2,
                        )
                        if (spaceError != null) {
                            Timber.tag("Workshop").e(spaceError)
                            SnackbarManager.show(spaceError)
                        } else {
                            val steamClient = SteamService.instance?.steamClient
                            if (steamClient != null) {
                                setLoadingMessage("Downloading Workshop Mods (0/${updateCheck.itemsToSync.size})")
                                val licenses = SteamService.getLicensesFromDb()
                                var currentCompleted = 0
                                var currentTitle = updateCheck.itemsToSync.firstOrNull()?.title ?: ""

                                val successCount = WorkshopManager.downloadItems(
                                    items = updateCheck.itemsToSync,
                                    steamClient = steamClient,
                                    licenses = licenses,
                                    workshopContentDir = updateCheck.workshopContentDir,
                                    onItemProgress = { completed, total, title ->
                                        currentCompleted = completed
                                        currentTitle = title
                                        setLoadingMessage(
                                            context.getString(R.string.workshop_downloading, completed, total) +
                                                "\n$title"
                                        )
                                    },
                                    onBytesProgress = { downloaded, total ->
                                        if (total > 0) {
                                            setLoadingProgress(downloaded.toFloat() / total.toFloat())
                                            setLoadingMessage(
                                                context.getString(R.string.workshop_downloading, currentCompleted, updateCheck.itemsToSync.size) +
                                                    "\n$currentTitle\n" +
                                                    "${StringUtils.formatBytes(downloaded)} / ${StringUtils.formatBytes(total)}"
                                            )
                                        }
                                    },
                                )

                                val failedCount = updateCheck.itemsToSync.size - successCount
                                if (failedCount > 0) {
                                    Timber.tag("Workshop").w("$failedCount mod update(s) failed")
                                    SnackbarManager.show(context.getString(R.string.workshop_failed_count, failedCount))
                                }
                                downloadedItems = true
                            }
                        }
                    } else {
                        Timber.tag("Workshop").i("User skipped workshop mod updates")
                    }

                    // Post-processing and symlinks (runs for both download and skip paths)
                    setLoadingMessage(context.getString(R.string.workshop_processing))
                    setLoadingProgress(-1f)
                    WorkshopManager.runPostProcessing(
                        if (downloadedItems) updateCheck.itemsToSync else null,
                        updateCheck.allItems, updateCheck.workshopContentDir,
                    ) { status ->
                        setLoadingMessage(status)
                    }
                    WorkshopManager.configureSymlinksForApp(
                        context, gameId, updateCheck.allItems,
                        updateCheck.winePrefix, updateCheck.workshopContentDir,
                    )
                }
                // If updateCheck is null, checkForWorkshopUpdates already handled everything
                Timber.tag("Workshop").i("Workshop mod sync complete for appId=$gameId")
                } // else (isLoggedIn)
            } catch (e: Exception) {
                Timber.tag("Workshop").e(e, "Workshop mod sync failed, continuing without mods")
            }
        } else if (
            gameId == SlayTheSpireModTheSpireCompatibility.APP_ID &&
            File(SteamService.getAppDirPath(gameId)).isDirectory
        ) {
            withContext(Dispatchers.IO) {
                WorkshopManager.cleanupDisabledWorkshopArtifactsForApp(context, gameId)
            }
        }

        setLoadingMessage("Syncing cloud saves")
        setLoadingProgress(-1f)
        if (!bootToContainer && container.isLaunchHeadlessSteam && gameSource == GameSource.STEAM) {
            try {
                val eaGameDir = File(SteamService.getAppDirPath(gameId))
                // EA save recovery is independent of which Steam mode wins launch dispatch.
                if (EaLaunchSupport.isEaTitle(gameId, eaGameDir)) {
                    val eaPreference = when (eaPreferredSave) {
                        SaveLocation.Local -> EaCloudPreference.LOCAL
                        SaveLocation.Remote -> EaCloudPreference.REMOTE
                        SaveLocation.None -> EaCloudPreference.NONE
                    }
                    val eaPull = EaCloudSavesManager.syncBeforeLaunch(context, container, gameId, eaGameDir, eaPreference)
                    if (eaPull is EaCloudSavesManager.PullResult.Conflict) {
                        Timber.tag("EA").i("Cloud save conflict for $appId, prompting user")
                        val localDate = Date(eaPull.localMillis).toString()
                        val remoteDate = eaPull.remoteMillis?.let { Date(it).toString() }
                            ?: context.getString(R.string.container_storage_source_unknown)
                        setLoadingDialogVisible(false)
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.EA_SYNC_CONFLICT,
                                title = context.getString(R.string.main_save_conflict_title),
                                message = context.getString(R.string.main_save_conflict_message, localDate, remoteDate),
                                dismissBtnText = context.getString(R.string.main_keep_local),
                                confirmBtnText = context.getString(R.string.main_keep_remote),
                            ),
                        )
                        return@launch
                    }
                    Timber.tag("EA").i("Cloud save pull for $appId: $eaPull")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.tag("EA").w("Cloud save pull failed for $appId: ${e.javaClass.simpleName}")
            }
        }

        if (gameSource == GameSource.STEAM && (container.isLaunchHeadlessSteam || container.isLaunchBionicSteam) &&
            !container.isLocalSavesOnly && !bootToContainer && !isOffline
        ) {
            try {
                val rockstarGameDir = File(SteamService.getAppDirPath(gameId))
                if (RockstarLaunchSupport.isRockstarTitle(rockstarGameDir)) {
                    val rockstarPreference = when (rockstarPreferredSave) {
                        SaveLocation.Local -> RockstarCloudPreference.LOCAL
                        SaveLocation.Remote -> RockstarCloudPreference.REMOTE
                        SaveLocation.None -> RockstarCloudPreference.NONE
                    }
                    val rockstarPull = RockstarCloudSavesManager.syncBeforeLaunch(context, container, rockstarGameDir, rockstarPreference)
                    if (rockstarPull is RockstarCloudSavesManager.PullResult.Conflict) {
                        Timber.tag("RockstarCloud").i("Cloud save conflict for $appId, prompting user")
                        val localDate = Date(rockstarPull.localMillis).toString()
                        val remoteDate = rockstarPull.remoteMillis?.let { Date(it).toString() }
                            ?: context.getString(R.string.container_storage_source_unknown)
                        setLoadingDialogVisible(false)
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.ROCKSTAR_SYNC_CONFLICT,
                                title = context.getString(R.string.main_save_conflict_title),
                                message = context.getString(R.string.main_save_conflict_message, localDate, remoteDate),
                                dismissBtnText = context.getString(R.string.main_keep_local),
                                confirmBtnText = context.getString(R.string.main_keep_remote),
                            ),
                        )
                        return@launch
                    }
                    Timber.tag("RockstarCloud").i("Cloud save pull for $appId: $rockstarPull")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.tag("RockstarCloud").w("Cloud save pull failed for $appId: ${e.javaClass.simpleName}")
            }
        } else {
            runCatching { RockstarCloudSavesManager.forgetSession(File(SteamService.getAppDirPath(gameId))) }
        }

        if (gameSource == GameSource.STEAM && (container.isLaunchHeadlessSteam || container.isLaunchBionicSteam) &&
            !container.isLocalSavesOnly && !bootToContainer && !isOffline &&
            !EaLaunchSupport.isHeadlessEaLaunch(container, gameSource, gameId, File(SteamService.getAppDirPath(gameId)))
        ) {
            try {
                if (UbisoftLaunchSupport.isUbisoftTitle(File(SteamService.getAppDirPath(gameId)))) {
                    val ubisoftPreference = when (ubisoftPreferredSave) {
                        SaveLocation.Local -> UbisoftCloudPreference.LOCAL
                        SaveLocation.Remote -> UbisoftCloudPreference.REMOTE
                        SaveLocation.None -> UbisoftCloudPreference.NONE
                    }
                    val ubisoftPull = UbisoftCloudSavesManager.syncBeforeLaunch(context, container, gameId, ubisoftPreference)
                    if (ubisoftPull is UbisoftCloudSavesManager.PullResult.Conflict) {
                        Timber.tag("UbisoftCloud").i("Cloud save conflict for $appId, prompting user")
                        val localDate = Date(ubisoftPull.localMillis).toString()
                        val remoteDate = ubisoftPull.remoteMillis?.let { Date(it).toString() }
                            ?: context.getString(R.string.container_storage_source_unknown)
                        setLoadingDialogVisible(false)
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.UBISOFT_SYNC_CONFLICT,
                                title = context.getString(R.string.main_save_conflict_title),
                                message = context.getString(R.string.main_save_conflict_message, localDate, remoteDate),
                                dismissBtnText = context.getString(R.string.main_keep_local),
                                confirmBtnText = context.getString(R.string.main_keep_remote),
                            ),
                        )
                        return@launch
                    }
                    Timber.tag("UbisoftCloud").i("Cloud save pull for $appId: $ubisoftPull")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.tag("UbisoftCloud").w("Cloud save pull failed for $appId: ${e.javaClass.simpleName}")
            }
        } else {
            runCatching { UbisoftCloudSavesManager.forgetSession(gameId) }
        }

        val postSyncInfo = SteamService.beginLaunchApp(
            appId = gameId,
            prefixToPath = prefixToPath,
            ignorePendingOperations = ignorePendingOperations,
            preferredSave = preferredSave,
            parentScope = this,
            isOffline = isOffline || (bootToContainer && ubisoftRecoveryFailed),
            onProgress = { message, progress ->
                setLoadingMessage(message)
                setLoadingProgress(if (progress < 0) -1f else progress)
            },
        ).await()

        setLoadingDialogVisible(false)

        when (postSyncInfo.syncResult) {
            SyncResult.Conflict -> {
                val localDate = Date(postSyncInfo.localTimestamp).toString()
                val remoteDate = Date(postSyncInfo.remoteTimestamp).toString()
                val (conflictTitle, conflictMessage) = postSyncInfo.conflictUfsVersion
                    ?.let { v ->
                        val titleId = context.resources.getIdentifier(
                            "main_save_conflict_upgrade_v${v}_title", "string", context.packageName,
                        )
                        val msgId = context.resources.getIdentifier(
                            "main_save_conflict_upgrade_v${v}_message", "string", context.packageName,
                        )
                        if (titleId != 0 && msgId != 0) {
                            context.getString(titleId) to context.getString(msgId, localDate, remoteDate)
                        } else {
                            null
                        }
                    }
                    ?: run {
                        context.getString(R.string.main_save_conflict_title) to
                            context.getString(R.string.main_save_conflict_message, localDate, remoteDate)
                    }
                setMessageDialogState(
                    MessageDialogState(
                        visible = true,
                        type = DialogType.SYNC_CONFLICT,
                        title = conflictTitle,
                        message = conflictMessage,
                        dismissBtnText = context.getString(R.string.main_keep_local),
                        confirmBtnText = context.getString(R.string.main_keep_remote),
                    ),
                )
            }

            SyncResult.InProgress -> {
                if (useTemporaryOverride && retryCount < 5) {
                    // For intent launches, retry after a short delay (max 5 retries = ~10 seconds)
                    Timber.i("Sync in progress for intent launch, retrying in 2 seconds... (attempt ${retryCount + 1}/5)")
                    delay(2000)
                    preLaunchApp(
                        context = context,
                        appId = appId,
                        ignorePendingOperations = ignorePendingOperations,
                        preferredSave = preferredSave,
                        eaPreferredSave = eaPreferredSave,
                        rockstarPreferredSave = rockstarPreferredSave,
                        ubisoftPreferredSave = ubisoftPreferredSave,
                        useTemporaryOverride = useTemporaryOverride,
                        setLoadingDialogVisible = setLoadingDialogVisible,
                        setLoadingProgress = setLoadingProgress,
                        setLoadingMessage = setLoadingMessage,
                        setMessageDialogState = setMessageDialogState,
                        onSuccess = onSuccess,
                        retryCount = retryCount + 1,
                        launchInstanceId = launchInstanceId,
                        bootToContainer = bootToContainer,
                    )
                } else {
                    setMessageDialogState(
                        MessageDialogState(
                            visible = true,
                            type = DialogType.SYNC_IN_PROGRESS,
                            title = context.getString(R.string.sync_error_title),
                            message = context.getString(R.string.main_sync_in_progress_launch_anyway_message),
                            confirmBtnText = context.getString(R.string.main_launch_anyway),
                            dismissBtnText = context.getString(R.string.main_wait),
                        ),
                    )
                }
            }

            SyncResult.UnknownFail,
            SyncResult.DownloadFail,
            SyncResult.UpdateFail,
            -> {
                setMessageDialogState(
                    MessageDialogState(
                        visible = true,
                        type = DialogType.SYNC_FAIL,
                        title = context.getString(R.string.sync_error_title),
                        message = context.getString(R.string.main_sync_failed, postSyncInfo.syncResult.toString()),
                        dismissBtnText = context.getString(R.string.ok),
                    ),
                )
            }

            SyncResult.PendingOperations -> {
                Timber.i(
                    "Pending remote operations:${
                        postSyncInfo.pendingRemoteOperations.joinToString("\n") { pro ->
                            "\n\tmachineName: ${pro.machineName}" +
                                "\n\ttimestamp: ${Date(pro.timeLastUpdated * 1000L)}" +
                                "\n\toperation: ${pro.operation}"
                        }
                    }",
                )
                if (postSyncInfo.pendingRemoteOperations.size == 1) {
                    val pro = postSyncInfo.pendingRemoteOperations.first()
                    val gameName = SteamService.getAppInfoOf(ContainerUtils.extractGameIdFromContainerId(appId))?.name ?: ""
                    val dateStr = Date(pro.timeLastUpdated * 1000L).toString()
                    when (pro.operation) {
                        ECloudPendingRemoteOperation.k_ECloudPendingRemoteOperationUploadInProgress -> {
                            // maybe this should instead wait for the upload to finish and then
                            // launch the app
                            setMessageDialogState(
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.PENDING_UPLOAD_IN_PROGRESS,
                                    title = context.getString(R.string.main_upload_in_progress_title),
                                    message = context.getString(
                                        R.string.main_upload_in_progress_message,
                                        gameName,
                                        pro.machineName,
                                        dateStr,
                                    ),
                                    dismissBtnText = context.getString(R.string.ok),
                                ),
                            )
                        }

                        ECloudPendingRemoteOperation.k_ECloudPendingRemoteOperationUploadPending -> {
                            setMessageDialogState(
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.PENDING_UPLOAD,
                                    title = context.getString(R.string.main_pending_upload_title),
                                    message = context.getString(
                                        R.string.main_pending_upload_message,
                                        gameName,
                                        pro.machineName,
                                        dateStr,
                                    ),
                                    confirmBtnText = context.getString(R.string.main_play_anyway),
                                    dismissBtnText = context.getString(R.string.cancel),
                                ),
                            )
                        }

                        ECloudPendingRemoteOperation.k_ECloudPendingRemoteOperationAppSessionActive -> {
                            setMessageDialogState(
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.APP_SESSION_ACTIVE,
                                    title = context.getString(R.string.main_app_running_title),
                                    message = context.getString(
                                        R.string.main_app_running_other_device,
                                        pro.machineName,
                                        gameName,
                                        dateStr,
                                    ),
                                    confirmBtnText = context.getString(R.string.main_play_anyway),
                                    dismissBtnText = context.getString(R.string.cancel),
                                ),
                            )
                        }

                        ECloudPendingRemoteOperation.k_ECloudPendingRemoteOperationAppSessionSuspended -> {
                            // I don't know what this means, yet
                            setMessageDialogState(
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.APP_SESSION_SUSPENDED,
                                    title = context.getString(R.string.sync_error_title),
                                    message = context.getString(R.string.main_app_session_suspended),
                                    dismissBtnText = context.getString(R.string.ok),
                                ),
                            )
                        }

                        ECloudPendingRemoteOperation.k_ECloudPendingRemoteOperationNone -> {
                            // why are we here
                            setMessageDialogState(
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.PENDING_OPERATION_NONE,
                                    title = context.getString(R.string.sync_error_title),
                                    message = context.getString(R.string.main_pending_operation_none),
                                    dismissBtnText = context.getString(R.string.ok),
                                ),
                            )
                        }
                    }
                } else {
                    val uploadInProgress = postSyncInfo.pendingRemoteOperations.firstOrNull {
                        it.operation == ECloudPendingRemoteOperation.k_ECloudPendingRemoteOperationUploadInProgress
                    }
                    if (uploadInProgress != null) {
                        val gameName = SteamService.getAppInfoOf(ContainerUtils.extractGameIdFromContainerId(appId))?.name ?: ""
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.PENDING_UPLOAD_IN_PROGRESS,
                                title = context.getString(R.string.main_upload_in_progress_title),
                                message = context.getString(
                                    R.string.main_upload_in_progress_message,
                                    gameName,
                                    uploadInProgress.machineName,
                                    Date(uploadInProgress.timeLastUpdated * 1000L).toString(),
                                ),
                                dismissBtnText = context.getString(R.string.ok),
                            ),
                        )
                    } else {
                        setMessageDialogState(
                            MessageDialogState(
                                visible = true,
                                type = DialogType.MULTIPLE_PENDING_OPERATIONS,
                                title = context.getString(R.string.sync_error_title),
                                message = context.getString(R.string.main_multiple_pending_operations_message),
                                confirmBtnText = context.getString(R.string.main_play_anyway),
                                dismissBtnText = context.getString(R.string.cancel),
                            ),
                        )
                    }
                }
            }

            SyncResult.UpToDate,
            SyncResult.Success,
            -> {
                if (suppressUbisoftExitSync) {
                    launchInstanceId?.let { UbisoftCloudSavesManager.suppressExitSyncForLaunch(gameId, it) }
                }
                onSuccess(context, appId, launchInstanceId)
            }
        }
    }
}
