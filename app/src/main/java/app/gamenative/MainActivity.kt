package app.gamenative

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color.TRANSPARENT
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import app.gamenative.ui.component.LastInput
import app.gamenative.html5.host.PAUSE_MEDIA_JS
import app.gamenative.html5.host.RESUME_MEDIA_JS
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.intercept.Interceptor
import coil.request.CachePolicy
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.billing.Membership
import app.gamenative.events.AndroidEvent
import app.gamenative.mods.NexusAuthManager
import app.gamenative.mods.NexusDownloadLinkInbox
import app.gamenative.mods.NexusIntegrationStatus
import app.gamenative.mods.NexusNxmSubmission
import app.gamenative.mods.NexusPendingDownloadStore
import app.gamenative.ui.screen.library.appscreen.BaseAppScreen
import app.gamenative.service.SteamService
import app.gamenative.service.gog.GOGService
import app.gamenative.service.epic.EpicService
import app.gamenative.ui.PluviaMain
import app.gamenative.ui.trackAiDebug
import app.gamenative.ui.trackMembershipPrompt
import app.gamenative.ui.enums.Orientation
import app.gamenative.ui.screen.support.SupportSession
import app.gamenative.ui.util.LocalSnackbarHostController
import app.gamenative.ui.util.SnackbarHostController
import app.gamenative.utils.AnimatedPngDecoder
import app.gamenative.data.GameSource
import app.gamenative.powercontrol.PowerManager
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.IconDecoder
import app.gamenative.service.cloud.PendingSaveUploads
import app.gamenative.service.cloud.SaveUploadService
import app.gamenative.utils.IntentLaunchManager
import app.gamenative.utils.LauncherOrientation
import app.gamenative.utils.LocaleHelper
import app.gamenative.ui.util.SnackbarManager
import com.posthog.PostHog
import com.skydoves.landscapist.coil.LocalCoilImageLoader
import com.winlator.core.AppUtils
import com.winlator.inputcontrols.ControllerManager
import com.winlator.inputcontrols.ExternalController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.EnumSet
import kotlin.math.abs
import okio.Path.Companion.toOkioPath
import timber.log.Timber

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    companion object {
        private val nxmIntentMutex = Mutex()

        private const val IMAGE_LOAD_PARALLELISM = 16

        private var totalIndex = 0

        private var currentOrientationChangeValue: Int = 0
        private var availableOrientations: EnumSet<Orientation> = EnumSet.of(Orientation.UNSPECIFIED)

        fun isHeadset(context: Context): Boolean =
            context.packageManager.hasSystemFeature("android.hardware.vr.headtracking") ||
                Build.MANUFACTURER.equals("Oculus", true) ||
                Build.MANUFACTURER.equals("Meta", true) ||
                Build.MANUFACTURER.equals("Pico", true)

        fun isMetaQuest(): Boolean =
            Build.MANUFACTURER.equals("Oculus", true) ||
                Build.MANUFACTURER.equals("Meta", true) ||
                Build.BRAND.equals("oculus", true)

        const val ACTION_OPEN_SUPPORT = "app.gamenative.OPEN_SUPPORT_CONVERSATION"
        const val EXTRA_SUPPORT_CONVERSATION = "support_conversation_id"

        // Store pending launch request to be processed after UI is ready
        @Volatile
        private var pendingLaunchRequest: IntentLaunchManager.LaunchRequest? = null

        // Atomically get and clear the pending launch request
        fun consumePendingLaunchRequest(): IntentLaunchManager.LaunchRequest? {
            synchronized(this) {
                val request = pendingLaunchRequest
                Timber.d("[IntentLaunch]: Consuming pending launch request for app ${request?.appId}")
                pendingLaunchRequest = null
                return request
            }
        }

        // Atomically set a new pending launch request
        fun setPendingLaunchRequest(request: IntentLaunchManager.LaunchRequest) {
            synchronized(this) {
                Timber.d("[IntentLaunch]: Setting pending launch request for app ${request?.appId}")
                pendingLaunchRequest = request
            }
        }

        fun hasPendingLaunchRequest(): Boolean {
            return pendingLaunchRequest != null
        }

        fun peekPendingLaunchRequest(): IntentLaunchManager.LaunchRequest? {
            synchronized(this) {
                return pendingLaunchRequest
            }
        }

        @Volatile
        var wasLaunchedViaExternalIntent: Boolean = false
    }

    private val onSetSystemUi: (AndroidEvent.SetSystemUIVisibility) -> Unit = {
        desiredSystemUiVisible = it.visible
        applyImmersiveMode()
    }

    private val onSetAllowedOrientation: (AndroidEvent.SetAllowedOrientation) -> Unit = {
        // Log.d("MainActivity", "Requested allowed orientations of $it")
        availableOrientations = it.orientations
        setOrientationTo(currentOrientationChangeValue, availableOrientations)
    }

    private val onStartOrientator: (AndroidEvent.StartOrientator) -> Unit = {
        // TODO: When rotating the device on login screen:
        //  StrictMode policy violation: android.os.strictmode.LeakedClosableViolation: A resource was acquired at attached stack trace but never released. See java.io.Closeable for information on avoiding resource leaks.
        startOrientator()
    }

    /**
     * Rotate button in the System menu: memory of the launcher orientation lives here so
     * the sensor orientator, game requests and the button all share one code path.
     * The ring starts one quarter turn after the device's natural orientation and ends on
     * auto, so the first press always turns the picture and every press changes the state.
     */
    private val onRotateLauncherOrientation: (AndroidEvent.RotateLauncherOrientation) -> Unit = {
        if (isHeadset(this)) {
            Timber.d("RotateLauncherOrientation ignored: headset keeps a fixed landscape projection")
        } else {
            val next = LauncherOrientation.nextState(
                LauncherOrientation.stored(),
                LauncherOrientation.naturalPortrait(this),
                LauncherOrientation.currentlyPortrait(this),
            )
            LauncherOrientation.store(next)

            // Apply the choice immediately rather than relying on setOrientationTo alone: it
            // also carries the in-game allowed-orientation math, which would ignore the press
            // whenever the last orientation request was not the launcher's auto set.
            val target = LauncherOrientation.launcherTarget()
            if (requestedOrientation != target) {
                requestedOrientation = target
            }
            setOrientationTo(currentOrientationChangeValue, availableOrientations)
        }
    }

    private val onEndProcess: (AndroidEvent.EndProcess) -> Unit = {
        finishAndRemoveTask()
    }

    private var controllerInputManager: InputManager? = null
    private val controllerDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            ControllerManager.getInstance().onDeviceConnected(deviceId)
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            ControllerManager.getInstance().onDeviceDisconnected(deviceId)
            ExternalController.forgetDevice(deviceId)
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            ControllerManager.getInstance().onDeviceConnected(deviceId)
        }
    }

    private var index = totalIndex++

    // Add a property to keep a reference to the orientation sensor listener
    private var orientationSensorListener: OrientationEventListener? = null
    private var desiredSystemUiVisible: Boolean = false

    // Cover-art image loader; held so we can drop its GPU-backed bitmap cache when
    // the library is backgrounded (e.g. while a game is running) to free memory.
    private var appImageLoader: ImageLoader? = null

    private fun releaseImageCaches() {
        appImageLoader?.memoryCache?.clear()
    }

    override fun attachBaseContext(newBase: Context) {
        // Initialize PrefManager to read language setting
        PrefManager.init(newBase)

        // Apply the saved language preference before creating the activity
        val languageCode = PrefManager.appLanguage
        val context = LocaleHelper.applyLanguage(newBase, languageCode)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Full immersive mode - transparent system bars for console-like experience
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        app.gamenative.launch.installLaunchReadiness(applicationContext, lifecycleScope)

        if (isHeadset(this)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            android.view.InputDevice.getDeviceIds().forEach { id ->
                val d = android.view.InputDevice.getDevice(id) ?: return@forEach
                val axes = d.motionRanges.joinToString(",") { mr -> "axis=${mr.axis}(min=${mr.min},max=${mr.max})" }
                Timber.tag("HeadsetInput").i(
                    "id=$id name='${d.name}' sources=0x%08x vendor=0x%04x product=0x%04x isGamepad=%b axes=[$axes]",
                    d.sources, d.vendorId, d.productId, d.sources and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD
                )
            }
        }

        // Restore the orientation picked with the System menu rotate button.
        LauncherOrientation.applyStored(this)

        // stale keepAlive from a prior crash/swipe — no container is actually running
        if (SteamService.keepAlive && PluviaApp.xEnvironment == null && PluviaApp.activeWebView == null) {
            Timber.w("onCreate: clearing stale keepAlive — no container running")
            PluviaApp.shutdownEnvironment()
        }

        // Apply immersive mode based on user preference
        applyImmersiveMode()

        // Initialize the controller management system
        ControllerManager.getInstance().init(applicationContext)
        controllerInputManager = getSystemService(Context.INPUT_SERVICE) as InputManager
        controllerInputManager?.registerInputDeviceListener(controllerDeviceListener, null)

        ContainerUtils.setContainerDefaults(applicationContext)

        handleLaunchIntent(intent)

        SaveUploadService.resume(this)

        // Prevent device from sleeping while app is open
        AppUtils.keepScreenOn(this)

        // startOrientator() // causes memory leak since activity restarted every orientation change
        PluviaApp.events.on<AndroidEvent.SetSystemUIVisibility, Unit>(onSetSystemUi)
        PluviaApp.events.on<AndroidEvent.StartOrientator, Unit>(onStartOrientator)
        PluviaApp.events.on<AndroidEvent.RotateLauncherOrientation, Unit>(onRotateLauncherOrientation)
        PluviaApp.events.on<AndroidEvent.SetAllowedOrientation, Unit>(onSetAllowedOrientation)
        PluviaApp.events.on<AndroidEvent.EndProcess, Unit>(onEndProcess)

        setContent {
            var hasNotificationPermission by remember { mutableStateOf(false) }
            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { isGranted ->
                hasNotificationPermission = isGranted
            }

            LaunchedEffect(Unit) {
                if (!BuildConfig.MODERN_XR && !hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            val context = LocalContext.current
            val imageLoader = remember {
                val memoryCache = MemoryCache.Builder(context)
                    .maxSizePercent(0.1)
                    .strongReferencesEnabled(true)
                    .build()

                val diskCache = DiskCache.Builder()
                    .maxSizePercent(0.03)
                    .directory(context.cacheDir.resolve("image_cache").toOkioPath())
                    .build()

                // val logger = if (BuildConfig.DEBUG) DebugLogger() else null

                ImageLoader.Builder(context)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .memoryCache(memoryCache)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .diskCache(diskCache)
                    // Coil's default is Dispatchers.IO itself: a library full of slow image downloads took all
                    // 64 of its threads, and every other IO call in the app waited behind them.
                    .dispatcher(Dispatchers.IO.limitedParallelism(IMAGE_LOAD_PARALLELISM))
                    .components {
                        // serve cached images when device has no internet
                        add(Interceptor { chain ->
                            val request = if (!NetworkMonitor.hasInternet.value) {
                                chain.request.newBuilder()
                                    .networkCachePolicy(CachePolicy.DISABLED)
                                    .build()
                            } else {
                                chain.request
                            }
                            chain.proceed(request)
                        })
                        add(IconDecoder.Factory())
                        add(AnimatedPngDecoder.Factory())
                    }
                    .build()
                    .also { appImageLoader = it }
            }

            val snackbarController = remember { SnackbarHostController() }
            CompositionLocalProvider(
                LocalCoilImageLoader provides imageLoader,
                LocalSnackbarHostController provides snackbarController,
            ) {
                PluviaMain()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent, isNewIntent = true)
    }

    private fun handleLaunchIntent(intent: Intent, isNewIntent: Boolean = false) {
        // recents re-delivers the same intent with this flag — don't re-launch
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
            Timber.d("[IntentLaunch]: Ignoring intent re-delivered from recents")
            return
        }
        if (intent.action == Intent.ACTION_VIEW &&
            intent.data?.scheme.equals("gamenative", ignoreCase = true) &&
            intent.data?.host.equals("discord-linked", ignoreCase = true)
        ) {
            val token = intent.data?.getQueryParameter("token").orEmpty()
            val state = intent.data?.getQueryParameter("state").orEmpty()
            // Do not retain the token-bearing link as the Activity's launch intent.
            setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            val expectedNonce = PrefManager.discordOauthNonce
            if (token.isNotEmpty() && expectedNonce.isNotEmpty() && state == expectedNonce) {
                PrefManager.discordOauthNonce = ""
                PrefManager.discordRelayToken = token
                PrefManager.discordLinkedName = intent.data?.getQueryParameter("name").orEmpty()
                PrefManager.discordMergePending = true
                trackAiDebug("ai_debug_discord_linked")
                SnackbarManager.show(getString(R.string.debug_report_discord_linked))
            } else if (token.isNotEmpty()) {
                Timber.w("[IntentLaunch]: Rejecting discord-linked token with mismatched state")
            }
            return
        }
        if (intent.action == Intent.ACTION_VIEW &&
            intent.data?.scheme.equals("gamenative", ignoreCase = true) &&
            intent.data?.host.equals("membership", ignoreCase = true)
        ) {
            setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            trackMembershipPrompt("membership_prompt_clicked", "link")
            Membership.plansRequested.value = true
            return
        }
        if (intent.action == ACTION_OPEN_SUPPORT) {
            val conversationId = intent.getStringExtra(EXTRA_SUPPORT_CONVERSATION)
            setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            if (!conversationId.isNullOrEmpty()) SupportSession.pendingConversationId.value = conversationId
            return
        }
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme.equals("nxm", ignoreCase = true)) {
            val rawNxmUrl = intent.dataString.orEmpty()
            // Do not retain a signed NXM grant as the Activity's launch intent. Android can
            // otherwise replay it after a configuration change or process recreation.
            setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            lifecycleScope.launch {
                withContext(NonCancellable) {
                    nxmIntentMutex.withLock { handleNxmIntent(rawNxmUrl) }
                }
            }
            return
        }
        Timber.d("[IntentLaunch]: handleLaunchIntent called with action=${intent.action}, isNewIntent=$isNewIntent")
        try {
            val launchRequest = IntentLaunchManager.parseLaunchIntent(intent, applicationContext)
            if (launchRequest != null) {
                Timber.d("[IntentLaunch]: Received external launch intent for app ${launchRequest.appId}")

                if (isNewIntent) {
                    // supersedes any stale pending request
                    consumePendingLaunchRequest()
                    // UI is already up — emit directly, ViewModel listener exists
                    Timber.d("[IntentLaunch]: Emitting ExternalGameLaunch event for app ${launchRequest.appId}")
                    launchRequest.containerConfig?.let { config ->
                        IntentLaunchManager.applyTemporaryConfigOverride(this, launchRequest.appId, config)
                    }
                    lifecycleScope.launch {
                        PluviaApp.events.emit(AndroidEvent.ExternalGameLaunch(launchRequest.appId, launchRequest.execArgs))
                    }
                } else {
                    // cold start — store as pending, PluviaMain consumes when UI is ready
                    setPendingLaunchRequest(launchRequest)
                    Timber.d("[IntentLaunch]: Stored pending launch request for app ${launchRequest.appId}")
                }
            } else if (intent.action == "${BuildConfig.APPLICATION_ID}.LAUNCH_GAME") {
                // intent matched our action but failed to parse — tell the user
                wasLaunchedViaExternalIntent = false
                Timber.w("[IntentLaunch]: parseLaunchIntent returned null for LAUNCH_GAME intent")
                SnackbarManager.show(getString(R.string.intent_launch_failed))
            }
        } catch (e: Exception) {
            Timber.e(e, "[IntentLaunch]: Failed to handle launch intent")
        }
    }

    private suspend fun handleNxmIntent(rawNxmUrl: String) {
        if (!NexusIntegrationStatus.ONLINE_ACCESS_AVAILABLE) {
            Timber.i("[NexusDownload]: Ignoring NXM callback while online Nexus access is disabled")
            SnackbarManager.show(getString(R.string.nexus_integration_temporarily_unavailable))
            return
        }
        if (!NexusAuthManager.hasStoredSession()) {
            // A signed NXM grant is short lived and account-bound. Do not restore or consume
            // it while disconnected: the user must reconnect and request a fresh grant.
            Timber.i("[NexusDownload]: Ignoring NXM callback while the Nexus account is disconnected")
            SnackbarManager.show(getString(R.string.nexus_oauth_sign_in_required))
            return
        }
        val restoredDownloads = withContext(Dispatchers.IO) {
            NexusPendingDownloadStore.restore(this@MainActivity)
        }
        restoredDownloads.forEach { NexusDownloadLinkInbox.expect(it) }
        when (val submission = NexusDownloadLinkInbox.submitIntent(rawNxmUrl)) {
            is NexusNxmSubmission.Expected -> {
                BaseAppScreen.requestManageMods(submission.appId)
                withContext(Dispatchers.IO) {
                    NexusPendingDownloadStore.removeMatching(this@MainActivity, submission.reference)
                }
                Timber.i(
                    "[NexusDownload]: Received expected NXM callback for %s/%d/%s",
                    submission.reference.gameDomain,
                    submission.reference.modId,
                    submission.reference.fileId,
                )
                SnackbarManager.show(getString(R.string.nexus_nxm_callback_received))
            }
            is NexusNxmSubmission.BrowserFirst -> {
                Timber.i(
                    "[NexusDownload]: Routed browser-first NXM callback for %s/%d/%s",
                    submission.reference.gameDomain,
                    submission.reference.modId,
                    submission.reference.fileId,
                )
            }
            NexusNxmSubmission.Expired -> {
                Timber.i("[NexusDownload]: Ignoring expired NXM callback")
                SnackbarManager.show(getString(R.string.nexus_authorization_expired))
            }
            NexusNxmSubmission.NoActiveTarget -> {
                Timber.i("[NexusDownload]: Browser-first NXM callback has no active target")
                SnackbarManager.show(getString(R.string.nexus_nxm_no_active_target))
            }
            NexusNxmSubmission.AmbiguousTarget -> {
                Timber.w("[NexusDownload]: Browser-first NXM callback has multiple active targets")
                SnackbarManager.show(getString(R.string.nexus_nxm_ambiguous_target))
            }
            NexusNxmSubmission.DeliveryFailed -> {
                Timber.w("[NexusDownload]: Could not deliver NXM callback to the active target")
                SnackbarManager.show(getString(R.string.download_failed_try_again))
            }
            NexusNxmSubmission.Replayed,
            NexusNxmSubmission.Malformed,
            -> {
                Timber.w("[NexusDownload]: Ignoring malformed, unsigned, or replayed NXM callback")
                SnackbarManager.show(getString(R.string.nexus_invalid_nxm_callback))
            }
        }
    }

    override fun onDestroy() {
        // emit before super so Compose DisposableEffects (which unregister
        // listeners during super.onDestroy's lifecycle transition) still fire
        if (!isChangingConfigurations) {
            PluviaApp.events.emit(AndroidEvent.ActivityDestroyed)

            // if exit() didn't run (listener already unregistered, race, etc.)
            // force-clear so the app isn't stuck on next launch
            if (SteamService.keepAlive) {
                Timber.w("onDestroy: keepAlive still set after ActivityDestroyed — forcing cleanup")
                PluviaApp.shutdownEnvironment()
            }
        }

        super.onDestroy()

        controllerInputManager?.unregisterInputDeviceListener(controllerDeviceListener)
        controllerInputManager = null

        PluviaApp.events.off<AndroidEvent.SetSystemUIVisibility, Unit>(onSetSystemUi)
        PluviaApp.events.off<AndroidEvent.StartOrientator, Unit>(onStartOrientator)
        PluviaApp.events.off<AndroidEvent.RotateLauncherOrientation, Unit>(onRotateLauncherOrientation)
        PluviaApp.events.off<AndroidEvent.SetAllowedOrientation, Unit>(onSetAllowedOrientation)
        PluviaApp.events.off<AndroidEvent.EndProcess, Unit>(onEndProcess)

        Timber.d(
            "onDestroy - Index: %d, Connected: %b, Logged-In: %b, Changing-Config: %b",
            index,
            SteamService.isConnected,
            SteamService.isLoggedIn,
            isChangingConfigurations,
        )

        if (SteamService.isConnected && !SteamService.isLoggedIn && !isChangingConfigurations && !SteamService.keepAlive &&
            !PendingSaveUploads.has(GameSource.STEAM)
        ) {
            Timber.i("Stopping Steam Service")
            SteamService.stop()
        }

        // A download or sync outlives the activity, as it does when the task is removed.
        if (GOGService.isRunning && !isChangingConfigurations && !GOGService.hasActiveOperations()) {
            Timber.i("Stopping GOG Service")
            GOGService.stop()
        }

        if (EpicService.isRunning && !isChangingConfigurations && !EpicService.hasActiveOperations()) {
            Timber.i("Stopping EpicService - app destroyed")
            EpicService.stop()
        }
    }

    private fun hasReadyGameLifecycleState(action: String): Boolean {
        if (!SteamService.keepAlive) return false
        if (!PluviaApp.hasValidSuspendPolicyState()) {
            Timber.d("Skipping game %s because suspend policy state is not initialized", action)
            return false
        }
        if (PluviaApp.xEnvironment == null && PluviaApp.activeWebView == null) {
            Timber.d("Skipping game %s because xEnvironment is not ready", action)
            return false
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        PowerManager.resume()
        PluviaApp.isActivityInForeground = true

        lifecycleScope.launch { app.gamenative.launch.LaunchReadiness.refresh() }
        // Re-apply immersive mode to ensure fullscreen persists
        if (!desiredSystemUiVisible) {
            applyImmersiveMode()
        }

        // disable auto-stop when returning to foreground
        SteamService.autoStopWhenIdle = false

        // Resume game according to the active suspend policy.
        if (hasReadyGameLifecycleState("resume")) {
            when {
                PluviaApp.isNeverSuspendMode() -> {
                    Timber.d("Game resume skipped due to suspend policy=never")
                }
                PluviaApp.isOverlayPaused -> {
                    if (PluviaApp.isBootingSplashShowing) {
                        // The Resume overlay sits under the booting splash, so the user could
                        // never press it; nothing is being played yet, so just carry on booting.
                        PluviaApp.xEnvironment?.onResume()
                        PluviaApp.isOverlayPaused = false
                        Timber.d("Game resumed automatically: still booting behind the splash")
                    } else if (PluviaApp.isManualSuspendMode()) {
                        Timber.d("Game remains suspended until user presses Resume")
                    }
                }
                else -> {
                    PluviaApp.xEnvironment?.onResume()
                    // RESUME_MEDIA_JS needs live JS, so it MUST follow webView.onResume().
                    PluviaApp.activeWebView?.let { webView ->
                        runCatching { webView.onResume() }.onFailure { Timber.w(it, "webView.onResume failed") }
                        webView.evaluateJavascript(RESUME_MEDIA_JS, null)
                        SteamService.onGameProcessesResumed()
                    }
                    Timber.d("Game resumed")
                }
            }
        }

        // Restart GOG service if it went down
        if (GOGService.hasStoredCredentials(this) && !GOGService.isRunning) {
            Timber.i("GOG service was down on resume - restarting")
            GOGService.start(this)
        }

        // Restart EpicService if it went down and user is authenticated
        if (EpicService.hasStoredCredentials(this) &&
            !EpicService.isRunning) {
            Timber.i("EpicService was down on resume - restarting")
            EpicService.start(this)
        }

        if (PrefManager.usageAnalyticsEnabled) {
            PostHog.capture(event = "app_foregrounded")
        }
    }

    override fun onPause() {
        if (PluviaApp.isImmersiveActivityResumed) {
            Timber.d("Launcher paused behind the immersive activity; game stays in the foreground")
            super.onPause()
            return
        }
        PowerManager.pause()
        PluviaApp.isActivityInForeground = false
        if (hasReadyGameLifecycleState("pause")) {
            when {
                PluviaApp.isNeverSuspendMode() -> {
                    Timber.d("Game pause skipped due to suspend policy=never")
                }
                else -> {
                    PluviaApp.xEnvironment?.onPause()
                    // suspend audio BEFORE freezing the renderer: webView.onPause() doesn't stop AudioContext/<audio>,
                    // and once frozen evaluateJavascript can't run, so BGM would keep playing with the display off.
                    PluviaApp.activeWebView?.let { webView ->
                        webView.evaluateJavascript(PAUSE_MEDIA_JS, null)
                        runCatching { webView.onPause() }.onFailure { Timber.w(it, "webView.onPause failed") }
                        SteamService.onGameProcessesSuspended()
                    }
                    if (PluviaApp.isManualSuspendMode()) {
                        PluviaApp.isOverlayPaused = true
                        Timber.d("Game paused due to app backgrounded (manual resume required)")
                    } else {
                        Timber.d("Game paused due to app backgrounded")
                    }
                }
            }
        }
        if (PrefManager.usageAnalyticsEnabled) {
            PostHog.capture(event = "app_backgrounded")
        }
        super.onPause()
    }

    // Add cleanup when app is backgrounded
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // TRIM_MEMORY_UI_HIDDEN fires when the app's UI goes fully hidden; the higher
        // levels fire under system memory pressure. In all these cases free the
        // cover-art cache so the running game has more headroom.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            releaseImageCaches()
        }
    }

    override fun onStop() {
        super.onStop()
        orientationSensorListener?.disable()
        orientationSensorListener = null
        // enable auto-stop behavior if backgrounded
        SteamService.autoStopWhenIdle = true

        // Library UI is no longer visible (e.g. a game is now in the foreground) —
        // drop the cover-art bitmap cache so its GPU memory is reclaimed for the game.
        // Not on a config change (rotation), where we want to keep it warm.
        if (!isChangingConfigurations && hasReadyGameLifecycleState("stop")) {
            releaseImageCaches()
        }

        Timber.d(
            "onStop - Index: %d, Connected: %b, Logged-In: %b, Changing-Config: %b, Keep Alive: %b, Is Importing: %b",
            index,
            SteamService.isConnected,
            SteamService.isLoggedIn,
            isChangingConfigurations,
            SteamService.keepAlive,
            SteamService.isImporting,
        )
        // stop SteamService only if no downloads or sync are in progress
        if (!isChangingConfigurations &&
            SteamService.isConnected &&
            !SteamService.hasActiveOperations() &&
            !SteamService.isLoginInProgress &&
            !SteamService.keepAlive &&
            !SteamService.isImporting
        ) {
            Timber.i("Stopping SteamService - no active operations")
            SteamService.stop()
        }

        // Stop GOGService if running and no downloads in progress
        if (GOGService.isRunning && !isChangingConfigurations) {
            if(!GOGService.hasActiveOperations()) {
                Timber.i("Stopping GOG Service - no active operations")
                GOGService.stop()
            }
        }

        // Stop EpicService if running, unless there are active downloads or sync operations
        if (EpicService.isRunning && !isChangingConfigurations) {
            if (!EpicService.hasActiveOperations()) {
                Timber.i("Stopping EpicService - no active operations")
                EpicService.stop()
            } else {
                Timber.d("EpicService kept running - has active operations")
            }
        }
    }

    // override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
    //     // Log.d("MainActivity$index", "onKeyDown($keyCode):\n$event")
    //     if (keyCode == KeyEvent.KEYCODE_BACK) {
    //         PluviaApp.events.emit(AndroidEvent.BackPressed)
    //         return true
    //     }
    //     return super.onKeyDown(keyCode, event)
    // }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Log.d("MainActivity$index", "dispatchKeyEvent(${event.keyCode}):\n$event")
        LastInput.onKey(event)

        var eventDispatched = PluviaApp.events.emit(AndroidEvent.KeyEvent(event)) { keyEvent ->
            keyEvent.any { it }
        } == true

        // TODO: Temp'd removed this.
        //  Idealy, compose handles back presses automaticially in which we can override it in certain composables.
        //  Since LibraryScreen uses its own navigation system, this will need to be re-worked accordingly.
        if (!eventDispatched) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && SteamService.keepAlive) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    PluviaApp.events.emit(AndroidEvent.BackPressed)
                    eventDispatched = true
                } else if (BuildConfig.MODERN_ANDROID && event.action == KeyEvent.ACTION_UP) {
                    // Modern only: swallow BACK UP so super.dispatchKeyEvent doesn't
                    // forward it to OnBackPressedDispatcher, which would double-fire
                    // XServerScreen's BackHandler and immediately dismiss the quick
                    // menu the DOWN event just opened.
                    // Legacy must NOT swallow UP — master relies on UP falling through
                    // so any KeyEvent consumers (controller code, etc.) see it.
                    eventDispatched = true
                }
            }
        }

        return if (!eventDispatched) super.dispatchKeyEvent(event) else true
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent?): Boolean {
        // Log.d("MainActivity$index", "dispatchGenericMotionEvent(${ev?.deviceId}:${ev?.device?.name}):\n$ev")
        ev?.let(LastInput::onMotion)

        val eventDispatched = PluviaApp.events.emit(AndroidEvent.MotionEvent(ev)) { event ->
            event.any { it }
        } == true

        return if (!eventDispatched) super.dispatchGenericMotionEvent(ev) else true
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        ev?.let(LastInput::onMotion)
        return super.dispatchTouchEvent(ev)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Log.d("MainActivity", "Requested orientation: $requestedOrientation => ${Orientation.fromActivityInfoValue(requestedOrientation)}")
    }

    private fun startOrientator() {
        // Log.d("MainActivity$index", "Orientator starting up")

        // create and register the orientation listener
        orientationSensorListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                currentOrientationChangeValue = if (orientation != ORIENTATION_UNKNOWN) {
                    orientation
                } else {
                    currentOrientationChangeValue
                }
                setOrientationTo(currentOrientationChangeValue, availableOrientations)
            }
        }

        // enable if possible
        orientationSensorListener?.takeIf { it.canDetectOrientation() }?.enable()
    }

    /**
     * Apply immersive mode for a full-screen experience.
     * Must be called in multiple lifecycle methods to ensure bars stay hidden.
     */
    private fun applyImmersiveMode() {
        if (desiredSystemUiVisible) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(true)
                window.insetsController?.show(
                    android.view.WindowInsets.Type.statusBars() or
                        android.view.WindowInsets.Type.navigationBars(),
                )
            } else {
                @Suppress("DEPRECATION")
                run {
                    window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                }
            }
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Use WindowInsetsController for Android 11+
            window.setDecorFitsSystemWindows(false) // TODO: look into the proper way of doing this
            window.insetsController?.let { controller ->
                controller.hide(
                    android.view.WindowInsets.Type.statusBars() or
                        android.view.WindowInsets.Type.navigationBars(),
                )
                // Allow transient bars to appear on swipe from edge
                controller.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            // Legacy approach for older Android versions
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                    or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Re-apply immersive mode when window gains focus to ensure bars stay hidden
        if (hasFocus && !desiredSystemUiVisible) {
            applyImmersiveMode()
        }
    }

    private fun setOrientationTo(orientation: Int, conformTo: EnumSet<Orientation>) {
        if (isHeadset(this)) {
            if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            return
        }
        // Log.d("MainActivity$index", "Setting orientation to conform")

        // The launcher owns the screen only while the last orientation request was its own
        // auto set. Games request a concrete set, including portrait-mode containers and the
        // request MainViewModel sends at launch time, before the container exists - so gating on
        // "no container running" would swallow those during setup.
        if (LauncherOrientation.isAuto(conformTo)) {
            val target = LauncherOrientation.launcherTarget()
            if (requestedOrientation != target) {
                requestedOrientation = target
            }
            return
        }

        // reverse direction of orientation
        val adjustedOrientation = 360 - orientation

        // if our available orientations are empty then assume unspecified
        val orientations = conformTo.ifEmpty { EnumSet.of(Orientation.UNSPECIFIED) }

        var inRange = orientations
            .filter { it.angleRanges.any { it.contains(adjustedOrientation) } }
            .toTypedArray()

        if (inRange.isEmpty()) {
            // none of the available orientations conform to the reported orientation
            // so set it to the original orientations in preparation for finding the
            // nearest conforming orientation
            inRange = orientations.toTypedArray()
        }

        // find the nearest orientation to the reported
        val distances = orientations.map {
            it to it.angleRanges.minOf { angleRange ->
                angleRange.minOf { angle ->
                    // since 0 can be represented as 360 and vice versa
                    if (adjustedOrientation == 0 || adjustedOrientation == 360) {
                        minOf(abs(angle), abs(angle - 360))
                    } else {
                        abs(angle - adjustedOrientation)
                    }
                }
            }
        }

        val nearest = distances.minBy { it.second }

        val current = requestedOrientation
        // set the requested orientation to the nearest if it is not already as long as it is nearer than what is currently set
        val currentOrientationDist = distances
            .firstOrNull { it.first.activityInfoValue == current }
            ?.second
            ?: Int.MAX_VALUE

        if (current != nearest.first.activityInfoValue && currentOrientationDist > nearest.second) {
            Timber.d(
                "$adjustedOrientation => currentOrientation(" +
                    "${Orientation.fromActivityInfoValue(current)}) " +
                    "!= nearestOrientation(${nearest.first}) && " +
                    "currentDistance($currentOrientationDist) > nearestDistance(${nearest.second})",
            )

            requestedOrientation = nearest.first.activityInfoValue
        }
    }
}
