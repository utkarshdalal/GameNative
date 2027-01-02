package app.gamenative.ui.screen.xserver

import app.gamenative.service.store.StoreGames
import app.gamenative.service.store.StoreLaunch
import android.app.Activity
import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.OnLayoutChangeListener
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.view.InputDevice
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import app.gamenative.audio.GameNativeAudio
import app.gamenative.BuildConfig
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.gamenative.MainActivity
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.gamenative.R
import app.gamenative.runtime.requireWineRuntime
import app.gamenative.optimize.OptimizeCards
import app.gamenative.optimize.OptimizeController
import app.gamenative.shadercache.FossilizeManager
import app.gamenative.ui.theme.ThemedAlertDialog
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.ui.util.applyScreenEffectsConfig
import app.gamenative.ui.util.loadScreenEffectsConfig
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.display.GamescopeInputSink
import app.gamenative.display.GamescopePayload
import app.gamenative.neuralscale.NeuralScaleNpu
import app.gamenative.neuralscale.NeuralScalePayload
import app.gamenative.neuralscale.NeuralscaleSettings
import app.gamenative.SteamBootstrap
import app.gamenative.data.GameSource
import app.gamenative.data.GyroSettings
import app.gamenative.gamefixes.GameFixesRegistry
import app.gamenative.gamefixes.GameInputCompatibility
import app.gamenative.inputcontrols.ControlProfileService
import app.gamenative.data.LaunchInfo
import app.gamenative.filedetect.GameFileDetection
import app.gamenative.data.LibraryItem
import app.gamenative.data.ShooterModeConfig
import app.gamenative.data.SteamApp
import app.gamenative.display.GameNativeDrm
import app.gamenative.display.GamescopeCommandQueue
import app.gamenative.display.GamescopeServerComponent
import app.gamenative.display.GamescopeSettings
import app.gamenative.events.AndroidEvent
import app.gamenative.events.SteamEvent
import app.gamenative.ui.enums.Orientation
import java.util.EnumSet
import app.gamenative.externaldisplay.ExternalDisplayInputController
import app.gamenative.externaldisplay.ExternalDisplaySwapController
import app.gamenative.externaldisplay.SwapInputOverlayView
import app.gamenative.powercontrol.ContainerAffinity
import app.gamenative.powercontrol.PowerManager
import app.gamenative.powercontrol.metrics.SessionPerfSampler
import app.gamenative.service.AchievementWatcher
import app.gamenative.service.GameKeyboardRequestWatcher
import app.gamenative.service.SteamHostAchievementPoller
import app.gamenative.service.SteamService
import app.gamenative.service.ea.EaLaunchSupport
import app.gamenative.service.epic.EpicConstants
import app.gamenative.service.epic.EpicInstallState
import app.gamenative.service.rockstar.RockstarHelperDeployment
import app.gamenative.service.rockstar.RockstarLaunchSupport
import app.gamenative.service.ubisoft.UbisoftHelperDeployment
import app.gamenative.service.ubisoft.UbisoftLaunchSupport
import app.gamenative.service.epic.EpicOverlayManager
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.service.gog.GogGalaxyService
import app.gamenative.ui.component.LsfgQuickMenuState
import app.gamenative.ui.component.PerformanceQuickMenuState
import app.gamenative.ui.component.QuickMenu
import app.gamenative.ui.component.QuickMenuAction
import app.gamenative.ui.component.SteamInviteState
import app.gamenative.ui.component.dialog.MessageDialog
import app.gamenative.ui.component.dialog.ScConfigManagerDialog
import app.gamenative.ui.component.dialog.ScOverlayEditorDialog
import app.gamenative.ui.component.dialog.ScOverlayTarget
import app.gamenative.ui.component.dialog.SteamControllerBindingEditorDialog
import app.gamenative.ui.component.parseBooleanExtra
import app.gamenative.utils.BootProgress
import app.gamenative.ui.component.parsePositiveFpsLimit
import app.gamenative.ui.data.PerformanceHudConfig
import app.gamenative.ui.data.XServerState
import app.gamenative.ui.widget.PerformanceHudView
import app.gamenative.utils.AssetUtils
import app.gamenative.utils.AppExitRecorder
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.downloader.CoreDriverDownloader
import app.gamenative.utils.protonFixes.CommonControlsV6
import app.gamenative.utils.CustomGameScanner
import app.gamenative.utils.DebugReportUtils
import app.gamenative.utils.GameSessionId
import app.gamenative.utils.GuestOutputTail
import app.gamenative.utils.DebugRunParams
import app.gamenative.utils.DebugRunParamsHolder
import app.gamenative.utils.DotNetCoreDetector
import app.gamenative.utils.DxWrapperSelection
import app.gamenative.utils.ExecutableSelectionUtils
import app.gamenative.utils.FexCodeCaches
import app.gamenative.utils.FexCodeMaps
import app.gamenative.utils.FexCodePages
import app.gamenative.utils.LsfgQuickMenuHelper
import app.gamenative.utils.LsfgVkManager
import app.gamenative.utils.ManifestComponentHelper
import app.gamenative.utils.ManifestContentTypes
import app.gamenative.utils.ManifestRepository
import app.gamenative.utils.PeVersionReader
import app.gamenative.utils.ModDllOverrides
import app.gamenative.utils.WindowActivity
import app.gamenative.utils.PerfSampler
import app.gamenative.utils.GameCompatibilityService
import app.gamenative.utils.SessionReport
import app.gamenative.utils.launchdependencies.BionicSteamAssetsDependency
import app.gamenative.utils.downloader.DXWrapperDownloader
import app.gamenative.utils.downloader.GraphicsDriverDownloader
import app.gamenative.utils.PreInstallSteps
import app.gamenative.utils.SteamHostAuth
import app.gamenative.utils.SteamInstallScriptRegistry
import app.gamenative.utils.RedistComponents
import app.gamenative.utils.RedistInstallerExtractor
import app.gamenative.utils.WinComponentInstall
import app.gamenative.utils.BrightnessManager
import app.gamenative.utils.SteamTokenLogin
import app.gamenative.enums.Marker
import app.gamenative.utils.MarkerUtils
import app.gamenative.utils.OpenALRedist
import app.gamenative.utils.OptimizeState
import app.gamenative.utils.PhysXLayout
import app.gamenative.utils.SteamUtils
import app.gamenative.utils.VcSideBySide
import app.gamenative.utils.WineComputerName
import app.gamenative.utils.WineMono
import app.gamenative.utils.WineMsiCache
import app.gamenative.utils.downloader.WinComponentDownloader
import app.gamenative.utils.WineProcessSnapshotHelper
import com.posthog.PostHog
import com.winlator.alsaserver.ALSAClient
import com.winlator.container.Container
import com.winlator.container.ContainerFiles
import com.winlator.container.ContainerManager
import com.winlator.container.ContainerOverlayMigrator
import com.winlator.contents.AdrenotoolsManager
import com.winlator.contents.ContentProfile
import com.winlator.contents.ContentsManager
import com.winlator.core.AppUtils
import com.winlator.core.Callback
import com.winlator.core.DXVKHelper
import com.winlator.core.DefaultVersion
import com.winlator.core.FileUtils
import com.winlator.core.GPUHelper
import com.winlator.core.GPUInformation
import com.winlator.core.KeyValueSet
import com.winlator.core.OnExtractFileListener
import com.winlator.core.ProcessHelper
import com.winlator.core.SharedComponents
import com.winlator.core.TarCompressorUtils
import com.winlator.core.Win32AppWorkarounds
import com.winlator.core.WineInfo
import com.winlator.core.WineRegistryEditor
import com.winlator.core.WineStartMenuCreator
import com.winlator.core.WineThemeManager
import com.winlator.core.WineUtils
import com.winlator.core.envvars.EnvVarRedaction
import com.winlator.core.envvars.EnvVars
import com.winlator.fexcore.FEXCoreManager
import com.winlator.fexcore.FEXCorePreset
import com.winlator.inputcontrols.ControllerManager
import com.winlator.inputcontrols.ControlsProfile
import com.winlator.inputcontrols.ExternalController
import com.winlator.inputcontrols.InputControlsManager
import com.winlator.inputcontrols.TouchMouse
import com.winlator.widget.FrameRating
import com.winlator.widget.InputControlsView
import com.winlator.widget.TouchpadView
import com.winlator.renderer.ASurfaceRenderer
import com.winlator.renderer.AHBImage
import com.winlator.renderer.GLRenderer
import com.winlator.renderer.VulkanRenderer
import com.winlator.widget.XServerRendererView
import com.winlator.widget.XServerView
import com.winlator.widget.XServerViewGL
import com.winlator.winhandler.WinHandler
import com.winlator.winhandler.WinHandler.PreferredInputApi
import com.winlator.winhandler.OnGetProcessInfoListener
import com.winlator.winhandler.ProcessInfo
import com.winlator.xconnector.UnixSocketConfig
import com.winlator.xenvironment.ImageFs
import com.winlator.xenvironment.ImageFsInstaller
import com.winlator.xenvironment.XEnvironment
import com.winlator.xenvironment.components.ALSAServerComponent
import com.winlator.xenvironment.components.BionicProgramLauncherComponent
import com.winlator.xenvironment.components.GlibcProgramLauncherComponent
import com.winlator.xenvironment.components.GuestProgramLauncherComponent
import com.winlator.xenvironment.components.LinuxFexHybrid
import com.winlator.xenvironment.components.NetworkInfoUpdateComponent
import com.winlator.xenvironment.components.MicrophoneComponent
import com.winlator.xenvironment.components.PulseAudioComponent
import com.winlator.xenvironment.components.SteamClientComponent
import com.winlator.xenvironment.components.SysVSharedMemoryComponent
import com.winlator.xenvironment.components.VirGLRendererComponent
import com.winlator.xenvironment.components.VortekRendererComponent
import com.winlator.xenvironment.components.WineRequestComponent
import com.winlator.xenvironment.components.XServerComponent
import com.winlator.xserver.Keyboard
import com.winlator.xserver.Property
import com.winlator.xserver.ScreenInfo
import com.winlator.xserver.ShmFramePacer
import com.winlator.xserver.Window
import com.winlator.xserver.WindowManager
import com.winlator.xserver.XServer
import com.winlator.xserver.extensions.PresentExtension
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import android.system.Os
import android.system.ErrnoException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Arrays
import java.util.Locale
import kotlin.math.ceil
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.name
import kotlin.math.roundToInt
import kotlin.text.lowercase
import com.winlator.PrefManager as WinlatorPrefManager

// Always re-extract drivers and DXVK on every launch to handle cases of container corruption
// where games randomly stop working. Set to false once corruption issues are resolved.
private const val ALWAYS_REEXTRACT = true
private const val LAYER_SEPARATOR = "+"

// Guard to prevent duplicate game_exited events when multiple exit triggers fire simultaneously
private val isExiting = AtomicBoolean(false)

// Bumped per launch so a previous session's leftover processes can't end the current one.
private val guestSession = AtomicInteger(0)

// The current launch's cancel flag, set by exit(). Each launch has its own, so a new screen can't clear an older launch's.
@Volatile
private var launchCancelled = AtomicBoolean(false)
private val windowActivity = WindowActivity()

private const val EXIT_PROCESS_TIMEOUT_MS = 30_000L
private const val EXIT_PROCESS_POLL_INTERVAL_MS = 1_000L
private const val EXIT_PROCESS_RESPONSE_TIMEOUT_MS = 2_000L
private const val QUICK_MENU_PROCESS_POLL_INTERVAL_MS = 2_000L
private const val DEFAULT_FPS_LIMITER_MAX_HZ = 60
private const val DEFAULT_FPS_LIMITER_TARGET_HZ = 60
private const val FPS_LIMITER_MAX_MULTIPLIER = 2
private const val FPS_LIMITER_ENABLED_EXTRA = "fpsLimiterEnabled"
private const val FPS_LIMITER_TARGET_EXTRA = "fpsLimiterTarget"
internal const val PHYSICAL_CONTROLLER_DIALOG_NONE = 0
private const val PHYSICAL_CONTROLLER_DIALOG_BINDINGS = 1
private const val PHYSICAL_CONTROLLER_DIALOG_SETTINGS = 2

private fun initialFpsLimiterEnabled(container: Container): Boolean =
    parseBooleanExtra(container.getExtra(FPS_LIMITER_ENABLED_EXTRA)) ?: true

private fun initialFpsLimiterTarget(container: Container): Int =
    parsePositiveFpsLimit(container.getExtra(FPS_LIMITER_TARGET_EXTRA))
        ?: DEFAULT_FPS_LIMITER_TARGET_HZ

/**
 * The panel's refresh rate in Hz: the mode the display is in now, not the fastest it
 * supports. The gndrm daemon measures the panel's latch grid against this period and the
 * FPS limiter's ceiling is derived from it, so a panel a user holds at 60 Hz counts as 60
 * even when it can do 120; a mode change mid-session is reported again by the display
 * listener below.
 */
internal fun detectRefreshRateHz(context: Context, attachedView: View?): Int {
    val display = attachedView?.display
        ?: context.display
        ?: ContextCompat.getSystemService(context, DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    return display?.refreshRate
        ?.takeIf { it.isFinite() && it > 0f }
        ?.roundToInt()
        ?.coerceAtLeast(5)
        ?: DEFAULT_FPS_LIMITER_MAX_HZ
}


/** Re-reports the panel's active refresh rate to the daemon while a session runs. */
private var panelRefreshListener: Pair<DisplayManager, DisplayManager.DisplayListener>? = null

/**
 * Drops the panel-refresh listener. Both session-end paths call this — `exit()` for a finished
 * session and the view's `onRelease` for one disposed without it — so it has to tolerate a
 * second call and a listener another path has already dropped.
 */
private fun releasePanelRefreshListener() {
    panelRefreshListener?.let { (displayManager, listener) ->
        displayManager.unregisterDisplayListener(listener)
        panelRefreshListener = null
    }
}

private data class XServerViewReleaseBinding(
    val xServerView: XServerRendererView,
    val windowModificationListener: WindowManager.OnWindowModificationListener,
    var gameHost: FrameLayout? = null,
    var gameHostLayoutListener: OnLayoutChangeListener? = null,
    val screenWidth: Int,
)

private data class ControllerSlotUiState(
    val slotIndex: Int,
    val enabled: Boolean,
    val status: String,
    val controllerName: String,
    val deviceId: String,
    val androidInputSource: String,
    val guestInputMethod: String,
)

private data class ConnectedControllerUiState(
    val name: String,
    val deviceId: String,
    val slotLabel: String,
    val androidInputSource: String,
)

private data class ControllerStatusSnapshot(
    val slots: List<ControllerSlotUiState>,
    val connectedControllers: List<ConnectedControllerUiState>,
    val guestApi: String,
)

private val CORE_WINE_PROCESSES = setOf(
    "wineserver",
    "services",
    "start",
    "winhandler",
    "tabtip",
    "explorer",
    "winedevice",
    "svchost",
)

private fun normalizeProcessName(name: String): String {
    val trimmed = name.trim().trim('"')
    val base = trimmed.substringAfterLast('/').substringAfterLast('\\')
    val lower = base.lowercase(Locale.getDefault())
    return if (lower.endsWith(".exe")) lower.removeSuffix(".exe") else lower
}

internal fun parseScreenSize(screenSize: String): Pair<Int, Int>? {
    val parts = screenSize.lowercase(Locale.getDefault()).split("x")
    if (parts.size != 2) return null
    val width = parts[0].trim().toIntOrNull() ?: return null
    val height = parts[1].trim().toIntOrNull() ?: return null
    if (width <= 0 || height <= 0) return null
    return width to height
}

/** Pixels a landscape session is lifted by when the soft keyboard is up: just enough for the last touched point (in the view's own coordinates) to clear the keyboard, never more than the keyboard's height; portrait layouts keep their own arrangement. */
internal fun landscapeImeShift(isPortrait: Boolean, imeBottom: Int, touchY: Int, viewHeight: Int): Int {
    if (isPortrait || imeBottom <= 0) return 0
    return (touchY - (viewHeight - imeBottom)).coerceIn(0, imeBottom)
}

internal fun portraitGameHostHeight(
    isPortrait: Boolean,
    screenWidth: Int,
    availableHeight: Int,
    screenSize: String,
): Int {
    if (!isPortrait) return ViewGroup.LayoutParams.MATCH_PARENT
    val (renderWidth, renderHeight) = parseScreenSize(screenSize) ?: return ViewGroup.LayoutParams.MATCH_PARENT
    val aspectHeight = ceil(screenWidth * (renderHeight.toFloat() / renderWidth.toFloat())).toInt()
    return if (availableHeight > 0) minOf(aspectHeight, availableHeight) else aspectHeight
}

internal fun portraitCutoutTopInset(belowCutout: Boolean, cutoutTop: Int, hostTopInWindow: Int): Int {
    if (!belowCutout) return 0
    return (cutoutTop - hostTopInWindow).coerceAtLeast(0)
}

private fun portraitCutoutTopInset(host: View, belowCutout: Boolean): Int {
    if (!belowCutout) return 0
    val cutoutTop = ViewCompat.getRootWindowInsets(host)
        ?.getInsets(WindowInsetsCompat.Type.displayCutout())?.top ?: return 0
    val location = IntArray(2)
    host.getLocationInWindow(location)
    return portraitCutoutTopInset(belowCutout, cutoutTop, location[1])
}

private fun updatePortraitGameHostHeight(
    gameHost: View,
    isPortrait: Boolean,
    belowCutout: Boolean,
    screenWidth: Int,
    screenSize: String,
) {
    val params = gameHost.layoutParams ?: return
    val host = gameHost.parent as? View
    val topInset = if (isPortrait && host != null) portraitCutoutTopInset(host, belowCutout) else 0
    if (host != null && host.paddingTop != topInset) {
        host.setPadding(host.paddingLeft, topInset, host.paddingRight, host.paddingBottom)
    }
    val height = portraitGameHostHeight(
        isPortrait,
        screenWidth,
        ((host?.height ?: 0) - topInset).coerceAtLeast(0),
        screenSize,
    )
    if (params.height != height) {
        params.height = height
        gameHost.layoutParams = params
    }
}

private fun extractExecutableBasename(path: String): String {
    if (path.isBlank()) return ""
    return normalizeProcessName(path)
}

private fun windowMatchesExecutable(window: Window, targetExecutable: String, byProcess: Boolean = false): Boolean {
    if (targetExecutable.isBlank()) return false
    val normalizedTarget = normalizeProcessName(targetExecutable)
    val candidates = listOf(window.name, window.className)
    val byName = candidates.any { candidate ->
        candidate.split('\u0000')
            .asSequence()
            .map { normalizeProcessName(it) }
            .any { it == normalizedTarget }
    }
    return byName || (byProcess && processRunsExecutable(window.processId, normalizedTarget))
}

/** Command lines of the processes that mapped windows of the x86-64 Wine, by process id. */
private val x64WindowCommandLines = java.util.concurrent.ConcurrentHashMap<Int, String>()

/**
 * The x86-64 Wine of a hybrid launch names its windows steam_proton or steam_app_<id> instead of the
 * executable, so its windows are matched through the process that owns them. The command line is read
 * when the window is mapped, since the process can be gone by the time the window is unmapped.
 */
private fun rememberX64WindowProcess(window: Window) {
    if (window.processId <= 0 || !window.className.startsWith("steam_")) return
    runCatching { String(File("/proc/${window.processId}/cmdline").readBytes()) }.getOrNull()
        ?.let { x64WindowCommandLines[window.processId] = it }
}

private fun processRunsExecutable(pid: Int, normalizedTarget: String): Boolean {
    if (pid <= 0) return false
    val args = x64WindowCommandLines[pid]
        ?: runCatching { String(File("/proc/$pid/cmdline").readBytes()) }.getOrNull() ?: return false
    return args.split('\u0000').any { normalizeProcessName(it) == normalizedTarget }
}

private val REAL_STEAM_PROCESSES = setOf(
    "steam",
    "steamerrorreporter",
    "steamerrorreporter64",
    "gameoverlayui",
    "gameoverlayui64",
    "steamhost32",
    "steamhost64",
    "eastub",
    "upc",
    "ubisoftgamelauncher",
    "ubisoftgamelauncher64",
    "conhost",
)

private var realSteamGameExecutable = ""
private var realSteamRockstarDirectory: File? = null
private var realSteamUbisoftDirectory: File? = null
private var storeLaunchEnvironment: Map<String, String> = emptyMap()

/** The launch entry's working directory for the stub, when that entry is the exe being launched. */
private fun ubisoftWorkDir(launchInfo: LaunchInfo?, exePath: String, gameRootWindows: String): String? {
    if (launchInfo == null) return null
    val dir = launchInfo.workingDir.trim('/', '\\').takeIf { it.isNotEmpty() } ?: return null
    val same = launchInfo.executable.replace('\\', '/').trim('/').equals(exePath.replace('\\', '/').trim('/'), ignoreCase = true)
    return if (same) "$gameRootWindows\\" + dir.replace('/', '\\') else null
}

/** Bionic Steam starts the stand-in only when preLaunchApp staged its stub. */
private fun usesUbisoftStandIn(appDir: File): Boolean =
    UbisoftLaunchSupport.isUbisoftTitle(appDir) && UbisoftHelperDeployment.isDeployed(appDir)

private fun buildEssentialProcessAllowlist(realSteam: Boolean): Set<String> {
    val essentialServices = WineUtils.getEssentialServiceNames()
        .map { normalizeProcessName(it) }
    return (essentialServices + CORE_WINE_PROCESSES + (if (realSteam) REAL_STEAM_PROCESSES else emptySet())).toSet()
}

/** GW2 pad fork: longest the Steamless DRM step may run before the launch moves on. */
private const val STEAMLESS_TIMEOUT_SECONDS = 150L

@Composable
private fun SyncGyroOverlaySuppression(suppressed: Boolean, viewKey: XServerRendererView?) {
    LaunchedEffect(suppressed, viewKey) {
        PluviaApp.inputControlsView?.setGyroOverlaySuppressed(suppressed)
    }
}

// TODO logs in composables are 'unstable' which can cause recomposition (performance issues)

internal enum class SessionDisplay { X11, GAMESCOPE }

@Composable
@OptIn(ExperimentalComposeUiApi::class)
fun XServerScreen(
    lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current,
    appId: String,
    execArgs: String? = null,
    bootToContainer: Boolean,
    testGraphics: Boolean = false,
    diagnostics: Boolean = false,
    debugRun: Boolean = false,
    isOffline: Boolean = false,
    registerBackAction: ( ( ) -> Unit ) -> Unit,
    navigateBack: () -> Unit,
    onExit: (onComplete: (() -> Unit)?) -> Unit,
    onWindowMapped: ((Context, Window) -> Unit)? = null,
    onWindowUnmapped: ((Window) -> Unit)? = null,
    onGameLaunchError: ((String) -> Unit)? = null,
    // Non-null only when hosted by ImmersiveXrActivity. One bundled parameter, not nine — this
    // composable sits at the dex verifier's register limit (see ImmersiveSessionHooks' kdoc).
    immersiveHooks: app.gamenative.ui.screen.xr.ImmersiveSessionHooks? = null,
) {
    Timber.i("Starting up XServerScreen")
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val imm = remember(context) {
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    }

    // PluviaApp.events.emit(AndroidEvent.SetAppBarVisibility(false))
    PluviaApp.events.emit(AndroidEvent.SetSystemUIVisibility(false))

    // seems to be used to indicate when a custom wine is being installed (intent extra "generate_wineprefix")
    // val generateWinePrefix = false
    var firstTimeBoot = false
    var needsUnpacking = false
    var containerVariantChanged = false
    var frameRatingWindowId = -1
    var vkbasaltConfig = ""
    var taskAffinityMask = 0
    var taskAffinityMaskWoW64 = 0

    LaunchedEffect(appId) {
        isExiting.set(false)
        runCatching { windowActivity.start(context) }
        withContext(Dispatchers.IO) {
            runCatching { AppExitRecorder.markSessionStart(context, ContainerUtils.resolveGameName(appId)) }
            // Only a launch with a step on trial needs its container read here.
            if (OptimizeState.templateId != null) {
                runCatching { ContainerUtils.getContainer(context, appId) }.getOrNull()?.let { OptimizeController.trialStarted(it) }
            }
        }
    }

    val container = remember(appId) {
        ContainerUtils.getContainer(context, appId)
    }
    val launchCancel = remember(appId) { AtomicBoolean(false).also { launchCancelled = it } }
    val ui = remember { XServerScreenState(container, context) }
    val activity = remember(context) { BrightnessManager.findActivity(context) }
    LaunchedEffect(appId) { GameSessionId.bind() }

    DisposableEffect(activity) {
        if (activity == null) return@DisposableEffect onDispose { }

        val contentResolver = activity.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                BrightnessManager.clearDisplayBrightnessOverride(activity)
            }
        }

        contentResolver.registerContentObserver(
            Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
            false,
            observer,
        )
        contentResolver.registerContentObserver(
            Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE),
            false,
            observer,
        )

        onDispose {
            contentResolver.unregisterContentObserver(observer)
            BrightnessManager.clearDisplayBrightnessOverride(activity)
        }
    }

    val suspendPolicy = remember(container.id) { container.suspendPolicy }
    val neverSuspend = suspendPolicy.equals(Container.SUSPEND_POLICY_NEVER, ignoreCase = true)
    val manualResumeMode = suspendPolicy.equals(Container.SUSPEND_POLICY_MANUAL, ignoreCase = true)

    SideEffect {
        PluviaApp.setActiveSuspendPolicy(suspendPolicy)
    }

    PluviaApp.events.emit(
        AndroidEvent.SetAllowedOrientation(
            if (container.isPortraitMode) EnumSet.of(Orientation.PORTRAIT)
            else PrefManager.allowedOrientation,
        ),
    )

    val xServerState = rememberSaveable(stateSaver = XServerState.Saver) {
        mutableStateOf(
            XServerState(
                graphicsDriver = container.graphicsDriver,
                graphicsDriverVersion = container.graphicsDriverVersion,
                audioDriver = container.audioDriver,
                dxwrapper = container.dxWrapper,
                dxwrapperConfig = DXVKHelper.parseConfig(container.dxWrapperConfig),
                screenSize = container.screenSize,
            ),
        )
    }

    // val xServer by remember {
    //     val result = mutableStateOf(XServer(ScreenInfo(xServerState.value.screenSize)))
    //     Log.d("XServerScreen", "Remembering xServer as $result")
    //     result
    // }
    // var xEnvironment: XEnvironment? by remember {
    //     val result = mutableStateOf<XEnvironment?>(null)
    //     Log.d("XServerScreen", "Remembering xEnvironment as $result")
    //     result
    // }
    // var pointerEventListener by remember { mutableStateOf<Callback<MotionEvent>?>(null) }

    val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
    val appLaunchInfo = SteamService.getAppInfoOf(gameId)?.let { appInfo ->
        SteamService.getWindowsLaunchInfos(gameId).firstOrNull()
    }

    var currentAppInfo = SteamService.getAppInfoOf(gameId)



    val sc = remember { app.gamenative.steamcontroller.ScSessionState() }
    val keyboardEscMenuHandler = remember(scope) { KeyboardEscMenuHandler(scope) }

    DisposableEffect(Unit) {
        onDispose {
            PluviaApp.radialMenuCoordinator?.detach()
            PluviaApp.radialMenuCoordinator = null
            ui.physicalControllerHandler?.cleanup()
            ui.physicalControllerHandler = null
            sc.mapper?.stop()
            sc.mapper = null
            ui.exitWatchJob?.cancel()
            ui.exitWatchJob = null
            keyboardEscMenuHandler.cancel()
        }
    }
    var isKeyboardVisible = false
    // Snapshot of element positions before entering edit mode (for cancel behavior)
    var showPlayingBlockedDialog by rememberSaveable { mutableStateOf(false) }
    var playingBlockedRemoteName by rememberSaveable { mutableStateOf<String?>(null) }
    var steamHostFailure by remember { mutableStateOf<String?>(null) }
    val clickHighlightPoints = remember { mutableStateListOf<app.gamenative.ui.component.HighlightPoint>() }
    val shouldTrackDisplayedFrames = remember { AtomicBoolean(false) }
    var fpsLimiterEnabled by rememberSaveable(container.id) { mutableStateOf(initialFpsLimiterEnabled(container)) }
    var fpsLimiterTarget by rememberSaveable(container.id) { mutableIntStateOf(initialFpsLimiterTarget(container)) }

    val gyroOverlaySuppressed = ui.showQuickMenu || ui.keepPausedForEditor || ui.showElementEditor ||
        ui.physicalControllerDialogMode != PHYSICAL_CONTROLLER_DIALOG_NONE ||
        ui.showTouchGestureDialog || ui.showShooterModeDialog ||
        showPlayingBlockedDialog || ui.isEditMode
    SyncGyroOverlaySuppression(
        suppressed = gyroOverlaySuppressed,
        viewKey = ui.xServerView,
    )

    // LSFG tab in QuickMenu only visible when enabled in container settings
    val isLsfgAvailable = LsfgQuickMenuHelper.isAvailable(container)
    val initialLsfgSettings = remember(container.id) { LsfgQuickMenuHelper.readSettings(container) }
    var lsfgMultiplier by rememberSaveable(container.id) { mutableIntStateOf(initialLsfgSettings.multiplier) }
    var lsfgFlowScale by rememberSaveable(container.id) { mutableStateOf(initialLsfgSettings.flowScale) }
    var lsfgPerformanceMode by rememberSaveable(container.id) { mutableStateOf(initialLsfgSettings.performanceMode) }
    /** The rate last reported to the daemon, so a mode nudge is only asked for when it changes. */
    var advertisedPanelHz by remember(container.id) { mutableIntStateOf(0) }

    fun persistFpsLimiterState() {
        container.putExtra(FPS_LIMITER_ENABLED_EXTRA, fpsLimiterEnabled)
        container.putExtra(FPS_LIMITER_TARGET_EXTRA, fpsLimiterTarget)
        container.saveData()
    }

    val performanceHudTouchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    // Pre-install steps and opening the container run on X11; a game follows the container's choice.
    val sessionDisplay = rememberSaveable(container.id, bootToContainer) {
        if (bootToContainer || resolveDisplayX11(container) || !GameNativeDrm.isLoaded ||
            PreInstallSteps.hasPendingSteps(
                container,
                appId,
                ContainerUtils.extractGameSourceFromContainerId(appId),
                hasContainerVariantChanged(container, ImageFs.find(context)),
            )
        )
            SessionDisplay.X11
        else
            SessionDisplay.GAMESCOPE
    }
    val isX11Display = sessionDisplay == SessionDisplay.X11
    val isGamescopeSession = sessionDisplay == SessionDisplay.GAMESCOPE
    fun shouldShowMouseCursor(): Boolean {
        return !container.isDisableMouseInput &&
            (!container.isTouchscreenMode || ui.currentGestureConfig.showCursorInTouchscreenMode)
    }
    fun setMouseCursorVisible(visible: Boolean) {
        ui.xServerView?.renderer?.setCursorVisible(visible)
        // Gamescope draws the cursor into its own frame, so it has to be told too.
        if (isGamescopeSession) GamescopeCommandQueue.setCursorVisible(visible)
    }
    fun applyMouseCursorVisibility() {
        setMouseCursorVisible(shouldShowMouseCursor())
    }

    // Use a central fpsProvider for 2 call sites
    val fpsProvider: () -> Float = {
        val raw = ui.frameRating?.currentFPS ?: 0f
        if (isLsfgAvailable && lsfgMultiplier >= 2 && isX11Display) {
            // Only trust the layer's own measurement; multiplying raw fabricates fps for games the layer never
            // attaches to (SHM-presenting games have no Vulkan swapchain). Under gamescope the presenter
            // generates, and every frame it publishes is counted in raw already.
            LsfgVkManager.readMeasuredFps(container) ?: raw
        } else {
            raw
        }
    }

    fun applyPerformanceHudConfig(config: PerformanceHudConfig) {
        ui.performanceHudConfig = config
        persistPerformanceHudConfig(config)
        ui.performanceHudView?.setConfig(config)
    }

    LaunchedEffect(ui.xServerView?.renderer) {
        val screenEffectsConfig = loadScreenEffectsConfig(container)
        when (val renderer = ui.xServerView?.renderer) {
            is VulkanRenderer -> {
                applyScreenEffectsConfig(renderer, screenEffectsConfig)
                if (isLsfgAvailable) LsfgVkManager.applyNativeRuntime(renderer, container, context)
            }
            is GLRenderer -> applyScreenEffectsConfig(renderer, screenEffectsConfig)
        }
    }

    /**
     * Report the rate the session's emulated display advertises: the display's own, and nothing else.
     *
     * Neither the cap nor the frame-generation multiplier enters it. The mode is the rate the
     * compositor runs at, so it belongs to the display and changes only when the display does; the
     * cap lives at acquire, before a frame is drawn, and generation inserts `multiplier - 1` frames
     * per source frame whatever the mode — a 40 cap at x4 produces and counts 160 on a 120 Hz mode.
     * Advertising the produced rate instead would make the compositor's grid follow the QuickMenu.
     */
    fun applyPanelRefresh(panelHz: Int = detectRefreshRateHz(context, ui.xServerView as? View)) {
        if (isX11Display || panelHz <= 0) return
        GameNativeDrm.nativeSetPanelRefreshHz(panelHz)
        PowerManager.panelRefreshHz = panelHz
        // The daemon's connector advertises the new rate from here on, but gamescope reads the mode
        // once, when the session starts: dirty its backend so a display change becomes the mode now
        // rather than on the next launch. Only on a change — a nudge forces a modeset — and not on
        // the first report, which is the rate the session starts on anyway.
        if (advertisedPanelHz != 0 && advertisedPanelHz != panelHz) {
            GamescopeCommandQueue.nudgeDisplayMode()
        }
        advertisedPanelHz = panelHz
    }

    fun applyFpsLimiterToEngines(limit: Int) {
        if (isX11Display) {
            // With LSFG active the layer owns ALL pacing (vsync-locked via vsync.txt) and presents at limit *
            // multiplier.
            ui.xServerView?.setFrameRateLimit(if (isLsfgAvailable && lsfgMultiplier >= 2) 0 else limit)
            ui.xServerView?.getxServer()
                ?.getExtension<PresentExtension>(PresentExtension.MAJOR_OPCODE.toInt())
                ?.setFrameRateLimit(if (isLsfgAvailable && lsfgMultiplier >= 2) 0 else limit)
            // Not disarmed with LSFG: the layer only multiplies Vulkan-swapchain presents, so SHM-presenting
            // games never pass through it and would otherwise run uncapped whenever LSFG is armed.
            ShmFramePacer.setFrameRateLimit(limit)
        } else {
            // Gamescope owns the present path, so the cap goes to it instead of the X11 engines above.
            GamescopeCommandQueue.setFpsLimit(limit)
            // The mode is the display's rate: the cap and the multiplier never move it.
            applyPanelRefresh()
        }

        PowerManager.targetFps = limit
        // keeps frame stats in base units while generated frames tick the ring
        PowerManager.frameSampleStride =
            if (isLsfgAvailable && lsfgMultiplier >= 2) lsfgMultiplier else 1
    }

    fun effectiveFpsLimit(): Int =
        if (fpsLimiterEnabled) fpsLimiterTarget else 0


    fun applyLsfgSettings() {
        LsfgQuickMenuHelper.applySettings(
            container,
            LsfgQuickMenuHelper.Settings(lsfgMultiplier, lsfgFlowScale, lsfgPerformanceMode),
            isX11Display = isX11Display,
            fpsLimit = effectiveFpsLimit(),
        )
    }

    fun applyFpsLimiterEnabled(enabled: Boolean) {
        fpsLimiterEnabled = enabled
        applyFpsLimiterToEngines(effectiveFpsLimit())
        persistFpsLimiterState()
        if (isLsfgAvailable && lsfgMultiplier >= 2) {
            applyLsfgSettings()
        }
    }

    fun applyFpsLimiterTarget(target: Int) {
        val sanitized = target.coerceAtLeast(5).coerceAtMost(ui.detectedMaxRefreshRateHz)
        fpsLimiterTarget = sanitized
        if (fpsLimiterEnabled) {
            applyFpsLimiterToEngines(effectiveFpsLimit())
        }
        persistFpsLimiterState()
        if (isLsfgAvailable && lsfgMultiplier >= 2) {
            applyLsfgSettings()
        }
    }

    fun applyLsfgMultiplier(mult: Int) {
        lsfgMultiplier = LsfgQuickMenuHelper.sanitizeMultiplier(mult)
        // The rate first, then the settings: the session's config carries the rate, and the shim
        // opens the generator from what the daemon holds when it is created.
        applyFpsLimiterToEngines(effectiveFpsLimit())
        applyLsfgSettings()
    }

    fun applyLsfgFlowScale(scale: Float) {
        lsfgFlowScale = LsfgQuickMenuHelper.sanitizeFlowScale(scale)
        applyLsfgSettings()
    }

    fun applyLsfgPerformanceMode(enabled: Boolean) {
        lsfgPerformanceMode = enabled
        applyLsfgSettings()
    }

    fun refreshFpsLimit(view: View?, isX11Display: Boolean) {
        val refreshHz = detectRefreshRateHz(context, view)
        ui.detectedMaxRefreshRateHz = refreshHz * FPS_LIMITER_MAX_MULTIPLIER

        if (!isX11Display)
            applyPanelRefresh(refreshHz)
    }

    /**
     * Registers the display listener that re-reports the panel's rate when the display changes mode.
     * Called from both the view factory and its update block: a session reusing a cached view skips
     * the factory, and would otherwise run without one.
     */
    fun ensurePanelRefreshListener() {
        if (panelRefreshListener != null) return
        val displayManager = ContextCompat.getSystemService(context, DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                refreshFpsLimit(ui.xServerView as? View, isX11Display = isX11Display)
            }
        }
        displayManager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        panelRefreshListener = displayManager to listener
    }

    LaunchedEffect(ui.xServerView) {
        // Adaptive-cap steps route through the LSFG limiter; the X-server
        // limiters must stay at 0 under LSFG.
        PowerManager.fpsCapApplier = applier@{ capFps: Int ->
            if (!isLsfgAvailable || lsfgMultiplier < 2) return@applier false
            PowerManager.targetFps = capFps
            LsfgQuickMenuHelper.applyLiveFpsCap(container, capFps)
            ShmFramePacer.setFrameRateLimit(capFps)
            true
        }
        // Scaled here, not in the resolver, which must keep returning the display's real rate.
        val detectedMax = detectRefreshRateHz(context, ui.xServerView as? View) * FPS_LIMITER_MAX_MULTIPLIER
        ui.detectedMaxRefreshRateHz = detectedMax
        val clampedTarget = fpsLimiterTarget.coerceAtMost(detectedMax).coerceAtLeast(5)
        if (clampedTarget != fpsLimiterTarget) {
            fpsLimiterTarget = clampedTarget
        }
        applyFpsLimiterToEngines(effectiveFpsLimit())
    }

    fun restorePerformanceHudPosition() {
        val host = ui.performanceHudHost ?: return
        val hud = ui.performanceHudView ?: return
        if (host.width <= 0 || host.height <= 0 || hud.width <= 0 || hud.height <= 0) return

        val maxX = (host.width - hud.width).coerceAtLeast(0).toFloat()
        val maxY = (host.height - hud.height).coerceAtLeast(0).toFloat()
        val margin = 12 * context.resources.displayMetrics.density
        val savedX = PrefManager.performanceHudXFraction
        val savedY = PrefManager.performanceHudYFraction

        hud.x = if (savedX in 0f..1f) maxX * savedX else margin.coerceAtMost(maxX)
        hud.y = if (savedY in 0f..1f) maxY * savedY else margin.coerceAtMost(maxY)

        PrefManager.performanceHudXFraction = if (maxX > 0f) hud.x / maxX else 0f
        PrefManager.performanceHudYFraction = if (maxY > 0f) hud.y / maxY else 0f
    }

    fun movePerformanceHud(rawX: Float, rawY: Float, save: Boolean) {
        val host = ui.performanceHudHost ?: return
        val hud = ui.performanceHudView ?: return
        if (host.width <= 0 || host.height <= 0 || hud.width <= 0 || hud.height <= 0) return

        val hostLocation = IntArray(2)
        host.getLocationOnScreen(hostLocation)
        val maxX = (host.width - hud.width).coerceAtLeast(0).toFloat()
        val maxY = (host.height - hud.height).coerceAtLeast(0).toFloat()

        hud.x = (rawX - hostLocation[0] - ui.performanceHudDragOffsetX).coerceIn(0f, maxX)
        hud.y = (rawY - hostLocation[1] - ui.performanceHudDragOffsetY).coerceIn(0f, maxY)

        if (save) {
            PrefManager.performanceHudXFraction = if (maxX > 0f) hud.x / maxX else 0f
            PrefManager.performanceHudYFraction = if (maxY > 0f) hud.y / maxY else 0f
        }
    }

    fun removePerformanceHud() {
        ui.isDraggingPerformanceHud = false
        ui.isTrackingPerformanceHudTouch = false
        ui.performanceHudView?.let { hud ->
            (hud.parent as? ViewGroup)?.removeView(hud)
        }
        ui.performanceHudView = null
    }

    fun togglePerformanceHudLayout() {
        val hud = ui.performanceHudView ?: return
        val compactMode = !hud.isCompactMode()
        hud.setCompactMode(compactMode)
        PrefManager.performanceHudCompactMode = compactMode
        hud.post {
            if (ui.performanceHudView === hud && !ui.isDraggingPerformanceHud) {
                restorePerformanceHudPosition()
            }
        }
    }

    fun updatePerformanceHud(show: Boolean) {
        if (!show) {
            removePerformanceHud()
            return
        }
        if (ui.performanceHudView != null) {
            return
        }

        val targetLayout = ui.performanceHudHost ?: return
        val hud = PerformanceHudView(
            context = context,
            fpsProvider = fpsProvider,
            initialConfig = ui.performanceHudConfig,
            initialCompactMode = PrefManager.performanceHudCompactMode,
        )
        val layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        targetLayout.addView(hud, layoutParams)
        ui.performanceHudView = hud
        hud.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!ui.isDraggingPerformanceHud) restorePerformanceHudPosition()
        }
        targetLayout.post {
            if (ui.performanceHudView === hud) restorePerformanceHudPosition()
        }
        hud.bringToFront()
    }

    fun clearOverlayPauseState() {
        PluviaApp.isOverlayPaused = false
        PluviaApp.inputControlsView?.setGyroGameplayActive(true)
    }

    fun pauseForOverlayIfAllowed() {
        if (neverSuspend) {
            Timber.d("Skipping overlay suspend due to suspend policy=never")
            return
        }
        // Stop the X-server key auto-repeat (a main-thread Handler) BEFORE suspending the guest. Otherwise, if a key
        // is still "held" when the guest is SIGSTOPped, the auto-repeat's next blocking ClientSocket.write to the
        // non-draining guest hangs the UI thread -> ANR (seen when opening the SC editor with a key still down).
        runCatching { ui.xServerView?.getxServer()?.inputDeviceManager?.onGuestSuspended() }
        PluviaApp.xEnvironment?.onPause()
        PluviaApp.isOverlayPaused = true
        PluviaApp.inputControlsView?.setGyroGameplayActive(false)
    }

    fun resumeIfAllowedAfterOverlay() {
        if (!PluviaApp.isOverlayPaused) return
        if (neverSuspend) {
            clearOverlayPauseState()
            return
        }
        if (manualResumeMode) {
            Timber.d("Keeping game suspended until Resume is pressed")
            return
        }
        PluviaApp.xEnvironment?.onResume()
        clearOverlayPauseState()
    }

    fun forceResumeIfSuspended() {
        if (PluviaApp.isOverlayPaused && !neverSuspend) {
            PluviaApp.xEnvironment?.onResume()
        }
        clearOverlayPauseState()
    }

    fun resumeFromManualButton() {
        if (!PluviaApp.isOverlayPaused) return
        if (!neverSuspend) {
            PluviaApp.xEnvironment?.onResume()
        }
        ui.keepPausedForEditor = false
        clearOverlayPauseState()
    }

    fun startExitWatchForUnmappedGameWindow(window: Window) {
        val winHandler = ui.xServerView?.getxServer()?.winHandler ?: return
        if (ui.exitWatchJob?.isActive == true) return
        // The launch exe may be a patcher that exits early; the stub names the game it is following.
        val rockstarExecutable = realSteamRockstarDirectory?.let(RockstarHelperDeployment::gameExecutable)
            ?: realSteamUbisoftDirectory?.let(UbisoftHelperDeployment::gameExecutable)
        val targetExecutable = extractExecutableBasename(
            rockstarExecutable ?: if (container.isLaunchRealSteam && realSteamGameExecutable.isNotEmpty()) realSteamGameExecutable else container.executablePath,
        )
        if (!windowMatchesExecutable(window, targetExecutable, LinuxFexHybrid.isEnabled(container))) return
        Timber.i("Exit watch started for $targetExecutable (unmapped class=${window.className})")

        ui.exitWatchJob = CoroutineScope(Dispatchers.IO).launch {
            val allowlist = buildEssentialProcessAllowlist(container.isLaunchRealSteam)
            val previousListener = winHandler.getOnGetProcessInfoListener()
            val lock = Any()
            var pendingSnapshot: CompletableDeferred<List<ProcessInfo>?>? = null
            var currentList = mutableListOf<ProcessInfo>()
            var expectedCount = 0

            val listener = OnGetProcessInfoListener { index, count, processInfo ->
                previousListener?.onGetProcessInfo(index, count, processInfo)
                synchronized(lock) {
                    val deferred = pendingSnapshot ?: return@synchronized
                    if (count == 0 && processInfo == null) {
                        if (!deferred.isCompleted) deferred.complete(null)
                        return@synchronized
                    }
                    if (index == 0) {
                        currentList = mutableListOf()
                        expectedCount = count
                    }
                    if (processInfo != null) {
                        currentList.add(processInfo)
                    }
                    if (currentList.size >= expectedCount && !deferred.isCompleted) {
                        deferred.complete(currentList.toList())
                    }
                }
            }

            winHandler.setOnGetProcessInfoListener(listener)
            try {
                val startTime = System.currentTimeMillis()
                while (System.currentTimeMillis() - startTime < EXIT_PROCESS_TIMEOUT_MS) {
                    val deferred = CompletableDeferred<List<ProcessInfo>?>()
                    synchronized(lock) {
                        pendingSnapshot = deferred
                    }
                    winHandler.listProcesses()
                    val snapshot = withTimeoutOrNull(EXIT_PROCESS_RESPONSE_TIMEOUT_MS) {
                        deferred.await()
                    }
                    if (snapshot == null) {
                        Timber.w("Exit watch: no process snapshot within ${EXIT_PROCESS_RESPONSE_TIMEOUT_MS}ms")
                    } else {
                        val nonEssential = snapshot.map { normalizeProcessName(it.name) }.filter { it !in allowlist }
                        Timber.i("Exit watch: ${snapshot.size} processes, non-essential=$nonEssential")
                        if (nonEssential.isEmpty()) {
                            withContext(Dispatchers.Main) {
                                exit(
                                    winHandler,
                                    ui.frameRating,
                                    currentAppInfo,
                                    container,
                                    appId,
                                    onExit,
                                    navigateBack,
                                    "processes_exited",
                                )
                            }
                            return@launch
                        }
                    }
                    delay(EXIT_PROCESS_POLL_INTERVAL_MS)
                }
                Timber.w("Exit watch for $targetExecutable ended without exiting")
            } finally {
                winHandler.setOnGetProcessInfoListener(previousListener)
                synchronized(lock) {
                    pendingSnapshot = null
                }
            }
        }
    }

    val tryCapturePointer: () -> Boolean = { ui.tryCapturePointer(container) }
    DisposableEffect(Unit) {
        onDispose { ui.cancelPointerCaptureRequest() }
    }

    fun scanForExternalDevices() {
        val deviceIds = InputDevice.getDeviceIds()
        ui.hasPhysicalKeyboard = deviceIds.any { id ->
            val device = InputDevice.getDevice(id) ?: return@any false
            val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) device.isExternal else true
            Keyboard.isKeyboardDevice(device) && !device.isVirtual && isExternal
        }
        ui.hasPhysicalMouse = deviceIds.any { id ->
            val device = InputDevice.getDevice(id) ?: return@any false
            val isMouse = device.supportsSource(InputDevice.SOURCE_MOUSE) || device.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE) ||
                          device.supportsSource(InputDevice.SOURCE_TOUCHPAD)
            val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) device.isExternal else true
            isMouse && !device.isVirtual && isExternal
        }
        val controllerManager = ControllerManager.getInstance()
        controllerManager.autoAssignConnectedDevices()
        ui.hasPhysicalController = controllerManager.getDetectedDevices().isNotEmpty()
        ui.controllerSlotStatusVersion++
        ui.xServerView?.getxServer()?.winHandler?.refreshControllerMappingsForHotplug()

        if (!ui.usingScreenMirror &&
            !ui.hasInternalTouchpad && !ui.hasPhysicalMouse && !ui.hasPhysicalKeyboard && !ui.hasPhysicalController &&
            !container.isTouchscreenMode) {
            val manager = PluviaApp.inputControlsManager
            val profiles = manager?.getProfiles(false) ?: listOf()

            if (profiles.isNotEmpty()) {
                // Use current profile (custom or Profile 0)
                val profileIdStr = container.getExtra("profileId", "0")
                val profileId = profileIdStr.toIntOrNull() ?: 0
                val targetProfile = if (profileId != 0) {
                    manager?.getProfile(profileId)
                } else {
                    null
                } ?: manager?.getProfile(0) ?: profiles.getOrNull(2) ?: profiles.first()

                if (!ui.showElementEditor && !ui.keepPausedForEditor && !ui.showQuickMenu && !ui.isEditMode) {
                    Timber.d("No external devices attached, showing on-screen controls")
                    if (!ui.areControlsVisible) {
                        showInputControls(targetProfile, ui.xServerView!!.getxServer().winHandler, container)
                        ui.areControlsVisible = true
                    }

                    PluviaApp.touchpadView?.postDelayed({
                        val view = PluviaApp.touchpadView
                        if (view != null) {
                            // Delay technically not required for the function to work but this can
                            // race against tryCapturePointer() and end up capturing after release
                            // was already called
                            view.releasePointerCapture()
                        }
                    }, 100)
                }
                ui.hasUpdatedScreenGamepad = false
            }
        }
    }

    fun evaluateDevice(device: InputDevice) {
        // Some devices advertise all its capabilities on onInputDeviceAdded callback
        // but some can also do basic advertise on onInputDeviceAdded and only expand on onInputDeviceChanged
        val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) device.isExternal else true
        if (!device.isVirtual && isExternal) {
            if (Keyboard.isKeyboardDevice(device)) {
                ui.hasPhysicalKeyboard = true
                if (!ui.showElementEditor && !ui.keepPausedForEditor && !ui.showQuickMenu && !ui.isEditMode &&
                    !container.isTouchscreenMode &&
                    !ui.hasUpdatedScreenGamepad) {
                    ui.hasUpdatedScreenGamepad = true

                    hideInputControls()
                    ui.areControlsVisible = false
                }
            }
            val isMouse = device.supportsSource(InputDevice.SOURCE_MOUSE) ||
                    device.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE) ||
                    device.supportsSource(InputDevice.SOURCE_TOUCHPAD)
            if (isMouse) {
                ui.hasPhysicalMouse = true
                if (!ui.hasUpdatedScreenGamepad && tryCapturePointer()) {
                    ui.hasUpdatedScreenGamepad = true

                    hideInputControls()
                    ui.areControlsVisible = false
                }
            }
        }
        val isGamepad = ExternalController.isGameController(device)
        if (isGamepad) {
            ControllerManager.getInstance().onDeviceConnected(device.id)
            ui.controllerSlotStatusVersion++
            ui.xServerView?.getxServer()?.winHandler?.setCurrentController(device.id)
            ui.xServerView?.getxServer()?.winHandler?.refreshControllerMappingsForHotplug()
            if (!ui.showElementEditor && !ui.keepPausedForEditor && !ui.showQuickMenu && !ui.isEditMode &&
                !container.isTouchscreenMode &&
                !ui.hasUpdatedScreenGamepad) {
                ui.hasUpdatedScreenGamepad = true

                hideInputControls()
                ui.areControlsVisible = false
            }
        }
    }

    val dismissOverlayMenu: () -> Unit = {
        if (!ui.keyboardRequestedFromOverlay && !GameKeyboardRequestWatcher.keyboardOpenedForGame) {
            ui.imeInputReceiver?.hideKeyboard()
        }
        ui.shouldForceResumeOnMenuClose = ui.keyboardRequestedFromOverlay && manualResumeMode && !ui.keepPausedForEditor
        ui.keyboardRequestedFromOverlay = false
        ui.showQuickMenu = false
    }

    LaunchedEffect(ui.showQuickMenu, ui.quickMenuToolsVisible, ui.xServerView) {
        // Piggybacks on this effect rather than its own LaunchedEffect(showQuickMenu) — this
        // composable is at the dex 255-register limit. Extra fires from the other keys repeat
        // the same value; the activity's handler is idempotent.
        immersiveHooks?.onQuickMenuVisibilityChanged?.invoke(ui.showQuickMenu)
        if (!ui.showQuickMenu || !ui.quickMenuToolsVisible) {
            ui.quickMenuWineProcesses = emptyList()
            ui.quickMenuWineProcessesLoading = false
            return@LaunchedEffect
        }

        ui.quickMenuWineProcessesLoading = true
        while (ui.showQuickMenu && ui.quickMenuToolsVisible) {
            ui.quickMenuWineProcesses = withContext(Dispatchers.IO) {
                WineProcessSnapshotHelper.readFromProc()
            }
            ui.quickMenuWineProcessesLoading = false
            delay(QUICK_MENU_PROCESS_POLL_INTERVAL_MS)
        }
    }

    // Shows the soft keyboard, anchored to [anchor]. Handles the Android 12+
    // post-delay quirk and routes input to the external display IME when needed.
    val showSoftKeyboard: (View, String) -> Unit = { anchor, analyticsEvent ->
        anchor.post {
            if (anchor.windowToken != null) {
                val show = {
                    if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = analyticsEvent)
                    // The receiver is an editor: it gives the IME an EditorInfo (a plain text field), without
                    // which the keyboard opens in raw key mode and hides its language switch.
                    ui.imeInputReceiver?.showKeyboard() ?: imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
                }
                if (Build.VERSION.SDK_INT > 29) {
                    anchor.postDelayed({ show() }, 500)  // Pixel/Android-12+ quirk
                } else {
                    show()
                }
            }
        }
    }

    val onQuickMenuItemSelected: (Int) -> Boolean = { itemId ->
        when (itemId) {
            QuickMenuAction.KEYBOARD -> {
                ui.keyboardRequestedFromOverlay = true
                showSoftKeyboard(view, "onscreen_keyboard_enabled")
                true
            }

            QuickMenuAction.INPUT_CONTROLS -> {
                if (ui.areControlsVisible) {
                    if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = "onscreen_controller_disabled")
                    hideInputControls()
                } else {
                    if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = "onscreen_controller_enabled")
                    val manager = PluviaApp.inputControlsManager
                    val profiles = manager?.getProfiles(false) ?: listOf()
                    if (profiles.isNotEmpty()) {
                        // Use current profile (custom or Profile 0)
                        val profileIdStr = container.getExtra("profileId", "0")
                        val profileId = profileIdStr.toIntOrNull() ?: 0
                        val targetProfile = if (profileId != 0) {
                            manager?.getProfile(profileId)
                        } else {
                            null
                        } ?: manager?.getProfile(0) ?: profiles.getOrNull(2) ?: profiles.first()

                        showInputControls(targetProfile, ui.xServerView!!.getxServer().winHandler, container)
                    }
                }
                ui.areControlsVisible = !ui.areControlsVisible
                true
            }

            QuickMenuAction.CONTROL_PROFILE_APPLIED -> {
                val manager = PluviaApp.inputControlsManager
                val profileId = container.getExtra("profileId", "0").toIntOrNull() ?: 0
                val profile = manager?.getProfile(profileId)
                if (profile == null) {
                    Timber.w("Applied control profile %d could not be loaded", profileId)
                    false
                }
                else {
                    val wasTouchscreenMode = ui.isTouchscreenModeActive
                    ui.currentGestureConfig = app.gamenative.data.TouchGestureConfig.fromJson(container.gestureConfig)
                    ui.currentShooterConfig = ShooterModeConfig.fromJson(container.shooterConfig)
                    ui.isTouchscreenModeActive = container.isTouchscreenMode
                    ui.isShooterModeActive = container.isShooterMode

                    PluviaApp.touchpadView?.setSensitivity(profile.cursorSpeed)
                    PluviaApp.touchpadView?.setTouchscreenMode(ui.isTouchscreenModeActive)
                    PluviaApp.touchpadView?.setGestureConfig(ui.currentGestureConfig)
                    PluviaApp.inputControlsView?.setGyroSettings(GyroSettings.fromContainer(container))
                    PluviaApp.inputControlsView?.setContainerShooterMode(ui.isShooterModeActive)
                    PluviaApp.inputControlsView?.setShooterModeConfig(ui.currentShooterConfig)
                    PluviaApp.radialMenuCoordinator?.setProfile(profile)

                    val winHandler = ui.xServerView?.getxServer()?.winHandler
                    if (ui.isTouchscreenModeActive) {
                        if (ui.areControlsVisible) hideInputControls()
                        ui.areControlsVisible = false
                        loadInputControlsProfilePreservingVisibility(profile, winHandler)
                    }
                    else if (winHandler != null && shouldShowControlsAfterProfileApply(
                            wereControlsVisible = ui.areControlsVisible,
                            wasTouchscreenMode = wasTouchscreenMode,
                            isTouchscreenMode = ui.isTouchscreenModeActive,
                            isShooterMode = ui.isShooterModeActive,
                            hasOtherInputDevice = ui.hasPhysicalController || ui.hasPhysicalKeyboard ||
                                ui.hasPhysicalMouse || ui.hasInternalTouchpad,
                        )
                    ) {
                        showInputControls(profile, winHandler, container)
                        ui.areControlsVisible = true
                    }
                    else {
                        loadInputControlsProfilePreservingVisibility(profile, winHandler)
                    }
                    applyMouseCursorVisibility()
                    false
                }
            }

            QuickMenuAction.DISABLE_MOUSE -> {
                val newValue = !ui.isDisableMouseInput
                ui.isDisableMouseInput = newValue
                container.setDisableMouseInput(newValue)
                container.saveData()
                PluviaApp.touchpadView?.setTouchscreenMouseDisabled(newValue)
                if (newValue) {
                    setMouseCursorVisible(false)
                } else {
                    applyMouseCursorVisibility()
                }
                true
            }

            QuickMenuAction.EDIT_CONTROLS -> {
                if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = "edit_controls_in_game")
                ui.keepPausedForEditor = true

                // Get or create profile for this container
                val manager = PluviaApp.inputControlsManager ?: InputControlsManager(context)
                val activeProfile = try {
                    ControlProfileService.ensureWorkingProfile(context, container, manager)
                } catch (e: Exception) {
                    Timber.e(e, "Failed to create working controls profile for %s", container.name)
                    null
                }

                if (activeProfile != null) {
                    PluviaApp.inputControlsView?.setProfilePreservingOverlayVisibility(activeProfile)
                    PluviaApp.radialMenuCoordinator?.setProfile(activeProfile)
                }

                // Enable edit mode and show controls if not visible
                if (activeProfile != null) {
                    // Capture snapshot of element positions before entering edit mode
                    val profile = PluviaApp.inputControlsView?.profile
                    if (profile != null) {
                        val snapshot = mutableMapOf<com.winlator.inputcontrols.ControlElement, Pair<Int, Int>>()
                        profile.elements.forEach { element ->
                            snapshot[element] = Pair(element.x.toInt(), element.y.toInt())
                        }
                        ui.elementPositionsSnapshot = snapshot
                    }

                    ui.isEditMode = true
                    PluviaApp.inputControlsView?.setEditMode(true)
                    PluviaApp.inputControlsView?.let { icView ->
                        // Wait for view to be laid out before loading elements
                        icView.post {
                            activeProfile.loadElements(icView)
                        }
                    }

                    if (!ui.areControlsVisible) {
                        showInputControls(activeProfile, ui.xServerView!!.getxServer().winHandler, container)
                        ui.areControlsVisible = true
                    }
                }
                true
            }

            QuickMenuAction.TOUCHSCREEN_MODE -> {
                val newMode = !container.isTouchscreenMode
                container.setTouchscreenMode(newMode)
                container.saveData()
                ui.isTouchscreenModeActive = newMode

                // Notify TouchpadView of the mode change
                PluviaApp.touchpadView?.setTouchscreenMode(newMode)

                if (newMode) {
                    // Apply gesture config when enabling
                    PluviaApp.touchpadView?.setGestureConfig(ui.currentGestureConfig)

                    // Hide on-screen controls (mirrors startup priority logic)
                    if (ui.areControlsVisible) {
                        hideInputControls()
                        ui.areControlsVisible = false
                    }

                    applyMouseCursorVisibility()
                } else {
                    applyMouseCursorVisibility()

                    // Re-evaluate whether to show on-screen controls
                    // (same logic as scanForExternalDevices startup path)
                    if (!ui.hasPhysicalController && !ui.hasPhysicalKeyboard &&
                        !ui.hasPhysicalMouse && !ui.hasInternalTouchpad) {
                        val manager = PluviaApp.inputControlsManager
                        val profiles = manager?.getProfiles(false) ?: listOf()
                        if (profiles.isNotEmpty() && !ui.areControlsVisible) {
                            val profileIdStr = container.getExtra("profileId", "0")
                            val profileId = profileIdStr.toIntOrNull() ?: 0
                            val targetProfile = if (profileId != 0) {
                                manager?.getProfile(profileId)
                            } else {
                                null
                            } ?: manager?.getProfile(0) ?: profiles.getOrNull(2) ?: profiles.first()
                            showInputControls(targetProfile, ui.xServerView!!.getxServer().winHandler, container)
                            ui.areControlsVisible = true
                        }
                    }
                }
                false
            }

            QuickMenuAction.SHOOTER_MODE -> {
                val newMode = !container.isShooterMode
                container.setShooterMode(newMode)
                container.saveData()
                ui.isShooterModeActive = newMode
                if (newMode && !ui.areControlsVisible) {
                    val manager = PluviaApp.inputControlsManager
                    val profiles = manager?.getProfiles(false) ?: listOf()
                    val winHandler = ui.xServerView?.getxServer()?.winHandler
                    if (profiles.isNotEmpty() && winHandler != null) {
                        val profileId = container.getExtra("profileId", "0").toIntOrNull() ?: 0
                        val targetProfile = if (profileId != 0) {
                            manager?.getProfile(profileId)
                        } else {
                            null
                        } ?: manager?.getProfile(0) ?: profiles.getOrNull(2) ?: profiles.first()
                        showInputControls(targetProfile, winHandler, container)
                        ui.areControlsVisible = true
                    }
                }
                PluviaApp.inputControlsView?.setContainerShooterMode(newMode)
                PluviaApp.inputControlsView?.setShooterModeConfig(ui.currentShooterConfig)
                false
            }

            QuickMenuAction.EDIT_PHYSICAL_CONTROLLER -> {
                if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = "edit_physical_controller_from_menu")
                ui.keepPausedForEditor = true
                ui.physicalControllerDialogMode = PHYSICAL_CONTROLLER_DIALOG_BINDINGS
                true
            }

            QuickMenuAction.PHYSICAL_CONTROLLER_SETTINGS -> {
                ui.physicalControllerDialogMode = PHYSICAL_CONTROLLER_DIALOG_SETTINGS
                false
            }

            // Steam Controller live editors: open the editor; on close they persist + call TritonMapper.reload()
            // so the change applies to the running game with no relaunch.
            QuickMenuAction.SC_ROOT -> { ui.keepPausedForEditor = true; sc.showRoot = true; true }
            QuickMenuAction.SC_BINDINGS -> { ui.keepPausedForEditor = true; sc.showBindings = true; true }
            QuickMenuAction.SC_LAYOUT -> { ui.keepPausedForEditor = true; sc.showLayout = true; true }

            QuickMenuAction.RADIAL_MENU -> {
                if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = "edit_radial_menu_from_menu")
                PluviaApp.radialMenuCoordinator?.showSettingsDialog() == true
            }

            QuickMenuAction.PERFORMANCE_HUD -> {
                val enabled = !ui.isPerformanceHudEnabled
                ui.isPerformanceHudEnabled = enabled
                PrefManager.showFps = enabled
                updatePerformanceHud(enabled)
                if (PrefManager.usageAnalyticsEnabled) {
                    PostHog.capture(
                        event = "performance_hud_toggled",
                        properties = mapOf("enabled" to enabled),
                    )
                }
                false
            }

            QuickMenuAction.EXIT_GAME -> {
                PostHog.capture(
                    event = "game_closed",
                    properties = buildMap {
                        put("game_name", ContainerUtils.resolveGameName(appId))
                        put("game_store", ContainerUtils.extractGameSourceFromContainerId(appId).name)
                        if (PrefManager.usageAnalyticsEnabled) {
                            put("max_controllers", ControllerManager.getInstance().sessionUsedControllerCount)
                            put("external_controller_used", ControllerManager.getInstance().sessionUsedExternalController)
                        }
                    },
                )
                ui.imeInputReceiver?.hideKeyboard()
                // Resume processes before exiting so they can receive SIGTERM cleanly.
                // Don't resume audio to avoid resume->suspend race condition causing ANR.
                if (PluviaApp.isOverlayPaused && !neverSuspend) {
                    PluviaApp.xEnvironment?.resumeGameProcesses()
                }
                clearOverlayPauseState()
                exit(ui.xServerView!!.getxServer().winHandler, ui.frameRating, currentAppInfo, container, appId, onExit, navigateBack, "quick_menu")
                true
            }

            else -> false
        }
    }

    val gameBack: () -> Unit = gameBack@{
        val imeVisible = ViewCompat.getRootWindowInsets(view)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true

        if (imeVisible) {
            if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = "onscreen_keyboard_disabled")
            ui.imeInputReceiver?.hideKeyboard()
            view.post {
                if (Build.VERSION.SDK_INT >= 30) {
                    view.windowInsetsController?.hide(WindowInsets.Type.ime())
                } else {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    if (view.windowToken != null) imm.hideSoftInputFromWindow(view.windowToken, 0)
                }
            }
            return@gameBack
        }

        if (ui.showQuickMenu) {
            dismissOverlayMenu()
            return@gameBack
        }

        Timber.i("BackHandler")

        val controllerManager = ControllerManager.getInstance()
        controllerManager.scanForDevices()
        ui.hasPhysicalController = controllerManager.getDetectedDevices().isNotEmpty()
        PluviaApp.touchpadView?.postDelayed({
            val view = PluviaApp.touchpadView
            if (view != null) {
                // Delay technically not required for the function to work but this can
                // race against tryCapturePointer() and end up capturing after release
                // was already called
                view.releasePointerCapture()
            }
        }, 100)

        ui.showQuickMenu = true
    }

    DisposableEffect(Unit) {
        val inputManager = context.getSystemService(Context.INPUT_SERVICE) as InputManager
        val controllerManager = ControllerManager.getInstance()

        // A newly added Android input device is assigned after ControllerManager's settle delay.
        // The immediate hot-plug scan below therefore cannot always see that assignment. Refresh
        // WinHandler again when the delayed assignment changes a slot so the Wine-side virtual pad
        // is reattached without waiting for another Android input-device event.
        val slotsChangedListener = ControllerManager.OnSlotsChangedListener {
            view.post {
                ui.controllerSlotStatusVersion++
                ui.xServerView?.getxServer()?.winHandler?.refreshControllerMappingsForHotplug()
            }
        }

        val deviceListener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                controllerManager.onDeviceConnected(deviceId)
                scanForExternalDevices()
                val device = InputDevice.getDevice(deviceId) ?: return
                evaluateDevice(device)
            }

            override fun onInputDeviceRemoved(deviceId: Int) {
                ui.physicalControllerHandler?.onInputDeviceRemoved(deviceId)
                controllerManager.onDeviceDisconnected(deviceId)
                scanForExternalDevices()
            }

            override fun onInputDeviceChanged(deviceId: Int) {
                controllerManager.onDeviceConnected(deviceId)
                scanForExternalDevices()
                val device = InputDevice.getDevice(deviceId) ?: return
                evaluateDevice(device)
            }
        }

        controllerManager.addOnSlotsChangedListener(slotsChangedListener)
        inputManager.registerInputDeviceListener(deviceListener, null)
        controllerManager.resetSessionActivity()
        scanForExternalDevices()

        onDispose {
            inputManager.unregisterInputDeviceListener(deviceListener)
            controllerManager.removeOnSlotsChangedListener(slotsChangedListener)
        }
    }

    // Modern only: API 33+ routes gesture-back through OnBackInvokedDispatcher,
    // which no longer delivers KEYCODE_BACK to MainActivity.dispatchKeyEvent.
    // BackHandler registers with OnBackPressedDispatcher to catch that path.
    // Legacy flavor (targetSdk 28) still receives BACK as a KeyEvent, so it keeps
    // master's event-bus route via registerBackAction(gameBack) below.
    BackHandler(enabled = BuildConfig.MODERN_ANDROID) { gameBack() }

    DisposableEffect(container) {
        registerBackAction(gameBack)
        immersiveHooks?.registerToggle?.invoke {
            Timber.i("toggleQuickMenu: invoked, showQuickMenu=%b", ui.showQuickMenu)
            if (ui.showQuickMenu) {
                dismissOverlayMenu()
            } else {
                val imeVisible = ViewCompat.getRootWindowInsets(view)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                if (imeVisible) {
                    ui.imeInputReceiver?.hideKeyboard()
                    view.post {
                        if (Build.VERSION.SDK_INT >= 30) {
                            view.windowInsetsController?.hide(WindowInsets.Type.ime())
                        } else {
                            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                            if (view.windowToken != null) imm.hideSoftInputFromWindow(view.windowToken, 0)
                        }
                    }
                }
                PluviaApp.touchpadView?.postDelayed({
                    PluviaApp.touchpadView?.releasePointerCapture()
                }, 100)
                ui.showQuickMenu = true
            }
        }
        if (isLsfgAvailable) {
            LsfgVkManager.startVsyncClock(context, container)
        }
        onDispose {
            Timber.d("XServerScreen leaving, clearing back action")
            LsfgVkManager.stopVsyncClock()
            removePerformanceHud()
            ui.performanceHudHost = null
            ui.imeInputReceiver?.hideKeyboard()
            ui.imeInputReceiver = null
            if (!SteamService.keepAlive) {
                PluviaApp.clearActiveSuspendState()
            } else if (!manualResumeMode) {
                PluviaApp.isOverlayPaused = false
            }
            registerBackAction { }
            immersiveHooks?.registerToggle?.invoke {}
        }   // preserve suspend state across activity recreation while a game is still running
    }

    // Event handlers defined in composable scope to capture latest state on each recomposition
    val onActivityDestroyed: (AndroidEvent.ActivityDestroyed) -> Unit = {
        Timber.i("onActivityDestroyed")
        exit(ui.xServerView!!.getxServer().winHandler, ui.frameRating, currentAppInfo, container, appId, onExit, navigateBack, "activity_destroyed")
    }
    val onKeyEvent: (AndroidEvent.KeyEvent) -> Boolean = {
        val isKeyboard = Keyboard.isKeyboardDevice(it.event.device)
        val isPhysicalKeyboard = isKeyboard && it.event.device?.isVirtual != true
        val isGamepad = ExternalController.isGameController(it.event.device)
        val waitingForManualResume =
            manualResumeMode &&
                PluviaApp.isOverlayPaused &&
                !ui.showQuickMenu &&
                !ui.keepPausedForEditor
        // logD("onKeyEvent(${it.event.device.sources})\n\tisGamepad: $isGamepad\n\tisKeyboard: $isKeyboard\n\t${it.event}")

        if (waitingForManualResume) {
            when (it.event.keyCode) {
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_BUTTON_START -> {
                    if (it.event.action == KeyEvent.ACTION_DOWN && it.event.repeatCount == 0) {
                        resumeFromManualButton()
                    }
                    true
                }
                else -> false
            }
        } else if ((ui.showElementEditor || ui.keepPausedForEditor || ui.showQuickMenu || ui.isEditMode) && (isGamepad || isKeyboard)) {
            val escPressed = !ui.keepPausedForEditor &&
                isKeyboard &&
                it.event.keyCode == KeyEvent.KEYCODE_ESCAPE
            if (escPressed) {
                keyboardEscMenuHandler.handleOverlayEsc(it.event, ui.keyboard)
                if (it.event.action == KeyEvent.ACTION_DOWN && it.event.repeatCount == 0) {
                    if (BuildConfig.MODERN_ANDROID) {
                        (context as? ComponentActivity)?.onBackPressedDispatcher?.onBackPressed()
                    } else {
                        gameBack()
                    }
                }
                true
            } else {
                // Let Compose focus system handle keyboard and gamepad navigation/selection while menu is visible.
                false
            }
        } else {
            var handled = false
            if (isGamepad) {
                val winHandler = ui.xServerView!!.getxServer().winHandler
                if (it.event.action == KeyEvent.ACTION_DOWN && it.event.repeatCount == 0 &&
                    ControllerManager.getInstance().noteGamepadButton(it.event.device.id)
                ) {
                    winHandler.refreshControllerMappingsForHotplug()
                }
                val assignedSlot = ControllerManager.getInstance().getSlotForDevice(it.event.device.id)
                if (assignedSlot > 0) {
                    handled = winHandler.onKeyEvent(it.event)
                } else {
                    winHandler.setCurrentController(it.event.device.id)
                    handled = ui.physicalControllerHandler?.onKeyEvent(it.event) == true
                    if (!handled) handled = PluviaApp.inputControlsView?.onKeyEvent(it.event) == true
                    // Final fallback to WinHandler passthrough
                    if (!handled) handled = winHandler.onKeyEvent(it.event)
                }
            }
            if (!handled && isKeyboard) {
                val isShiftEscPressed = it.event.keyCode == KeyEvent.KEYCODE_ESCAPE &&
                    it.event.isShiftPressed &&
                    it.event.action == KeyEvent.ACTION_DOWN &&
                    it.event.repeatCount == 0
                if (isShiftEscPressed &&
                    !ui.showElementEditor && !ui.keepPausedForEditor && !ui.showQuickMenu && !ui.isEditMode) {
                    keyboardEscMenuHandler.cancel()
                    gameBack()
                    handled = true
                } else if (isPhysicalKeyboard && keyboardEscMenuHandler.isEsc(it.event) &&
                    !ui.showElementEditor && !ui.keepPausedForEditor && !ui.showQuickMenu && !ui.isEditMode) {
                    handled = keyboardEscMenuHandler.handleGameEsc(
                        event = it.event,
                        keyboard = ui.keyboard,
                        canOpenMenu = { !ui.showElementEditor && !ui.keepPausedForEditor && !ui.showQuickMenu && !ui.isEditMode },
                        openMenu = gameBack,
                    )
                } else {
                    if (it.event.device?.isVirtual == true) {
                        handled = ui.keyboard?.onVirtualKeyEvent(it.event) == true
                    } else {
                        handled = ui.keyboard?.onKeyEvent(it.event) == true
                    }
                }
            }
            handled
        }
    }

    val onMotionEvent: (AndroidEvent.MotionEvent) -> Boolean = {
        val isGamepad = ExternalController.isGameController(it.event?.device)

        if ((ui.showElementEditor || ui.keepPausedForEditor || ui.showQuickMenu || ui.isEditMode) && isGamepad) {
            // Let Compose consume any gamepad motion while menu is visible.
            false
        } else {
            var handled = false
            if (isGamepad && it.event != null) {
                val winHandler = ui.xServerView!!.getxServer().winHandler
                ControllerManager.getInstance().noteGamepadActivity(it.event)
                val assignedSlot = ControllerManager.getInstance().getSlotForDevice(it.event.device.id)
                if (assignedSlot > 0) {
                    handled = winHandler.onGenericMotionEvent(it.event)
                } else {
                    winHandler.setCurrentController(it.event.device.id)
                    handled = ui.physicalControllerHandler?.onGenericMotionEvent(it.event!!) == true
                    if (!handled) handled = PluviaApp.inputControlsView?.onGenericMotionEvent(it.event) == true
                    // Final fallback to WinHandler passthrough
                    if (!handled) handled = winHandler.onGenericMotionEvent(it.event)
                }
            }
            if (PluviaApp.touchpadView?.hasPointerCapture() != true && !PluviaApp.isOverlayPaused) {
                if ((it.event != null) && (it.event.device != null)) {
                    val device = it.event.device
                    val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) device.isExternal else true
                    if (device.supportsSource(InputDevice.SOURCE_TOUCHPAD) &&
                        !isExternal) {
                        // Samsung DeX Touchpad app
                        ui.hasInternalTouchpad = true
                        if (!ui.showElementEditor && !ui.keepPausedForEditor && !ui.showQuickMenu && !ui.isEditMode &&
                            !ui.hasUpdatedScreenGamepad) {
                            ui.hasUpdatedScreenGamepad = true
                            hideInputControls()
                            ui.areControlsVisible = false
                        }
                    }
                    tryCapturePointer()
                }
            }
            val event = it.event
            val device = event?.device
            if (!ui.usingScreenMirror && device?.name == "scrcpy") {
                ui.usingScreenMirror = true
            }
            handled
        }
    }
    val onGuestProgramTerminated: (AndroidEvent.GuestProgramTerminated) -> Unit = {
        Timber.i("onGuestProgramTerminated")
        SteamHostStatusWatch.stop()
        // steamhost quits right after reporting a failure; the session ends when its dialog is closed.
        if (steamHostFailure == null) {
            exit(ui.xServerView!!.getxServer().winHandler, ui.frameRating, currentAppInfo, container, appId, onExit, navigateBack, "guest_terminated")
        }
    }
    val onForceCloseApp: (SteamEvent.ForceCloseApp) -> Unit = {
        Timber.i("onForceCloseApp")
        exit(ui.xServerView!!.getxServer().winHandler, ui.frameRating, currentAppInfo, container, appId, onExit, navigateBack, "force_close")
    }
    val onPlayingBlocked: (SteamEvent.PlayingBlocked) -> Unit = { event ->
        if (isOffline || container.isSteamOfflineMode()) {
            Timber.i("onPlayingBlocked suppressed (offline=$isOffline, containerOffline=${container.isSteamOfflineMode()})")
        } else {
            Timber.i("onPlayingBlocked remoteAppName=${event.remoteAppName}")
            playingBlockedRemoteName = event.remoteAppName
            showPlayingBlockedDialog = true
        }
    }
    val onSteamHostFailed: (AndroidEvent.SteamHostFailed) -> Unit = { event ->
        Timber.i("onSteamHostFailed")
        steamHostFailure = event.message
    }
    val debugCallback = Callback<String> { outputLine ->
        Timber.i(outputLine ?: "")
    }

    DisposableEffect(Unit) {
        PluviaApp.events.on<AndroidEvent.ActivityDestroyed, Unit>(onActivityDestroyed)
        PluviaApp.events.on<AndroidEvent.KeyEvent, Boolean>(onKeyEvent)
        PluviaApp.events.on<AndroidEvent.MotionEvent, Boolean>(onMotionEvent)
        PluviaApp.events.on<AndroidEvent.GuestProgramTerminated, Unit>(onGuestProgramTerminated)
        PluviaApp.events.on<SteamEvent.ForceCloseApp, Unit>(onForceCloseApp)
        PluviaApp.events.on<SteamEvent.PlayingBlocked, Unit>(onPlayingBlocked)
        PluviaApp.events.on<AndroidEvent.SteamHostFailed, Unit>(onSteamHostFailed)
        ProcessHelper.addDebugCallback(debugCallback)

        onDispose {
            PluviaApp.events.off<AndroidEvent.ActivityDestroyed, Unit>(onActivityDestroyed)
            PluviaApp.events.off<AndroidEvent.KeyEvent, Boolean>(onKeyEvent)
            PluviaApp.events.off<AndroidEvent.MotionEvent, Boolean>(onMotionEvent)
            PluviaApp.events.off<AndroidEvent.GuestProgramTerminated, Unit>(onGuestProgramTerminated)
            PluviaApp.events.off<SteamEvent.ForceCloseApp, Unit>(onForceCloseApp)
            PluviaApp.events.off<SteamEvent.PlayingBlocked, Unit>(onPlayingBlocked)
            PluviaApp.events.off<AndroidEvent.SteamHostFailed, Unit>(onSteamHostFailed)
            ProcessHelper.removeDebugCallback(debugCallback)
        }
    }

    DisposableEffect(lifecycleOwner, ui.xServerView) {
        val currentXServerView = ui.xServerView
        val currentXServerViewAsView = currentXServerView as? View
        if (currentXServerView == null || currentXServerViewAsView == null) {
            onDispose { }
        } else {
            fun syncRendererToCurrentLifecycleState() {
                val lifecycleState = lifecycleOwner.lifecycle.currentState
                if (lifecycleState == Lifecycle.State.DESTROYED) {
                    PluviaApp.inputControlsView?.setGyroForeground(false)
                }
                if (!currentXServerViewAsView.isAttachedToWindow) return

                when {
                    lifecycleState == Lifecycle.State.DESTROYED -> {
                        currentXServerView.onPause()
                    }
                    lifecycleState.isAtLeast(Lifecycle.State.RESUMED) -> {
                        Timber.d("Synchronizing XServerView renderer to current resumed lifecycle state")
                        PluviaApp.inputControlsView?.setGyroForeground(true)
                        currentXServerView.onResume()
                    }
                    else -> {
                        Timber.d("Synchronizing XServerView renderer to current paused lifecycle state")
                        PluviaApp.inputControlsView?.setGyroForeground(false)
                        currentXServerView.onPause()
                    }
                }
            }

            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE,
                    Lifecycle.Event.ON_RESUME -> {
                        Timber.d("Synchronizing XServerView renderer for lifecycle event: $event")
                        syncRendererToCurrentLifecycleState()
                        if (event == Lifecycle.Event.ON_RESUME) {
                            ui.xServerView?.getxServer()?.winHandler?.reassertPrimaryController()
                        }
                    }
                    else -> Unit
                }
            }
            val attachStateListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    syncRendererToCurrentLifecycleState()
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            }

            lifecycleOwner.lifecycle.addObserver(observer)
            currentXServerViewAsView.addOnAttachStateChangeListener(attachStateListener)
            syncRendererToCurrentLifecycleState()
            onDispose {
                currentXServerViewAsView.removeOnAttachStateChangeListener(attachStateListener)
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }
    }

    DisposableEffect(lifecycleOwner, ui.performanceHudView) {
        val hud = ui.performanceHudView
        if (hud != null) {
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                hud.resume()
            } else {
                hud.pause()
            }

            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> {
                        Timber.d("Pausing PerformanceHudView for lifecycle event: $event")
                        hud.pause()
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        Timber.d("Resuming PerformanceHudView for lifecycle event: $event")
                        hud.resume()
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        } else {
            onDispose { }
        }
    }

    val isPortrait = container.isPortraitMode
    val density = LocalDensity.current
    val imeInsets = androidx.compose.foundation.layout.WindowInsets.ime
    // var launchedView by rememberSaveable { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxSize()) {
        key(isPortrait) {
        AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .offset {
                val imeShift = landscapeImeShift(
                    isPortrait,
                    imeInsets.getBottom(density),
                    ui.lastTouchY,
                    view.height,
                )
                IntOffset(0, -imeShift)
            }
            .pointerHoverIcon(PointerIcon.Default)
            .pointerInteropFilter { event ->
                val hud = ui.performanceHudView
                if (hud != null) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            if (hud.isShown && hud.width > 0 && hud.height > 0) {
                                val hudLocation = IntArray(2)
                                hud.getLocationOnScreen(hudLocation)
                                val insideHud =
                                    event.rawX >= hudLocation[0] &&
                                        event.rawX <= hudLocation[0] + hud.width &&
                                        event.rawY >= hudLocation[1] &&
                                        event.rawY <= hudLocation[1] + hud.height
                                if (insideHud) {
                                    ui.performanceHudTouchDownRawX = event.rawX
                                    ui.performanceHudTouchDownRawY = event.rawY
                                    ui.performanceHudDragOffsetX = event.rawX - hudLocation[0]
                                    ui.performanceHudDragOffsetY = event.rawY - hudLocation[1]
                                    ui.isTrackingPerformanceHudTouch = true
                                    ui.isDraggingPerformanceHud = false
                                    return@pointerInteropFilter true
                                }
                            }
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (ui.isTrackingPerformanceHudTouch) {
                                if (!ui.isDraggingPerformanceHud) {
                                    val deltaX = event.rawX - ui.performanceHudTouchDownRawX
                                    val deltaY = event.rawY - ui.performanceHudTouchDownRawY
                                    val distanceSquared = (deltaX * deltaX) + (deltaY * deltaY)
                                    if (distanceSquared >= performanceHudTouchSlop * performanceHudTouchSlop) {
                                        ui.isDraggingPerformanceHud = true
                                    }
                                }
                                if (ui.isDraggingPerformanceHud) {
                                    movePerformanceHud(event.rawX, event.rawY, save = false)
                                    return@pointerInteropFilter true
                                }
                            }
                        }
                        MotionEvent.ACTION_POINTER_DOWN,
                        MotionEvent.ACTION_POINTER_UP,
                        -> {
                            if (ui.isTrackingPerformanceHudTouch || ui.isDraggingPerformanceHud) {
                                ui.isTrackingPerformanceHudTouch = false
                                ui.isDraggingPerformanceHud = false
                                return@pointerInteropFilter true
                            }
                        }
                        MotionEvent.ACTION_UP -> {
                            if (ui.isTrackingPerformanceHudTouch) {
                                if (ui.isDraggingPerformanceHud) {
                                    movePerformanceHud(event.rawX, event.rawY, save = true)
                                } else {
                                    hud.performClick()
                                    togglePerformanceHudLayout()
                                }
                                ui.isTrackingPerformanceHudTouch = false
                                ui.isDraggingPerformanceHud = false
                                return@pointerInteropFilter true
                            }
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            if (ui.isTrackingPerformanceHudTouch || ui.isDraggingPerformanceHud) {
                                if (ui.isDraggingPerformanceHud) {
                                    movePerformanceHud(event.rawX, event.rawY, save = true)
                                }
                                ui.isTrackingPerformanceHudTouch = false
                                ui.isDraggingPerformanceHud = false
                                return@pointerInteropFilter true
                            }
                        }
                    }
                }

                if (event.actionMasked == MotionEvent.ACTION_DOWN) ui.lastTouchY = event.y.toInt()

                val radialMenuHandled = PluviaApp.radialMenuCoordinator?.onHostTouchEvent(event) == true
                if (radialMenuHandled) return@pointerInteropFilter true

                val overlayHandled = ui.swapInputOverlay
                    ?.takeIf { it.visibility == View.VISIBLE }
                    ?.dispatchTouchEvent(event) == true
                if (overlayHandled) return@pointerInteropFilter true

                if (isPortrait) {
                    ui.gameRoot?.dispatchTouchEvent(event)
                } else {
                    val controlsHandled = if (ui.areControlsVisible) {
                        PluviaApp.inputControlsView?.onTouchEvent(event) ?: false
                    } else {
                        false
                    }
                    if (!controlsHandled) {
                        PluviaApp.touchpadView?.onTouchEvent(event)
                    }
                }
                true
            },
        factory = { context ->
            Timber.i("Creating XServerView and XServer")
            val dm = context.resources.displayMetrics
            val screenWidth = if (isPortrait) minOf(dm.widthPixels, dm.heightPixels) else dm.widthPixels
            val controlsHeightPortrait = screenWidth * 9 / 16
            val mainRoot = if (isPortrait) {
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.TRANSPARENT)
                }
            } else {
                FrameLayout(context)
            }
            val frameLayout = if (isPortrait) {
                val top = FrameLayout(context)
                top.setBackgroundColor(Color.BLACK)
                mainRoot.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                top
            } else {
                mainRoot as FrameLayout
            }
            ui.performanceHudHost = frameLayout
            val appId = appId
            val usrGlibc: Boolean = container.getContainerVariant().equals(Container.GLIBC, ignoreCase = true)
            val mouseDragCompatibility = GameInputCompatibility.needsMouseDragCompatibility(appId, usrGlibc)
            val existingXServer =
                PluviaApp.xEnvironment
                    ?.getComponent<XServerComponent>(XServerComponent::class.java)
                    ?.xServer
            val xServerToUse = existingXServer ?: XServer(
                ScreenInfo(xServerState.value.screenSize),
                usrGlibc,
                mouseDragCompatibility,
            )
            xServerToUse.setFreeExtensionResourcesOnClose(LinuxFexHybrid.isEnabled(container))

            // VirGL containers always need GL (shared EGL context for the
            // VirGL passthrough). Default to the legacy GL renderer for all
            // other containers as well. Uncheck the per-container useLegacyRenderer
            // setting to switch to the Vulkan renderer.
            val useGLRenderer = isX11Display && (container.graphicsDriver == "virgl" || container.displayRenderer.equals("gl", true))
            // Before the first drawable: the SurfaceFlinger display renderer hands its window buffers to
            // surfaceflinger, so they follow the same scan-out layout rule as the gamescope daemon's pool.
            if (isX11Display) AHBImage.setCpuScanoutRgba(resolveScanoutLayout(container) == "rgba")
            val xServerViewInstance: XServerRendererView = if (useGLRenderer) {
                XServerViewGL(context, xServerToUse)
            } else {
                XServerView(context, xServerToUse, if (isGamescopeSession) "vulkan" else container.displayRenderer)
            }

            // Install (or clear, when reusing a cached XServer) the input retarget sink.
            when (sessionDisplay) {
                SessionDisplay.X11 -> {
                    (xServerViewInstance as? XServerView)?.isGamescopeMode = false
                    xServerToUse.setInputEventSink(null)
                }
                SessionDisplay.GAMESCOPE -> {
                    (xServerViewInstance as XServerView).isGamescopeMode = true
                    xServerViewInstance.setScanoutLayoutOverride(
                        EnvVars(container.envVars).get("GNDRM_SCANOUT_LAYOUT"),
                    )
                    xServerToUse.setInputEventSink(GamescopeInputSink(xServerToUse.screenInfo))
                    // Ahead of nativeStart: the daemon's mode is the Upscaling Resolution.
                    GamescopeSettings.scanoutSize(container)?.let {
                        GameNativeDrm.nativeSetScanoutGeometry(it[0], it[1])
                    } ?: GameNativeDrm.nativeSetScanoutGeometry(0, 0)
                    // The presenter opens its frame-generation session on the first
                    // present, from whatever the daemon holds: without this the daemon
                    // has nothing until the first Quick Menu change.
                    applyLsfgSettings()
                }
            }

            // Always refresh FPS Limit, Both X11 and Gamescope should refresh the fps limit when display is changed
            refreshFpsLimit(xServerViewInstance as? View, isX11Display = sessionDisplay == SessionDisplay.X11)
            ensurePanelRefreshListener()

            val xServerView = xServerViewInstance.apply {
                ui.xServerView = this
                setFrameRateLimit(if (fpsLimiterEnabled) fpsLimiterTarget else 0)
                val renderer = this.renderer
                if (!useGLRenderer && renderer is VulkanRenderer) {
                    renderer.setFrameGenerationArmed(isLsfgAvailable)
                    val pm = container.rendererPresentMode.ifEmpty { "fifo" }
                    val vkMode = when (pm.lowercase(Locale.getDefault())) {
                        "mailbox" -> 1
                        "immediate" -> 0
                        "relaxed" -> 3
                        else -> 2
                    }
                    renderer.setVkPresentMode(vkMode)
                }
                if (renderer is ASurfaceRenderer) {
                    renderer.setSfCompatMode(container.sfCompatMode)
                }
                applyMouseCursorVisibility()
                renderer.setOnFrameRenderedListener {
                    if (shouldTrackDisplayedFrames.get()) {
                        val frameTime = SystemClock.elapsedRealtime()
                        (context as? Activity)?.runOnUiThread {
                            ui.frameRating?.update(frameTime)
                        }
                    }
                }
                getxServer().renderer = renderer
                PluviaApp.touchpadView = TouchpadView(context, getxServer(), PrefManager.getBoolean("capture_pointer_on_external_mouse", true))
                PluviaApp.touchpadView?.setMoveCursorToTouchpoint(PrefManager.getBoolean("move_cursor_to_touchpoint", false))

                // Wire keyboard toggle callback for gesture "Show Keyboard" action.
                // Mirrors the QuickMenuAction.KEYBOARD external-display routing
                // (uses imeInputReceiver on external displays) but skips the
                // 500ms post-delay used by the menu path — a gesture is already
                // a direct touch interaction and should respond immediately.
                PluviaApp.touchpadView?.setShowKeyboardCallback {
                    val anchor = PluviaApp.touchpadView ?: return@setShowKeyboardCallback
                    anchor.post {
                        if (anchor.windowToken == null) return@post
                        ui.imeInputReceiver?.showKeyboard()
                            ?: imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
                    }
                }

                // Wire click highlight + gesture debug listener
                PluviaApp.touchpadView?.setClickHighlightListener(object : com.winlator.widget.TouchpadView.ClickHighlightListener {
                    override fun onClickAt(screenX: Float, screenY: Float) {
                        PluviaApp.touchpadView?.post {
                            if (ui.currentGestureConfig.showClickHighlight) {
                                clickHighlightPoints.add(
                                    app.gamenative.ui.component.HighlightPoint(
                                        screenX, screenY,
                                        androidx.compose.animation.core.Animatable(0.5f),
                                    ),
                                )
                            }
                        }
                    }
                    override fun onGestureTriggered(gestureName: String) {
                        PluviaApp.touchpadView?.post {
                            if (ui.currentGestureConfig.showGestureDebugOverlay) {
                                ui.debugGestureName = gestureName
                                ui.debugGestureKey++
                            }
                        }
                    }
                })

                // Add invisible IME receiver to capture system keyboard input when keyboard is on external display
                val imeDisplayContext = context.display?.let { display ->
                    context.createDisplayContext(display)
                } ?: context

                val imeReceiver = app.gamenative.externaldisplay.IMEInputReceiver(
                    context = context,
                    displayContext = imeDisplayContext,
                    xServer = getxServer(),
                ).apply {
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    alpha = 0f
                    isClickable = false
                }
                frameLayout.addView(imeReceiver)
                ui.imeInputReceiver = imeReceiver

                getxServer().winHandler = WinHandler(getxServer(), this)
                ui.win32AppWorkarounds = Win32AppWorkarounds(getxServer())
                ui.touchMouse = TouchMouse(getxServer())
                ui.keyboard = Keyboard(getxServer())
                if (!bootToContainer) {
                    renderer.setUnviewableWMClasses("explorer.exe")
                    // TODO: make 'force fullscreen' be an option of the app being launched
                    if (container.executablePath.isNotBlank()) {
                        renderer.forceFullscreenWMClass = Paths.get(container.executablePath).name
                    }
                    // Here, Ludashi calls setDriverInfo to use Adrenotools for the compositor
                    // We are not doing that because it caused a race and crash in some games (eg Balatro)
                    // Unless booted from the container - and I didn't know the benefit of custom driver
                    // on the compositor. I may be wrong though.
                }
                // Remove any previous listener before adding a new one (handles key(isPortrait) recreation)
                ui.windowModificationListener?.let {
                    getxServer().windowManager.removeOnWindowModificationListener(it)
                }
                val wmListener = object : WindowManager.OnWindowModificationListener {
                        private fun describeFrameRatingWindow(window: Window): String {
                            return "id=${window.id}, name=${window.name}, class=${window.className}, pid=${window.processId}"
                        }

                        private fun findTopmostApplicationWindow(window: Window): Window? {
                            val children = window.children
                            for (i in children.indices.reversed()) {
                                val child = children[i]
                                if (!child.attributes.isMapped()) continue
                                val topmostInChild = findTopmostApplicationWindow(child)
                                if (topmostInChild != null) return topmostInChild
                                if (child.isApplicationWindow() && child.isRenderable()) {
                                    return child
                                }
                            }
                            return null
                        }

                        private fun refreshTouchTransform() {
                            PluviaApp.touchpadView?.let { view -> view.post { view.refreshTransform() } }
                        }

                        private fun refreshFrameRatingTracking(reason: String) {
                            val rating = ui.frameRating ?: return
                            if (!getxServer().isFlatPresentationEnabled) return
                            val topmost = findTopmostApplicationWindow(getxServer().windowManager.rootWindow)
                            val nextId = topmost?.id ?: -1
                            if (frameRatingWindowId == nextId) return

                            if (topmost == null) {
                                if (frameRatingWindowId != -1) {
                                    Timber.i(
                                        "FrameRating tracking cleared (%s); no topmost application window remains",
                                        reason,
                                    )
                                }
                                frameRatingWindowId = -1
                                runCatching { windowActivity.onTrackedWindow(null, rating.totalFrames, rating.activeMs) }
                                (context as? Activity)?.runOnUiThread {
                                    rating.visibility = View.GONE
                                }
                                return
                            }

                            frameRatingWindowId = nextId
                            runCatching { windowActivity.onTrackedWindow(topmost, rating.totalFrames, rating.activeMs) }
                            Timber.i(
                                "FrameRating tracking attached (%s) to topmost app window %s",
                                reason,
                                describeFrameRatingWindow(topmost),
                            )
                            (context as? Activity)?.runOnUiThread {
                                rating.reset()
                                rating.visibility = View.VISIBLE
                            }
                        }

                        override fun onUpdateWindowContent(window: Window) {
                            if (!xServerState.value.winStarted && window.isApplicationWindow()) {
                                if (shouldShowMouseCursor()) setMouseCursorVisible(true)
                                xServerState.value.winStarted = true
                            }
                            if (!getxServer().isFlatPresentationEnabled) return
                            if (window.isApplicationWindow()) {
                                runCatching { windowActivity.onWindowContent(window) }
                            }
                            if (frameRatingWindowId == -1 && window.isApplicationWindow()) {
                                refreshFrameRatingTracking("content-update")
                            }
                            if (window.id == frameRatingWindowId) {
                                val frameTime = SystemClock.elapsedRealtime()
                                (context as? Activity)?.runOnUiThread {
                                    ui.frameRating?.update(frameTime)
                                }
                            }
                        }

                        override fun onModifyWindowProperty(window: Window, property: Property) {
                            if (window.id == frameRatingWindowId || window.isApplicationWindow()) {
                                refreshFrameRatingTracking("property:${property.nameAsString()}")
                            }
                        }

                        override fun onMapWindow(window: Window) {
                            if (getxServer().isDesktopWindow(window)) refreshTouchTransform()
                            if (LinuxFexHybrid.isEnabled(container)) rememberX64WindowProcess(window)
                            if (window.isApplicationWindow()) runCatching { windowActivity.onWindowMapped(window) }
                            Timber.i(
                                "onMapWindow:" +
                                        "\n\twindowName: ${window.name}" +
                                        "\n\twindowClassName: ${window.className}" +
                                        "\n\tprocessId: ${window.processId}" +
                                        "\n\thasParent: ${window.parent != null}" +
                                        "\n\tchildrenSize: ${window.children.size}",
                            )
                            refreshFrameRatingTracking("map-window")
                            ui.win32AppWorkarounds?.applyWindowWorkarounds(window)
                            onWindowMapped?.invoke(context, window)
                        }

                        override fun onUnmapWindow(window: Window) {
                            if (getxServer().isDesktopWindow(window)) refreshTouchTransform()
                            runCatching { windowActivity.onWindowUnmapped(window) }
                            Timber.i(
                                "onUnmapWindow:" +
                                        "\n\twindowName: ${window.name}" +
                                        "\n\twindowClassName: ${window.className}" +
                                        "\n\tprocessId: ${window.processId}" +
                                        "\n\thasParent: ${window.parent != null}" +
                                        "\n\tchildrenSize: ${window.children.size}",
                            )
                            refreshFrameRatingTracking("unmap-window")
                            startExitWatchForUnmappedGameWindow(window)
                            onWindowUnmapped?.invoke(window)
                        }

                        override fun onChangeWindowZOrder(window: Window) {
                            refreshFrameRatingTracking("z-order")
                        }

                        override fun onUpdateWindowGeometry(window: Window, resized: Boolean) {
                            if (resized && getxServer().isDesktopWindow(window)) refreshTouchTransform()
                            if (window.id == frameRatingWindowId || window.isApplicationWindow()) {
                                refreshFrameRatingTracking(if (resized) "geometry-resize" else "geometry-move")
                            }
                        }
                    }
                getxServer().windowManager.addOnWindowModificationListener(wmListener)
                ui.windowModificationListener = wmListener
                mainRoot.tag = XServerViewReleaseBinding(this, wmListener, screenWidth = screenWidth)

                if (PluviaApp.xEnvironment == null) {
                    // Launch all blocking wine setup operations on a background thread to avoid blocking main thread
                    val setupExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                        Thread(r, "WineSetup-Thread").apply { isDaemon = false }
                    }

                    setupExecutor.submit {
                        try {
                            // guards activateContainer + the wine prefix work below; see requireWineRuntime.
                            requireWineRuntime(container, bootToContainer)
                            BootProgress.start(context)
                            val containerManager = ContainerManager(context)
                            // Configure WinHandler with container's input API settings
                            val handler = getxServer().winHandler
                            if (container.inputType !in 0..3) {
                                container.inputType = PreferredInputApi.BOTH.ordinal
                                container.saveData()
                            }
                            handler.setPreferredInputApi(PreferredInputApi.values()[container.inputType])
                            handler.setDInputMapperType(container.dinputMapperType)
                            handler.setVibrationIntensity(container.getExtra("vibrationIntensity", "100").toIntOrNull() ?: 100)
                            if (container.isDisableMouseInput()) {
                                PluviaApp.touchpadView?.setTouchscreenMouseDisabled(true)
                            } else if (container.isTouchscreenMode()) {
                                PluviaApp.touchpadView?.setTouchscreenMode(true)
                                // Apply per-game gesture configuration
                                val gestureConfig = app.gamenative.data.TouchGestureConfig.fromJson(container.getGestureConfig())
                                PluviaApp.touchpadView?.setGestureConfig(gestureConfig)
                            }
                            Timber.d("WinHandler configured: preferredInputApi=%s, dinputMapperType=0x%02x", PreferredInputApi.values()[container.inputType], container.dinputMapperType)
                            // Timber.d("1 Container drives: ${container.drives}")
                            containerManager.activateContainer(container)
                            // Timber.d("2 Container drives: ${container.drives}")
                            val imageFs = ImageFs.find(context)

                            taskAffinityMask = ProcessHelper.getAffinityMask(container.getCPUList(true)).toShort().toInt()
                            taskAffinityMaskWoW64 = ProcessHelper.getAffinityMask(container.getCPUListWoW64(true)).toShort().toInt()
                            ui.win32AppWorkarounds?.setTaskAffinityMasks(taskAffinityMask, taskAffinityMaskWoW64)
                            containerVariantChanged = hasContainerVariantChanged(container, imageFs)
                            firstTimeBoot = container.getExtra("appVersion").isEmpty() || containerVariantChanged
                            needsUnpacking = container.isNeedsUnpacking
                            Timber.i("First time boot: $firstTimeBoot")

                            val wineVersion = container.wineVersion
                            Timber.i("Wine version is: $wineVersion")
                            val contentsManager = ContentsManager(context)
                            contentsManager.syncContents()
                            Timber.i("Wine info is: " + WineInfo.fromIdentifier(context, contentsManager, wineVersion))
                            xServerState.value = xServerState.value.copy(
                                wineInfo = WineInfo.fromIdentifier(context, contentsManager, wineVersion),
                            )
                            Timber.i("xServerState.value.wineInfo is: " + xServerState.value.wineInfo)
                            Timber.i("WineInfo.MAIN_WINE_VERSION is: " + WineInfo.MAIN_WINE_VERSION)
                            Timber.i("Wine path for wineinfo is " + xServerState.value.wineInfo.path)

                            if (!xServerState.value.wineInfo.isMainWineVersion()) {
                                Timber.i("Settings wine path to: ${xServerState.value.wineInfo.path}")
                                imageFs.setWinePath(xServerState.value.wineInfo.path)
                            } else {
                                imageFs.setWinePath(imageFs.rootDir.path + "/opt/wine")
                            }

                            val onExtractFileListener = if (!xServerState.value.wineInfo.isWin64) {
                                object : OnExtractFileListener {
                                    override fun onExtractFile(destination: File?, size: Long): File? {
                                        return destination?.path?.let {
                                            if (it.contains("system32/")) {
                                                null
                                            } else {
                                                File(it.replace("syswow64/", "system32/"))
                                            }
                                        }
                                    }
                                }
                            } else {
                                null
                            }

                            vkbasaltConfig = buildVkBasaltConfig(
                                effect = container.getExtra("sharpnessEffect", "None"),
                                sharpnessLevel = container.getExtra("sharpnessLevel", "100").toIntOrNull() ?: 100,
                                sharpnessDenoise = container.getExtra("sharpnessDenoise", "100").toIntOrNull() ?: 100,
                            )

                            Timber.i("Doing things once")
                            val envVars = EnvVars()
                            immersiveHooks?.windowsVr?.beforeWineSystemSetup(container)
                            RedistInstallerExtractor.clearCache()
                            RedistComponents.applyForLaunch(container, appId)

                            BootProgress.phase(BootProgress.Phase.WINE_FILES)
                            // Read before the prefix's registry files can be replaced from a template.
                            val systemRegFile = File(container.rootDir, ".wine/system.reg")
                            val computerName = WineComputerName.storedName(systemRegFile)
                            try {
                                runBlocking {
                                    setupWineSystemFiles(
                                        context,
                                        firstTimeBoot,
                                        ui.xServerView!!.getxServer().screenInfo,
                                        xServerState,
                                        container,
                                        containerManager,
                                        envVars,
                                        contentsManager,
                                        onExtractFileListener,
                                        gameSession = !bootToContainer,
                                    )
                                }
                            } finally {
                                // After the registry files are in place, and before anything boots Wine. Also when
                                // setup fails, so the next launch does not read the template's name as the stored one.
                                WineComputerName.keepStoredName(
                                    File(container.rootDir, ".wine/user.reg"),
                                    systemRegFile,
                                    computerName,
                                )
                            }
                            if (isGamescopeSession) {
                                runBlocking {
                                    var lastPercent = -1
                                    GamescopePayload.ensure(context) { progress ->
                                        val percent = (progress * 100).toInt()
                                        if (percent != lastPercent) {
                                            lastPercent = percent
                                            Timber.d("Downloading gamescope payload: $percent%")
                                        }
                                    }
                                }
                            }
                            if (NeuralscaleSettings.enabled(container)) {
                                runCatching { runBlocking { NeuralScalePayload.ensure(context) } }
                                    .onSuccess { payloadDir ->
                                        val filesDir = payloadDir.parentFile ?: context.filesDir
                                        if (NeuralscaleSettings.isNpu(NeuralscaleSettings.effectiveBackend(container, filesDir))) {
                                            NeuralScaleNpu.enable(payloadDir)
                                            if (launchCancel.get()) NeuralScaleNpu.endSession()
                                        }
                                    }
                                    .onFailure {
                                        Timber.w(
                                            it,
                                            "NeuralScale payload unavailable; launching without the upscaler",
                                        )
                                    }
                            }
                            if (xServerState.value.audioDriver == Container.AUDIO_DRIVER_GNAUDIO) {
                                GameNativeAudio.install(context, container, xServerState.value.wineInfo)
                            } else {
                                GameNativeAudio.uninstall(context)
                            }
                            extractArm64ecInputDLLs(context, container) // REQUIRED: Uses updated xinput1_3 main.c from x86_64 build, prevents crashes with 3+ players, avoids need for input shim dlls.
                            extractx86_64InputDlls(context, container)

                            BootProgress.phase(BootProgress.Phase.GRAPHICS)
                            runBlocking {
                                extractGraphicsDriverFiles(
                                    context,
                                    xServerState.value.graphicsDriver,
                                    xServerState.value.dxwrapper,
                                    xServerState.value.dxwrapperConfig!!,
                                    container,
                                    envVars,
                                    firstTimeBoot,
                                    vkbasaltConfig,
                                    sessionDisplay,
                                )
                            }

                            changeWineAudioDriver(xServerState.value.audioDriver, container, ImageFs.find(context))
                            setImagefsContainerVariant(context, container)
                            PluviaApp.xEnvironment = setupXEnvironment(
                                context,
                                appId,
                                execArgs,
                                bootToContainer,
                                testGraphics,
                                diagnostics,
                                debugRun,
                                xServerState,
                                envVars,
                                container,
                                appLaunchInfo,
                                ui.xServerView!!.getxServer(),
                                containerVariantChanged,
                                sessionDisplay,
                                onGameLaunchError,
                                isOffline,
                                immersiveHooks,
                                launchCancel,
                            )
                            if (launchCancel.get()) throw IllegalStateException("Launch exited during setup")

                            // Where DXVK keeps this game's pipeline cache, for the session's compile count.
                            SessionPerfSampler.armStateCache(
                                envVars.get("DXVK_STATE_CACHE_PATH").takeIf {
                                    xServerState.value.dxwrapper.contains("dxvk") && envVars.get("DXVK_STATE_CACHE") != "0"
                                },
                                container.executablePath,
                            )

                            // The game core set and the tuner's repeated-frame input differ by session type.
                            PowerManager.gamescopeSession = sessionDisplay == SessionDisplay.GAMESCOPE
                            // Autostart performance driver after environment is set up
                            PowerManager.autoStart(container.rootDir)

                            // Without the in-app X server no window maps here, so the container
                            // CPU list goes out over the winhandler on the first game content.
                            if (sessionDisplay == SessionDisplay.GAMESCOPE) {
                                val handler = getxServer().winHandler
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    ContainerAffinity.arm(handler, taskAffinityMask, taskAffinityMaskWoW64)
                                }
                            }

                            if (debugRun) {
                                PerfSampler.start(
                                    context,
                                    fpsProvider = fpsProvider,
                                    drives = container.drives,
                                )
                            }

                            // Pin game process to performance cores (CPUs 4-7)
                            container.executablePath
                                .substringAfterLast('/')
                                .substringAfterLast('\\')
                                .takeIf { it.isNotEmpty() }
                                ?.let { name ->
                                    // Remove .exe extension if present, then add it back
                                    val baseName = name.replace(Regex("\\.exe$", RegexOption.IGNORE_CASE), "")
                                    PowerManager.pinGameWithRetry(
                                        processName = "$baseName.exe",
                                        maxRetries = 10,
                                        retryDelayMs = 5000
                                    )
                                    Timber.tag("XServerScreen").i("Initiated CPU pinning for: $baseName.exe")
                                }

                            // Pin Background processes for better performance
                            PowerManager.pinBackgroundProcesses()

                            if (!PluviaApp.isActivityInForeground && !neverSuspend) {
                                PluviaApp.xEnvironment?.onPause()
                                if (manualResumeMode) {
                                    view.post {
                                        PluviaApp.isOverlayPaused = true
                                        Timber.d("Game paused after environment setup while app was backgrounded (manual resume required)")
                                    }
                                } else {
                                    Timber.d("Game paused after environment setup while app was backgrounded")
                                }
                            }
                        } catch (e: Exception) {
                            Timber.e(e, "Error during wine setup operations")
                            try {
                                PluviaApp.xEnvironment?.stopEnvironmentComponents()
                            } catch (cleanupEx: Exception) {
                                Timber.e(cleanupEx, "Error cleaning up environment after setup failure")
                            }
                            runCatching { NeuralScaleNpu.endSession() }
                                .onFailure { Timber.w(it, "Error releasing NPU session after setup failure") }
                            PluviaApp.xEnvironment = null
                            if (!launchCancel.get()) onGameLaunchError?.invoke("Failed to setup wine: ${e.message}")
                        } finally {
                            setupExecutor.shutdown()
                        }
                    }
                }
            }
            PluviaApp.xServerView = xServerView

            val gameHost = FrameLayout(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    portraitGameHostHeight(
                        isPortrait,
                        screenWidth,
                        frameLayout.height,
                        container.screenSize,
                    ),
                )
            }
            frameLayout.addView(gameHost)
            gameHost.addView(xServerView as View)
            (mainRoot.tag as? XServerViewReleaseBinding)?.let { binding ->
                binding.gameHost = gameHost
                val layoutListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    updatePortraitGameHostHeight(
                        gameHost,
                        isPortrait,
                        container.isPortraitBelowCutout,
                        screenWidth,
                        container.screenSize,
                    )
                }
                frameLayout.addOnLayoutChangeListener(layoutListener)
                binding.gameHostLayoutListener = layoutListener
                frameLayout.post {
                    updatePortraitGameHostHeight(
                        gameHost,
                        isPortrait,
                        container.isPortraitBelowCutout,
                        screenWidth,
                        container.screenSize,
                    )
                }
            }
            val touchpadHost = if (isPortrait) gameHost else frameLayout
            touchpadHost.addView(PluviaApp.touchpadView)

            PluviaApp.inputControlsManager = InputControlsManager(context)
            RadialMenuCoordinator.install(
                context = context,
                host = mainRoot,
                anchor = view,
                container = container,
                xServer = xServerView.getxServer(),
                showKeyboard = showSoftKeyboard,
                openQuickMenu = { ui.showQuickMenu = true },
                onSettingsVisibilityChanged = { visible ->
                    ui.keepPausedForEditor = visible
                    if (!visible) resumeIfAllowedAfterOverlay()
                },
            )

            // Store the loaded profile for auto-show logic later (declared outside apply block)
            var loadedProfile: ControlsProfile? = null

            // Create InputControlsView and add to FrameLayout
            val icView = InputControlsView(context).apply {
                // Configure InputControlsView
                setXServer(xServerView.getxServer())
                setTouchpadView(PluviaApp.touchpadView)
                setGyroSettings(GyroSettings.fromContainer(container))
                setGyroOverlaySuppressed(gyroOverlaySuppressed)

                // Load profile for this container
                val manager = PluviaApp.inputControlsManager
                val profiles = manager?.getProfiles(false) ?: listOf()
                PrefManager.init(context)

                if (profiles.isNotEmpty()) {
                    // Check if container has a custom profile associated
                    val profileIdStr = container.getExtra("profileId", "0")
                    val profileId = profileIdStr.toIntOrNull() ?: 0
                    Timber.d("=== Profile Loading Start ===")
                    Timber.d("Container: ${container.name}, ProfileID from extra: $profileId")

                    val customProfile = if (profileId != 0) manager?.getProfile(profileId) else null

                    val targetProfile = if (customProfile != null) {
                        // Use the custom profile associated with this container
                        Timber.d("Using CUSTOM profile: ${customProfile.name} (ID: ${customProfile.id})")
                        customProfile
                    } else {
                        // Use Profile 0 (Physical Controller Default) as fallback
                        val fallback = manager?.getProfile(0) ?: profiles.getOrNull(2) ?: profiles.first()
                        Timber.d("Using DEFAULT profile: ${fallback.name} (ID: ${fallback.id})")
                        fallback
                    }
                    Timber.d("Profile loaded successfully: ${targetProfile.name}")

                    // Load controllers for this profile
                    val controllers = targetProfile.loadControllers()
                    Timber.d("Controllers loaded: ${controllers.size} controller(s)")
                    controllers.forEachIndexed { index, controller ->
                        Timber.d("  [$index] ID: ${controller.id}, Name: ${controller.name}, Bindings: ${controller.controllerBindingCount}")
                    }

                    Timber.d("=== Profile Loading Complete ===")
                    setProfile(targetProfile)
                    PluviaApp.radialMenuCoordinator?.setProfile(targetProfile)

                    val radialMenuCoordinator = PluviaApp.radialMenuCoordinator
                    ui.physicalControllerHandler = PhysicalControllerHandler(
                        targetProfile,
                        xServerView.getxServer(),
                        gameBack,
                        onShowKeyboard = {
                            PluviaApp.inputControlsView?.triggerShowKeyboard()
                        },
                        onRadialMenuButtonStateChanged = radialMenuCoordinator?.let { coordinator ->
                            { isDown, commit -> coordinator.onRadialMenuButtonStateChanged(isDown, commit) }
                        },
                        onRadialMenuVectorChanged = radialMenuCoordinator?.let { it::onRadialMenuVectorChanged },
                        onGyroModifierChanged = { source, pressed ->
                            setGyroModifierPressed(source, pressed)
                        },
                        gyroStickMixer = { binding, isDown, offset, sourceKeyCode ->
                            updatePhysicalStickAndGetMixedValue(binding, isDown, offset, sourceKeyCode)
                        },
                        onMouseMovementChanged = { source, moving -> setPhysicalMouseMoving(source, moving) },
                    )
                    radialMenuCoordinator?.bindPhysicalControllerHandler(ui.physicalControllerHandler)

                    // Steam Controller (2026 "Triton") driver over BLE. Opt-in (Settings) and only once the
                    // Bluetooth permissions are actually granted, so anyone without the hardware pays nothing: no
                    // BLE scan, no overlay views, no rumble tap — and no chance of a permission throw reaching this
                    // block, which sits outside the launch try. Loads this container's per-game ScConfig (action
                    // sets / layers / mode-shift) if one exists, else TritonMapper's default profile.
                    sc.mapper?.stop()
                    if (PrefManager.steamControllerEnabled &&
                        app.gamenative.steamcontroller.TritonBle.hasPermissions(context)
                    ) runCatching {
                        val scConfig = app.gamenative.steamcontroller.ScConfigStore.forKey(
                            context, appId,
                        )
                        // Step-6 menu HUD overlay (radial/touch ring/grid). Added above the game render; fail-safe so a
                        // UI issue can't block the controller. Falls back to a no-op overlay if attach fails.
                        val scMenuOverlay = runCatching {
                            app.gamenative.steamcontroller.ScMenuOverlayView(context).also { ov ->
                                // Resolve each menu's placement/size at draw time, per-menu (keyed by appId + menuId),
                                // falling back to the whole-HUD per-game/global placement. reload() refreshes it live.
                                ov.gameKey = appId
                                gameHost.addView(
                                    ov,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    ),
                                )
                            }
                        }.getOrNull() ?: app.gamenative.steamcontroller.NoOpScMenuOverlay
                        // Split-trackpad on-screen keyboard overlay (toggled by SHOW_KEYBOARD / the Steam button).
                        val scKeyboardOverlay = runCatching {
                            app.gamenative.steamcontroller.ScKeyboardOverlayView(context).also { kv ->
                                kv.setLayout(app.gamenative.steamcontroller.ScOverlayStore.forKeyboard(context, appId))
                                gameHost.addView(
                                    kv,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    ),
                                )
                            }
                        }.getOrNull() ?: app.gamenative.steamcontroller.NoOpScKeyboardOverlay
                        // Bridge: lets the BLE controller open + navigate the QuickMenu / in-game editors. The Triton
                        // isn't an Android input device, so we open the menu via the same back action physical pads use
                        // and inject focus-nav keys (DPAD/CENTER) / a back-press into Compose on the main thread.
                        val scMainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                        val scCursor = app.gamenative.ui.component.dialog.ScCursorController(context)
                        val scUiBridge = object : app.gamenative.steamcontroller.ScUiBridge {
                            override fun isMenuCapturing(): Boolean =
                                ui.showQuickMenu || ui.keepPausedForEditor || ui.showElementEditor || ui.isEditMode
                            override fun openQuickMenu() {
                                scMainHandler.post { if (!ui.showQuickMenu) gameBack() }
                            }
                            override fun moveCursor(dx: Int, dy: Int) {
                                scMainHandler.post {
                                    // Only draw the nav cursor while a menu/editor is capturing; otherwise a stray move
                                    // (or a leftover dot) must not attach to the game view. Detach on any out-of-capture move.
                                    if (!isMenuCapturing()) { scCursor.detach(); return@post }
                                    scCursor.move(app.gamenative.ui.component.dialog.ScNavDialogStack.topView() ?: view, dx, dy)
                                }
                            }
                            override fun cursorTap() {
                                scMainHandler.post {
                                    if (!isMenuCapturing()) { scCursor.detach(); return@post }
                                    scCursor.tap(app.gamenative.ui.component.dialog.ScNavDialogStack.topView() ?: view)
                                }
                            }
                            override fun hideCursor() { scMainHandler.post { scCursor.detach() } }
                            override fun nav(key: app.gamenative.steamcontroller.ScNavKey) {
                                scMainHandler.post {
                                    val act = context as? ComponentActivity ?: return@post
                                    val now = android.os.SystemClock.uptimeMillis()
                                    // SC settings dialogs each live in their OWN window (Compose Dialog/AlertDialog), so
                                    // nav events must go to the top open dialog's view, not the main Compose view. Falls
                                    // back to the main view (`view`) for the QuickMenu, which is in the main window.
                                    val target = app.gamenative.ui.component.dialog.ScNavDialogStack.topView() ?: view
                                    if (key == app.gamenative.steamcontroller.ScNavKey.BACK) {
                                        // Close the top dialog via its own dismiss (a synthetic KEYCODE_BACK does NOT reach
                                        // a Compose dialog's onDismissRequest); fall back to the activity back for the menu.
                                        if (!app.gamenative.ui.component.dialog.ScNavDialogStack.back()) {
                                            act.onBackPressedDispatcher.onBackPressed()
                                        }
                                        return@post
                                    }
                                    val code = when (key) {
                                        app.gamenative.steamcontroller.ScNavKey.UP -> KeyEvent.KEYCODE_DPAD_UP
                                        app.gamenative.steamcontroller.ScNavKey.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
                                        app.gamenative.steamcontroller.ScNavKey.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
                                        app.gamenative.steamcontroller.ScNavKey.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
                                        // Bumpers -> tab prev/next; the command picker listens for L1/R1 to flip tabs.
                                        app.gamenative.steamcontroller.ScNavKey.TAB_PREV -> KeyEvent.KEYCODE_BUTTON_L1
                                        app.gamenative.steamcontroller.ScNavKey.TAB_NEXT -> KeyEvent.KEYCODE_BUTTON_R1
                                        app.gamenative.steamcontroller.ScNavKey.HELP -> KeyEvent.KEYCODE_BUTTON_Y // Y = Help
                                        app.gamenative.steamcontroller.ScNavKey.CLOSE -> KeyEvent.KEYCODE_BUTTON_START // Start = close editor
                                        app.gamenative.steamcontroller.ScNavKey.ALT -> KeyEvent.KEYCODE_BUTTON_X // X = keyboard backspace
                                        // Triggers -> zoom in/out; the overlay placement editor listens for these to resize.
                                        app.gamenative.steamcontroller.ScNavKey.ZOOM_IN -> KeyEvent.KEYCODE_ZOOM_IN
                                        app.gamenative.steamcontroller.ScNavKey.ZOOM_OUT -> KeyEvent.KEYCODE_ZOOM_OUT
                                        else -> KeyEvent.KEYCODE_DPAD_CENTER  // SELECT
                                    }
                                    // Compose's focus system does its own DPAD focus traversal + DPAD_CENTER activation,
                                    // independent of Android View focus (unlike Activity.dispatchKeyEvent, which routes to
                                    // the focused game SurfaceView and never reaches Compose).
                                    target.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
                                    target.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
                                }
                            }
                        }
                        sc.mapper = app.gamenative.steamcontroller.TritonMapper(
                            context,
                            xServerView.getxServer(),
                            scConfig,
                            scMenuOverlay,
                            scKeyboardOverlay,
                            configKey = appId,
                            uiBridge = scUiBridge,
                        )
                        sc.mapper?.start()
                    }.onFailure {
                        Timber.e(it, "Steam Controller startup failed; continuing without it")
                        runCatching { sc.mapper?.stop() }
                        sc.mapper = null
                    }

                    // Store profile for auto-show logic
                    loadedProfile = targetProfile
                }

                // Set overlay opacity from preferences if needed
                val opacity = PrefManager.getFloat("controls_opacity", InputControlsView.DEFAULT_OVERLAY_OPACITY)
                setOverlayOpacity(opacity)

                // Set container-level shooter mode
                setContainerShooterMode(container.isShooterMode)
                setShooterModeConfig(ui.currentShooterConfig)
            }
            PluviaApp.inputControlsView = icView

            // Wire SHOW_KEYBOARD binding callback for overlay control buttons
            icView.setShowKeyboardCallback {
                showSoftKeyboard(icView, "onscreen_keyboard_enabled_from_binding")
            }
            PluviaApp.radialMenuCoordinator?.bindInputControlsView(icView)

            xServerView.getxServer().winHandler.setInputControlsView(PluviaApp.inputControlsView)

            // Add InputControlsView (portrait: inside fixed-height container at bottom; landscape: overlay)
            if (isPortrait) {
                val controlsContainer = FrameLayout(context).apply {
                    setBackgroundColor(Color.BLACK)
                }
                mainRoot.addView(controlsContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, controlsHeightPortrait))
                controlsContainer.addView(icView)
            } else {
                frameLayout.addView(icView)
            }
            val configuredExternalMode = ExternalDisplayInputController.fromConfig(container.externalDisplayMode)
            val swapEnabled = container.isExternalDisplaySwap

            val overlay = SwapInputOverlayView(context, xServerView.getxServer()).apply {
                visibility = View.GONE
                setMode(ExternalDisplayInputController.Mode.OFF)
            }
            frameLayout.addView(overlay)
            ui.swapInputOverlay = overlay

            val externalDisplayController =
                if (!swapEnabled && configuredExternalMode != ExternalDisplayInputController.Mode.OFF) {
                    ExternalDisplayInputController(
                        context = context,
                        xServer = xServerView.getxServer(),
                        touchpadViewProvider = { PluviaApp.touchpadView },
                        containerRootProvider = { container.rootDir },
                        hudSourceProvider = { PluviaApp.xServerView as? View },
                    ).apply {
                        setMode(configuredExternalMode)
                        start()
                    }
                } else {
                    null
                }

            val swapController =
                if (swapEnabled) {
                    val surfaceBg = ContextCompat.getColor(context, R.color.external_display_surface_background)
                    ExternalDisplaySwapController(
                        context = context,
                        xServerViewProvider = { xServerView as? View },
                        internalGameHostProvider = { gameHost },
                        onGameOnExternalChanged = { gameOnExternal ->
                            if (gameOnExternal) {
                                PluviaApp.touchpadView?.setBackgroundColor(surfaceBg)
                                when (configuredExternalMode) {
                                    ExternalDisplayInputController.Mode.KEYBOARD,
                                    ExternalDisplayInputController.Mode.HYBRID,
                                    -> {
                                        overlay.visibility = View.VISIBLE
                                        overlay.setMode(configuredExternalMode)
                                    }
                                    else -> {
                                        overlay.visibility = View.GONE
                                        overlay.setMode(ExternalDisplayInputController.Mode.OFF)
                                    }
                                }
                            } else {
                                PluviaApp.touchpadView?.setBackgroundColor(Color.TRANSPARENT)
                                overlay.visibility = View.GONE
                                overlay.setMode(ExternalDisplayInputController.Mode.OFF)
                            }
                        },
                    ).apply {
                        setSwapEnabled(true)
                        start()
                    }
                } else {
                    null
                }
            mainRoot.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}

                override fun onViewDetachedFromWindow(v: View) {
                    externalDisplayController?.stop()
                    swapController?.stop()
                }
            })
            // Don't call hideInputControls() here - let the auto-show logic below handle visibility
            // so that the view gets measured/laid out and has valid dimensions for element loading

            // Auto-show on-screen controls after the view has been laid out and has proper dimensions
            icView.post {
                Timber.d("Auto-show logic running - view dimensions: ${icView.width}x${icView.height}")
                loadedProfile?.let { profile ->
                    // Load elements if not already loaded (view has dimensions now)
                    if (!profile.isElementsLoaded) {
                        Timber.d("Loading profile elements for auto-show")
                        profile.loadElements(icView)
                    }

                    // Only auto-show if profile has on-screen elements
                    Timber.d("Profile has ${profile.elements.size} elements loaded")
                    if (profile.elements.isNotEmpty()) {
                        // Check for ACTUAL physically connected controllers, not just saved bindings
                        val controllerManager = ControllerManager.getInstance()
                        controllerManager.scanForDevices()
                        val hasPhysicalController = controllerManager.getDetectedDevices().isNotEmpty()

                        // Determine if controls should be shown based on priority:
                        // 1. If touchscreen mode is true → always hide
                        // 2. Else if physical controller detected → hide
                        // 3. Else if physical mouse/keyboard detected → hide
                        // 4. Else → show
                        val shouldShowControls = when {
                            container.isTouchscreenMode -> false
                            ui.hasPhysicalController -> false
                            ui.hasPhysicalKeyboard || ui.hasPhysicalMouse -> false
                            else -> true
                        }

                        if (shouldShowControls) {
                            Timber.d("Auto-showing onscreen controls")
                            showInputControls(profile, xServerView.getxServer().winHandler, container)
                            ui.areControlsVisible = true
                        } else {
                            Timber.d("Hiding onscreen controls")
                            hideInputControls()
                            ui.areControlsVisible = false
                        }
                    } else {
                        Timber.w("Profile has no elements - cannot auto-show controls")
                    }
                }
            }
            ui.frameRating = FrameRating(context)
            ui.frameRating?.setVisibility(View.GONE)

            if (isX11Display) {
                // X11 arm: the renderer's present callbacks tick this widget (unchanged).
                xServerView.renderer.setFrameRating(ui.frameRating)
            } else {
                // Gamescope arm: the renderer never presents under gamescope, so the daemon's per-published-frame
                // upcall ticks this widget instead — register it with the integration object that owns that
                // upcall.
                GameNativeDrm.setFrameRating(ui.frameRating)
                // The game's window maps on gamescope's Xwayland, never on this X server, so the
                // daemon's published frames are what says the game is showing content (see
                // GameNativeDrm.GAME_CONTENT_FRAMES); record it as the game's window for game_exited.
                // Every frame the counter holds is the game's, so all of them are attributed to it.
                val exeName = runCatching { Paths.get(container.executablePath).fileName?.toString() }.getOrNull().orEmpty()
                GameNativeDrm.gameContentListener = {
                    runCatching { windowActivity.onGamescopeContent(exeName, 0L, 0L) }
                }
            }

            if (ui.isPerformanceHudEnabled) {
                frameLayout.post {
                    updatePerformanceHud(true)
                }
            }

            if (container.isDisableMouseInput){
                PluviaApp.touchpadView?.setTouchscreenMouseDisabled(true);
            }

            mainRoot

            // } else {
            //     Log.d("XServerScreen", "Creating XServerView without creating XServer")
            //     xServerView = XServerView(context, PluviaApp.xServer)
            // }
            // xServerView
        },
        update = { view ->
            ui.gameRoot = view
            val binding = view.tag as? XServerViewReleaseBinding
            val gameHost = binding?.gameHost
            if (binding != null && gameHost != null) {
                updatePortraitGameHostHeight(
                    gameHost,
                    isPortrait,
                    container.isPortraitBelowCutout,
                    binding.screenWidth,
                    container.screenSize,
                )
            }
        },
        onRelease = { view ->
            PluviaApp.inputControlsView?.setGyroForeground(false)
            ui.gameRoot = null
            removePerformanceHud()
            ui.performanceHudHost = null
            shouldTrackDisplayedFrames.set(false)
            ShmFramePacer.setFrameRateLimit(0)

            // FrameRating teardown (gamescope)
            if (!isX11Display) {
                GameNativeDrm.gameContentListener = null
                GameNativeDrm.setFrameRating(null)
                ContainerAffinity.disarm()
            }

            // A view released without exit() (the activity-destroyed fallback, a restart) still ends
            // the session, so the panel listener goes with it; exit() calls this too, harmlessly.
            releasePanelRefreshListener()

            val releaseBinding = view.tag as? XServerViewReleaseBinding
            releaseBinding?.let { binding ->
                // Remove the WindowManager listener associated with the released AndroidView.
                binding.xServerView.renderer.setOnFrameRenderedListener(null)

                // FrameRating teardown (x11)
                if (isX11Display) {
                    binding.xServerView.renderer.setFrameRating(null)
                }

                binding.xServerView.getxServer().windowManager.removeOnWindowModificationListener(binding.windowModificationListener)
                binding.gameHostLayoutListener?.let { listener ->
                    (binding.gameHost?.parent as? View)?.removeOnLayoutChangeListener(listener)
                }
                if (PluviaApp.xServerView === binding.xServerView) {
                    PluviaApp.xServerView = null
                }
            }
            view.tag = null
        },
    )
        }

        // Click highlight overlay (gesture overhaul)
        if (ui.currentGestureConfig.showClickHighlight && clickHighlightPoints.isNotEmpty()) {
            app.gamenative.ui.component.ClickHighlightOverlay(points = clickHighlightPoints)
        }

        // Debug gesture name overlay (gesture overhaul)
        if (ui.currentGestureConfig.showGestureDebugOverlay && ui.debugGestureName.isNotEmpty()) {
            LaunchedEffect(ui.debugGestureKey) {
                kotlinx.coroutines.delay(1200)
                ui.debugGestureName = ""
            }
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 48.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                androidx.compose.material3.Text(
                    text = ui.debugGestureName,
                    color = androidx.compose.ui.graphics.Color.White,
                    fontSize = 18.sp,
                    modifier = Modifier
                        .background(
                            androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        // Floating toolbar for edit mode (always visible in edit mode)
        if (ui.isEditMode && ui.areControlsVisible) {
            EditModeToolbar(
                onAdd = {
                    if (PluviaApp.inputControlsView?.addElement() == true) {
                        // Element was added, refresh the view
                        PluviaApp.inputControlsView?.invalidate()
                    }
                },
                onEdit = {
                    val selectedElement = PluviaApp.inputControlsView?.getSelectedElement()
                    if (selectedElement != null) {
                        ui.elementToEdit = selectedElement
                        ui.showElementEditor = true
                    }
                },
                onDelete = {
                    PluviaApp.inputControlsView?.removeElement()
                },
                onSave = {
                    // Save profile changes
                    PluviaApp.inputControlsView?.profile?.save()
                    PluviaApp.inputControlsView?.onControlsProfileContentChanged(false)
                    // Clear snapshot since changes were accepted
                    ui.elementPositionsSnapshot = emptyMap()
                    // Exit edit mode
                    ui.isEditMode = false
                    PluviaApp.inputControlsView?.setEditMode(false)
                    // Force redraw on next frame to ensure grid is removed
                    PluviaApp.inputControlsView?.post {
                        PluviaApp.inputControlsView?.invalidate()
                    }
                    ui.keepPausedForEditor = false
                    resumeIfAllowedAfterOverlay()
                },
                onClose = {
                    // Restore element positions from snapshot (cancel behavior)
                    if (ui.elementPositionsSnapshot.isNotEmpty()) {
                        ui.elementPositionsSnapshot.forEach { (element, position) ->
                            element.setX(position.first)
                            element.setY(position.second)
                        }
                        ui.elementPositionsSnapshot = emptyMap()
                    }

                    // Exit edit mode without saving
                    ui.isEditMode = false
                    PluviaApp.inputControlsView?.setEditMode(false)
                    // Force redraw on next frame to ensure grid is removed
                    PluviaApp.inputControlsView?.post {
                        PluviaApp.inputControlsView?.profile?.loadElements(PluviaApp.inputControlsView)
                        PluviaApp.inputControlsView?.profile?.save()
                        PluviaApp.inputControlsView?.invalidate()
                    }
                    ui.keepPausedForEditor = false
                    resumeIfAllowedAfterOverlay()
                },
            )
        }

        QuickMenu(
            isVisible = ui.showQuickMenu,
            onDismiss = dismissOverlayMenu,
            onItemSelected = onQuickMenuItemSelected,
            renderer = ui.xServerView?.renderer as? VulkanRenderer,
            glRenderer = ui.xServerView?.renderer as? GLRenderer,
            container = container,
            isGamescopeSession = isGamescopeSession,
            wineProcesses = ui.quickMenuWineProcesses,
            isWineProcessesLoading = ui.quickMenuWineProcessesLoading,
            onToolsVisibilityChanged = { ui.quickMenuToolsVisible = it },
            onEndWineProcess = { process ->
                val killed = runCatching {
                    ProcessHelper.killProcess(process.pid)
                }.onFailure { error ->
                    Timber.w(error, "Failed to kill Wine process pid=%d", process.pid)
                }.isSuccess

                if (killed) {
                    ui.quickMenuWineProcesses = ui.quickMenuWineProcesses.filterNot { it.pid == process.pid }
                }
            },
            performance = PerformanceQuickMenuState(
                hudEnabled = ui.isPerformanceHudEnabled,
                hudConfig = ui.performanceHudConfig,
                fpsLimiterEnabled = fpsLimiterEnabled,
                fpsLimiterTarget = fpsLimiterTarget,
                fpsLimiterMax = ui.detectedMaxRefreshRateHz,
                onHudConfigChanged = ::applyPerformanceHudConfig,
                onFpsLimiterEnabledChanged = ::applyFpsLimiterEnabled,
                onFpsLimiterChanged = ::applyFpsLimiterTarget,
            ),
            hasPhysicalController = ui.hasPhysicalController,
            isSteamControllerLive = sc.isLive,
            isTouchscreenModeActive = ui.isTouchscreenModeActive,
            onTouchGestureSettingsClick = {
                ui.currentGestureConfig = app.gamenative.data.TouchGestureConfig.fromJson(container.gestureConfig)
                ui.showTouchGestureDialog = true
            },
            isShooterModeActive = ui.isShooterModeActive,
            onShooterModeSettingsClick = {
                ui.currentShooterConfig = ShooterModeConfig.fromJson(container.shooterConfig)
                ui.showShooterModeDialog = true
            },
            activeToggleIds = buildSet {
                if (ui.areControlsVisible) add(QuickMenuAction.INPUT_CONTROLS)
                if (ui.isTouchscreenModeActive) add(QuickMenuAction.TOUCHSCREEN_MODE)
                if (ui.isShooterModeActive) add(QuickMenuAction.SHOOTER_MODE)
                if (ui.isDisableMouseInput) add(QuickMenuAction.DISABLE_MOUSE)
            },
            // LSFG hot-reload (tab only visible when enabled in container settings)
            lsfg = LsfgQuickMenuState(
                isAvailable = isLsfgAvailable,
                multiplier = lsfgMultiplier,
                flowScale = lsfgFlowScale,
                performanceMode = lsfgPerformanceMode,
                onMultiplierChanged = ::applyLsfgMultiplier,
                onFlowScaleChanged = ::applyLsfgFlowScale,
                onPerformanceModeChanged = ::applyLsfgPerformanceMode,
            ),
            onRequestOpen = { ui.showQuickMenu = true },
            // Immersive tab (tab only visible when hosted by ImmersiveXrActivity)
            immersiveHooks = immersiveHooks,
            onAnimationComplete = { isMenuVisible ->
                if (isMenuVisible) {
                    // An invite dialog the game asked for must not suspend it -- the game has to
                    // keep running to receive the peer that's joining.
                    if (!SteamInviteState.openedForGameRequest) pauseForOverlayIfAllowed()
                } else {
                    SteamInviteState.openedForGameRequest = false
                    if (ui.shouldForceResumeOnMenuClose) {
                        forceResumeIfSuspended()
                        ui.shouldForceResumeOnMenuClose = false
                    } else if (sc.isLive && !ui.keepPausedForEditor && !isExiting.get()) {
                        // A BLE Steam Controller can't press the manual-resume button (it isn't an Android input
                        // device), so closing the menu with it would otherwise leave the game stuck paused. The
                        // controller user closing the menu = ready to play, so resume regardless of manual policy.
                        // Skip while exiting — EXIT_GAME already resumed + began teardown; a second onResume() here
                        // (fired by the close animation) races the teardown and can freeze the app.
                        forceResumeIfSuspended()
                    } else if (!ui.keepPausedForEditor) {
                        resumeIfAllowedAfterOverlay()
                    }
                }
            },
        )

        if (ui.showQuickMenu && PrefManager.showControllerDebugMenu) {
            ControllerSlotStatusOverlay(
                container = container,
                areControlsVisible = ui.areControlsVisible,
                refreshKey = ui.controllerSlotStatusVersion,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp),
            )
        }

        if (manualResumeMode && PluviaApp.isOverlayPaused && !ui.showQuickMenu && !ui.keepPausedForEditor) {
            ManualResumeOverlay(onResume = ::resumeFromManualButton, immersive = immersiveHooks != null)
        }
    }

    // Element Editor Dialog
    if (ui.showElementEditor && ui.elementToEdit != null && PluviaApp.inputControlsView != null) {
        app.gamenative.ui.component.dialog.ElementEditorDialog(
            element = ui.elementToEdit!!,
            view = PluviaApp.inputControlsView!!,
            onDismiss = {
                ui.showElementEditor = false
                // Keep edit mode active so user can edit other elements
            },
            onSave = {
                ui.showElementEditor = false
                // Keep edit mode active so user can edit other elements
            }
        )
    }

    // Touch Gesture Settings Dialog
    if (ui.showTouchGestureDialog) {
        app.gamenative.ui.component.dialog.TouchGestureSettingsDialog(
            gestureConfig = ui.currentGestureConfig,
            onDismiss = { ui.showTouchGestureDialog = false },
            onSave = { newConfig ->
                ui.currentGestureConfig = newConfig
                container.setGestureConfig(newConfig.toJson())
                container.saveData()
                PluviaApp.touchpadView?.setGestureConfig(newConfig)
                applyMouseCursorVisibility()
                ui.showTouchGestureDialog = false
            },
        )
    }

    GameKeyboardRequestHost(ui, view, showSoftKeyboard)

    if (ui.showShooterModeDialog) {
        app.gamenative.ui.component.dialog.ShooterModeSettingsDialog(
            shooterConfig = ui.currentShooterConfig,
            defaultJoystickOpacity = PrefManager.getFloat(
                "controls_opacity",
                InputControlsView.DEFAULT_OVERLAY_OPACITY,
            ),
            onDismiss = { ui.showShooterModeDialog = false },
            onSave = { newConfig ->
                ui.currentShooterConfig = newConfig
                container.setShooterConfig(newConfig.toJson())
                container.saveData()
                PluviaApp.inputControlsView?.setShooterModeConfig(newConfig)
                ui.showShooterModeDialog = false
            },
        )
    }

    if (showPlayingBlockedDialog) {
        val remoteName = playingBlockedRemoteName ?: stringResource(R.string.main_app_running_unknown_game)
        ThemedAlertDialog(
            onDismissRequest = {},
            title = { Text(text = stringResource(R.string.main_app_running_title)) },
            text = { Text(text = stringResource(R.string.main_app_running_message, remoteName)) },
            confirmButton = {
                TextButton(onClick = {
                    showPlayingBlockedDialog = false
                    playingBlockedRemoteName = null
                    SteamService.clearPlayingConflict()
                    scope.launch {
                        SteamService.kickPlayingSession(onlyGame = true)
                    }
                }) {
                    Text(text = stringResource(R.string.main_play_anyway))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showPlayingBlockedDialog = false
                    playingBlockedRemoteName = null
                    exit(ui.xServerView?.getxServer()?.winHandler, ui.frameRating, currentAppInfo, container, appId, onExit, navigateBack, "playing_blocked")
                }) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
        )
    }

    steamHostFailure?.let { message ->
        val closeSession = {
            steamHostFailure = null
            exit(ui.xServerView?.getxServer()?.winHandler, ui.frameRating, currentAppInfo, container, appId, onExit, navigateBack, "steamhost_failed")
        }
        MessageDialog(
            visible = true,
            onDismissRequest = closeSession,
            onDismissClick = closeSession,
            dismissBtnText = stringResource(R.string.ok),
            title = stringResource(R.string.library_source_steam),
            message = message,
        )
    }

    // Physical Controller bindings editor or stick settings page
    if (ui.physicalControllerDialogMode != PHYSICAL_CONTROLLER_DIALOG_NONE) {
        // Get profile from container settings, not from InputControlsView
        // (InputControlsView.profile is null when on-screen controls are hidden)
        val manager = PluviaApp.inputControlsManager ?: InputControlsManager(context)
        val profile = try {
            ControlProfileService.ensureWorkingProfile(context, container, manager)
        } catch (e: Exception) {
            Timber.e(e, "Failed to create working controls profile for ${container.name}")
            null
        }

        if (profile != null) {
            when (ui.physicalControllerDialogMode) {
                PHYSICAL_CONTROLLER_DIALOG_BINDINGS -> {
                    androidx.compose.ui.window.Dialog(
                        onDismissRequest = {
                            ui.physicalControllerDialogMode = PHYSICAL_CONTROLLER_DIALOG_NONE
                            ui.keepPausedForEditor = false
                            resumeIfAllowedAfterOverlay()
                        }
                    ) {
                        androidx.compose.foundation.layout.Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.95f))
                        ) {
                            app.gamenative.ui.component.dialog.PhysicalControllerConfigSection(
                                profile = profile,
                                onDismiss = {
                                    ui.physicalControllerDialogMode = PHYSICAL_CONTROLLER_DIALOG_NONE
                                    ui.keepPausedForEditor = false
                                    resumeIfAllowedAfterOverlay()
                                },
                                onSave = {
                                    // Ensure controllersLoaded is true before saving
                                    // (addController sets the flag even if controller already exists)
                                    profile.addController("*")

                                    // Save profileId to container so it persists across launches
                                    container.putExtra("profileId", profile.id.toString())
                                    container.saveData()

                                    profile.loadControllers()

                                    // Keep gyro and binding inspection on the reloaded profile without
                                    // unintentionally showing controls that were hidden for a controller.
                                    PluviaApp.inputControlsView?.setProfilePreservingOverlayVisibility(profile)
                                    PluviaApp.radialMenuCoordinator?.setProfile(profile)
                                    ui.physicalControllerDialogMode = PHYSICAL_CONTROLLER_DIALOG_NONE
                                    ui.keepPausedForEditor = false
                                    resumeIfAllowedAfterOverlay()
                                }
                            )
                        }
                    }
                }

                PHYSICAL_CONTROLLER_DIALOG_SETTINGS -> {
                    app.gamenative.ui.component.dialog.PhysicalControllerSettingsDialog(
                        profile = profile,
                        onDismiss = {
                            ui.physicalControllerDialogMode = PHYSICAL_CONTROLLER_DIALOG_NONE
                        },
                        onSave = saveSettings@{
                            if (!profile.save()) {
                                Timber.e("Failed to save physical controller stick settings for ${profile.name}")
                                return@saveSettings false
                            }
                            PluviaApp.inputControlsView?.setProfilePreservingOverlayVisibility(profile)
                            PluviaApp.radialMenuCoordinator?.setProfile(profile)
                            ui.physicalControllerDialogMode = PHYSICAL_CONTROLLER_DIALOG_NONE
                            true
                        },
                    )
                }
            }
        }
    }

    // Steam Controller live editors (from the QuickMenu CONTROLLER tab). Each persists via ScConfigStore /
    // ScTuningStore and calls TritonMapper.reload() so the change applies to the running game with no relaunch.
    // The dialogs are extracted into their own composable: XServerScreen is a huge function at the ART bytecode
    // verifier's size limit (a VerifyError crashes launch when it grows), so editor UI must live outside this method.
    ScLiveEditorDialogs(
        appId = appId,
        sc = sc,
        onFullDismiss = {
            ui.keepPausedForEditor = false
            runCatching { sc.mapper?.reload() }
            // A BLE Steam Controller can't press the manual-resume button, so force-resume for SC sessions (otherwise
            // closing an editor in manual-suspend policy would leave the game stuck paused).
            if (sc.isLive) forceResumeIfSuspended() else resumeIfAllowedAfterOverlay()
        },
        // Back from the SC hub returns to the QuickMenu (not the game): keep paused, show the QuickMenu again.
        onRootBack = { ui.keepPausedForEditor = false; ui.showQuickMenu = true },
    )

    // var ranSetup by rememberSaveable { mutableStateOf(false) }
    // LaunchedEffect(lifecycleOwner) {
    //     if (!ranSetup) {
    //         ranSetup = true
    //
    //
    //     }
    // }
}

/**
 * The Steam Controller live-editor dialogs surfaced from the in-game QuickMenu: a single root hub that lists the
 * editors (Bindings / Labels / Touchpad / Overlay) plus the sub-editor dialogs themselves. Extracted out of the
 * giant [XServerScreen] composable because that method sits at the ART bytecode verifier's size limit — growing it
 * (e.g. adding controller-nav focus handling here) trips a `VerifyError` that crashes on launch.
 *
 * Navigation model: opening a sub-editor from the hub sets [ScSessionState.returnToRoot]; the sub-editor's dismiss then reopens
 * the hub (back ONE level, staying paused + applying edits live) instead of resuming the game via [onFullDismiss].
 * The hub itself requests initial focus so d-pad/stick nav has a starting control (otherwise the list looks
 * un-navigable and must be touch-picked).
 */
@Composable
private fun ScLiveEditorDialogs(
    appId: String,
    sc: app.gamenative.steamcontroller.ScSessionState,
    onFullDismiss: () -> Unit,
    /** Back from the ROOT hub → reopen the QuickMenu (not resume the game). */
    onRootBack: () -> Unit,
) {
    // Close a sub-editor opened from the SC root hub: if we came from the hub, reopen it (back ONE level, stay
    // paused, apply edits live); otherwise (opened directly) fall through to the full resume.
    val scSubEditorDismiss: (close: () -> Unit) -> Unit = { close ->
        close()
        if (sc.returnToRoot) {
            sc.returnToRoot = false
            runCatching { sc.mapper?.reload() }
            sc.showRoot = true
        } else {
            onFullDismiss()
        }
    }
    if (sc.showRoot) {
        // The hub items (label + the action that opens that sub-editor). Each opens its editor with returnToRoot=true
        // so B comes back here one level at a time. Rendered by [ScRootMenuDialog] so the hub shares the bindings
        // editor's look (gradient selection ring, purple selected text, oval Back chip) and its controller nav.
        val items: List<Pair<String, () -> Unit>> = listOf(
            stringResource(R.string.sc_edit_configs) to { sc.showRoot = false; sc.returnToRoot = true; sc.showConfigs = true },
            stringResource(R.string.sc_edit_bindings) to { sc.showRoot = false; sc.returnToRoot = true; sc.showBindings = true },
            stringResource(R.string.sc_edit_layout) to { sc.showRoot = false; sc.returnToRoot = true; sc.showLayout = true },
            stringResource(R.string.sc_edit_keyboard) to { sc.showRoot = false; sc.returnToRoot = true; sc.showKeyboard = true },
        )
        app.gamenative.ui.component.dialog.ScRootMenuDialog(
            title = stringResource(R.string.sc_edit_root),
            items = items,
            onBack = { sc.showRoot = false; onRootBack() },
        )
    }
    if (sc.showBindings) {
        SteamControllerBindingEditorDialog(containerId = appId, onDismiss = { scSubEditorDismiss { sc.showBindings = false } })
    }
    if (sc.showLayout) {
        ScOverlayEditorDialog(
            storeKey = appId,
            isShared = false,
            target = ScOverlayTarget.MENU,
            onDismiss = { scSubEditorDismiss { sc.showLayout = false } },
        )
    }
    if (sc.showKeyboard) {
        ScOverlayEditorDialog(
            storeKey = appId,
            isShared = false,
            target = ScOverlayTarget.KEYBOARD,
            onDismiss = { scSubEditorDismiss { sc.showKeyboard = false } },
        )
    }
    if (sc.showConfigs) {
        ScConfigManagerDialog(
            storeKey = appId,
            onChanged = { runCatching { sc.mapper?.reload() } },
            onDismiss = { scSubEditorDismiss { sc.showConfigs = false } },
        )
    }
}

/** Lives outside XServerScreen because that composable sits at the dex verifier's 255-register
 * limit — its FocusRequester/effect locals tripped a runtime VerifyError when inlined there. */
@Composable
private fun ManualResumeOverlay(onResume: () -> Unit, immersive: Boolean) {
    val resumeButtonFocusRequester = remember { FocusRequester() }
    if (immersive) {
        LaunchedEffect(Unit) {
            runCatching { resumeButtonFocusRequester.requestFocus() }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .background(
                    color = androidx.compose.ui.graphics.Color.White,
                    shape = androidx.compose.foundation.shape.CircleShape,
                )
                .then(
                    if (immersive) {
                        Modifier
                            .focusRequester(resumeButtonFocusRequester)
                            .focusable()
                    } else {
                        Modifier
                    },
                )
                .clickable(onClick = onResume),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = stringResource(R.string.resume_game),
                tint = androidx.compose.ui.graphics.Color.Black,
                modifier = Modifier.size(40.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditModeToolbar(
    onAdd: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
) {
    var toolbarOffsetX by remember { mutableStateOf(0f) }
    var toolbarOffsetY by remember { mutableStateOf(0f) }
    val density = LocalDensity.current

    Box(
        contentAlignment = androidx.compose.ui.Alignment.TopCenter,
        modifier = Modifier
            .offset(x = toolbarOffsetX.dp, y = toolbarOffsetY.dp)
            .fillMaxWidth()
            .wrapContentHeight()
            .padding(top = 16.dp)
            .pointerInput(density) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    toolbarOffsetX += dragAmount.x / density.density
                    toolbarOffsetY += dragAmount.y / density.density
                }
            }
    ) {
        Row(
            modifier = Modifier
                .wrapContentSize()
                .background(
                    color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.8f),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Drag handle indicator
            Icon(
                imageVector = Icons.Default.Menu,
                contentDescription = "Drag to move",
                tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f),
                modifier = Modifier.padding(end = 4.dp)
            )

            // Add button
            TextButton(onClick = onAdd) {
                Icon(Icons.Default.Add, contentDescription = "Add", tint = androidx.compose.ui.graphics.Color.White)
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.add), color = androidx.compose.ui.graphics.Color.White)
            }

            // Edit button
            TextButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, contentDescription = "Edit", tint = androidx.compose.ui.graphics.Color.White)
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.edit), color = androidx.compose.ui.graphics.Color.White)
            }

            // Delete button
            TextButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = androidx.compose.ui.graphics.Color.White)
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.delete), color = androidx.compose.ui.graphics.Color.White)
            }

            // Save button
            TextButton(onClick = onSave) {
                Icon(Icons.Default.Check, contentDescription = "Save", tint = androidx.compose.ui.graphics.Color.White)
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.save), color = androidx.compose.ui.graphics.Color.White)
            }

            // Close button
            TextButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = androidx.compose.ui.graphics.Color.White)
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.close), color = androidx.compose.ui.graphics.Color.White)
            }
        }
    }
}

private fun showInputControls(profile: ControlsProfile, winHandler: WinHandler, container: Container) {
    PluviaApp.radialMenuCoordinator?.setProfile(profile)

    PluviaApp.inputControlsView?.let { icView ->
        icView.setContainerShooterMode(container.isShooterMode)
        icView.setShooterModeConfigJson(container.getShooterConfig())
        // Check if we need to load/reload elements with valid dimensions
        if (!profile.isElementsLoaded || icView.width == 0 || icView.height == 0) {
            if (icView.width == 0 || icView.height == 0) {
                // View has no dimensions yet - wait for layout before loading elements
                Timber.d("Deferring element loading until view has dimensions")
                icView.post {
                    Timber.d("Loading elements after layout: ${icView.width}x${icView.height}")
                    profile.loadElements(icView)
                    icView.setProfile(profile)
                    icView.setShowTouchscreenControls(true)
                    icView.setVisibility(View.VISIBLE)
                    icView.requestFocus()
                    icView.invalidate()
                    ensureVirtualGamepadSlot(profile, container, winHandler)
                    winHandler.refreshControllerMappings()
                }
            } else {
                // View has dimensions but elements not loaded - load them now
                Timber.d("Loading elements with dimensions: ${icView.width}x${icView.height}")
                profile.loadElements(icView)
                icView.setProfile(profile)
                icView.setShowTouchscreenControls(true)
                icView.setVisibility(View.VISIBLE)
                icView.requestFocus()
                icView.invalidate()
                ensureVirtualGamepadSlot(profile, container, winHandler)
                winHandler.refreshControllerMappings()
            }
        } else {
            // Elements already loaded with valid dimensions - just show
            Timber.d("Elements already loaded, showing controls")
            icView.setProfile(profile)
            icView.setShowTouchscreenControls(true)
            icView.setVisibility(View.VISIBLE)
            icView.requestFocus()
            icView.invalidate()
            ensureVirtualGamepadSlot(profile, container, winHandler)
            winHandler.refreshControllerMappings()
        }
    }

    PluviaApp.touchpadView?.setSensitivity(profile.cursorSpeed)

}

private fun loadInputControlsProfilePreservingVisibility(
    profile: ControlsProfile,
    winHandler: WinHandler?,
) {
    PluviaApp.inputControlsView?.let { controlsView ->
        controlsView.post {
            profile.loadElements(controlsView)
            controlsView.setProfilePreservingOverlayVisibility(profile)
            controlsView.invalidate()
            winHandler?.refreshControllerMappingsForHotplug()
        }
    }
}

private fun ensureVirtualGamepadSlot(
    profile: ControlsProfile,
    container: Container,
    winHandler: WinHandler,
) {
    if (container.containerVariant.equals(Container.BIONIC) && profile.isVirtualGamepad()) {
        val controllerManager: ControllerManager = ControllerManager.getInstance()

        // Ensure Player 1 slot is enabled so a vjoy device is created for it.
        controllerManager.setSlotEnabled(0, true)

        // Clear any physical device from P1 to prevent conflicts.
        controllerManager.unassignSlot(0)

        // Tell WinHandler to update its internal state.
        winHandler.refreshControllerMappings()
    }
}

private fun hideInputControls() {
    PluviaApp.inputControlsView?.setShowTouchscreenControls(false)
    PluviaApp.inputControlsView?.setVisibility(View.GONE)
    PluviaApp.inputControlsView?.hideProfileForOverlay()
    PluviaApp.xServerView?.getxServer()?.winHandler?.refreshControllerMappingsForHotplug()

    PluviaApp.touchpadView?.setSensitivity(ControlsProfile.DEFAULT_CURSOR_SPEED)
    PluviaApp.touchpadView?.setPointerButtonLeftEnabled(true)
    PluviaApp.touchpadView?.setPointerButtonRightEnabled(true)
    PluviaApp.touchpadView?.isEnabled()?.let {
        if (!it) {
            PluviaApp.touchpadView?.setEnabled(true)
            PluviaApp.xServerView?.getRenderer()?.setCursorVisible(true)
        }
    }
    PluviaApp.inputControlsView?.invalidate()
}

@Composable
private fun ControllerSlotStatusOverlay(
    container: Container,
    areControlsVisible: Boolean,
    refreshKey: Int,
    modifier: Modifier = Modifier,
) {
    var listenerRefreshKey by remember { mutableIntStateOf(0) }
    val controllerManager = remember { ControllerManager.getInstance() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    DisposableEffect(controllerManager) {
        val listener = ControllerManager.OnSlotsChangedListener {
            mainHandler.post {
                listenerRefreshKey++
            }
        }
        controllerManager.addOnSlotsChangedListener(listener)
        onDispose {
            controllerManager.removeOnSlotsChangedListener(listener)
        }
    }

    val snapshot = remember(
        controllerManager,
        container.containerVariant,
        container.inputType,
        areControlsVisible,
        refreshKey,
        listenerRefreshKey,
    ) {
        buildControllerStatusSnapshot(
            controllerManager = controllerManager,
            container = container,
            areControlsVisible = areControlsVisible,
        )
    }

    Surface(
        modifier = modifier
            .widthIn(min = 320.dp, max = 440.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.78f),
        contentColor = androidx.compose.ui.graphics.Color.White,
        border = BorderStroke(1.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.18f)),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Gamepad,
                    contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Controller slots",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = snapshot.guestApi,
                    style = MaterialTheme.typography.labelSmall,
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                snapshot.slots.forEach { slot ->
                    ControllerSlotRow(slot)
                }
            }

            HorizontalDivider(color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.16f))

            Text(
                text = "Connected controllers",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.86f),
            )
            if (snapshot.connectedControllers.isEmpty()) {
                Text(
                    text = "None detected",
                    style = MaterialTheme.typography.bodySmall,
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.64f),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    snapshot.connectedControllers.forEach { controller ->
                        ConnectedControllerRow(controller)
                    }
                }
            }
        }
    }
}

@Composable
private fun ControllerSlotRow(slot: ControllerSlotUiState) {
    val accent = when {
        slot.status == "Connected" -> androidx.compose.ui.graphics.Color(0xFF8BD67D)
        slot.enabled -> androidx.compose.ui.graphics.Color(0xFFFFC857)
        else -> androidx.compose.ui.graphics.Color.White.copy(alpha = 0.44f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.08f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "P${slot.slotIndex + 1}",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = accent,
            modifier = Modifier.width(28.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = slot.status,
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    text = slot.controllerName,
                    style = MaterialTheme.typography.bodySmall,
                    color = androidx.compose.ui.graphics.Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "${slot.deviceId} | ${slot.androidInputSource}",
                style = MaterialTheme.typography.labelSmall,
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = slot.guestInputMethod,
                style = MaterialTheme.typography.labelSmall,
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ConnectedControllerRow(controller: ConnectedControllerUiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = controller.slotLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = androidx.compose.ui.graphics.Color.White,
            modifier = Modifier.width(40.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = controller.name,
                style = MaterialTheme.typography.bodySmall,
                color = androidx.compose.ui.graphics.Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${controller.deviceId} | ${controller.androidInputSource}",
                style = MaterialTheme.typography.labelSmall,
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun buildControllerStatusSnapshot(
    controllerManager: ControllerManager,
    container: Container,
    areControlsVisible: Boolean,
): ControllerStatusSnapshot {
    controllerManager.autoAssignConnectedDevices()
    val guestApi = describePreferredInputApi(container)
    val slots = (0 until WinHandler.MAX_PLAYERS).map { slot ->
        val assignedDevice = controllerManager.getAssignedDeviceForSlot(slot)
        val virtualGamepadActive =
            slot == 0 &&
                areControlsVisible &&
                PluviaApp.inputControlsView?.profile?.isVirtualGamepad() == true
        val enabled = controllerManager.isSlotEnabled(slot)
        when {
            assignedDevice != null -> ControllerSlotUiState(
                slotIndex = slot,
                enabled = enabled,
                status = "Connected",
                controllerName = assignedDevice.name,
                deviceId = "deviceId=${assignedDevice.id}",
                androidInputSource = describeControllerSources(assignedDevice),
                guestInputMethod = "Physical controller -> $guestApi",
            )
            virtualGamepadActive -> ControllerSlotUiState(
                slotIndex = slot,
                enabled = enabled,
                status = "Connected",
                controllerName = PluviaApp.inputControlsView?.profile?.name ?: "On-screen controls",
                deviceId = "virtual",
                androidInputSource = "Touch controls",
                guestInputMethod = "Virtual gamepad -> $guestApi",
            )
            enabled -> ControllerSlotUiState(
                slotIndex = slot,
                enabled = true,
                status = "Waiting",
                controllerName = "No controller assigned",
                deviceId = "empty",
                androidInputSource = "No active input",
                guestInputMethod = "Provisioned for $guestApi",
            )
            else -> ControllerSlotUiState(
                slotIndex = slot,
                enabled = false,
                status = "Disabled",
                controllerName = "Slot disabled",
                deviceId = "empty",
                androidInputSource = "No active input",
                guestInputMethod = "No guest input",
            )
        }
    }
    val connectedControllers = controllerManager.getDetectedDevices().map { device ->
        val slot = controllerManager.getSlotForDevice(device.id)
        ConnectedControllerUiState(
            name = device.name,
            deviceId = "deviceId=${device.id}",
            slotLabel = if (slot >= 0) "P${slot + 1}" else "Free",
            androidInputSource = describeControllerSources(device),
        )
    }
    return ControllerStatusSnapshot(
        slots = slots,
        connectedControllers = connectedControllers,
        guestApi = guestApi,
    )
}

private fun describePreferredInputApi(container: Container): String {
    val inputType = container.inputType
    val api = PreferredInputApi.values().getOrElse(inputType) { PreferredInputApi.BOTH }
    val apiLabel = when (api) {
        PreferredInputApi.AUTO -> "Auto"
        PreferredInputApi.DINPUT -> "DirectInput"
        PreferredInputApi.XINPUT -> "XInput"
        PreferredInputApi.BOTH -> "XInput + DirectInput"
    }
    val transport = if (container.containerVariant.equals(Container.BIONIC, ignoreCase = true)) {
        "shared memory"
    } else {
        "WinHandler"
    }
    return "$apiLabel ($transport)"
}

private fun describeControllerSources(device: InputDevice): String {
    val sources = mutableListOf<String>()
    if (device.supportsSource(InputDevice.SOURCE_GAMEPAD)) sources += "Gamepad"
    if (device.supportsSource(InputDevice.SOURCE_JOYSTICK)) sources += "Joystick"
    if (device.supportsSource(InputDevice.SOURCE_KEYBOARD)) sources += "Keyboard"
    if (device.supportsSource(InputDevice.SOURCE_DPAD)) sources += "D-pad"
    return if (sources.isEmpty()) {
        "sources=0x${device.sources.toString(16)}"
    } else {
        sources.joinToString(" + ")
    }
}

/**
 * Shows or hides the onscreen controls
 */
fun showInputControls(context: Context, show: Boolean) {
    PluviaApp.inputControlsView?.let { icView ->
        if (show) {
            // Reload elements with current screen dimensions when showing controls
            icView.profile?.let { profile ->
                Timber.d("Reloading elements with dimensions: ${icView.width}x${icView.height}")
                profile.loadElements(icView)
            }
        }
        icView.setShowTouchscreenControls(show)
        icView.invalidate()
    }
}

/**
 * Changes the currently active controls profile
 */
fun selectControlsProfile(context: Context, profileId: Int) {
    PluviaApp.inputControlsManager?.getProfile(profileId)?.let { profile ->
        PluviaApp.inputControlsView?.setProfile(profile)
        PluviaApp.inputControlsView?.invalidate()
    }
}

/**
 * Sets the opacity of the onscreen controls
 */
fun setControlsOpacity(context: Context, opacity: Float) {
    PluviaApp.inputControlsView?.let { icView ->
        icView.setOverlayOpacity(opacity)
        icView.invalidate()

        // Save the preference for future sessions
        PrefManager.init(context)
        PrefManager.setFloat("controls_opacity", opacity)
    }
}

/**
 * Toggles edit mode for controls
 */
fun toggleControlsEditMode(context: Context, editMode: Boolean) {
    PluviaApp.inputControlsView?.let { icView ->
        icView.setEditMode(editMode)
        icView.invalidate()
    }
}

/**
 * Add a new control element at the current position
 */
fun addControlElement(context: Context): Boolean {
    return PluviaApp.inputControlsView?.addElement() ?: false
}

/**
 * Remove the selected control element
 */
fun removeControlElement(context: Context): Boolean {
    return PluviaApp.inputControlsView?.removeElement() ?: false
}

/**
 * Get available control profiles
 */
fun getAvailableControlProfiles(context: Context): List<String> {
    return PluviaApp.inputControlsManager?.getProfiles(false)?.map { it.getName() } ?: emptyList()
}

private fun assignTaskAffinity(
    window: Window,
    winHandler: WinHandler,
    taskAffinityMask: Int,
    taskAffinityMaskWoW64: Int,
) {
    if (taskAffinityMask == 0) return
    val processId = window.getProcessId()
    val className = window.getClassName()
    val processAffinity = if (window.isWoW64()) taskAffinityMaskWoW64 else taskAffinityMask

    if (className.equals("steam.exe")) {
        return;
    }
    if (processId > 0) {
        winHandler.setProcessAffinity(processId, processAffinity)
    } else if (!className.isEmpty()) {
        winHandler.setProcessAffinity(window.getClassName(), processAffinity)
    }
}

/**
 * Start the window-activation helper for a gamescope session.
 *
 * Under `explorer /desktop=shell` the guest's window is an override-redirect
 * child of the desktop, which wine never activates: the title comes up with no
 * foreground window, so injected input has nowhere to land and buttons do
 * nothing until something clicks the window. Only a Win32 call can fix that --
 * measured, X focus and the EWMH/ICCCM activation messages are all accepted and
 * leave wine's foreground at <none>.
 *
 * The helper is `bin/gn-activate.exe` from the gamescope payload: it sets the
 * foreground window, then watches for later ones. The app launches it because
 * the app is what starts a session.
 *
 * The helper is a second wine process with the plain shell environment, so it
 * must never be the one that boots the prefix: wineserver and the services it
 * starts would inherit that environment instead of the game's, and the game
 * would run without the controller shim. It is therefore started after each
 * guest launch, and only once the guest's own wineserver is up.
 */
private fun armGamescopeWindowHelper(
    context: Context,
    launcher: GuestProgramLauncherComponent,
    delay: Long = 8_000L, /** Delay between the guest's wineserver coming up and the helper. */
    serverTimeout: Long = 120_000L, /** How long to wait for the guest's wineserver. */
) {
    val bionic = launcher as? BionicProgramLauncherComponent ?: return
    val exe = File(GamescopePayload.directory(context.filesDir), "bin/gn-activate.exe")
    if (!exe.isFile) {
        Timber.w("gn-activate.exe missing from the gamescope payload")
        return
    }
    val winePath = "Z:" + exe.absolutePath.replace('/', '\\')
    val launches = AtomicInteger()
    bionic.setOnGuestStarted {
        val launch = launches.incrementAndGet()
        Thread {
            runCatching {
                val deadline = SystemClock.elapsedRealtime() + serverTimeout
                while (!ProcessHelper.isWineServerRunning()) {
                    if (launch != launches.get()) return@Thread
                    if (SystemClock.elapsedRealtime() > deadline) {
                        Timber.w("gn-activate not started: the guest's wineserver did not come up")
                        return@Thread
                    }
                    Thread.sleep(250)
                }
                Thread.sleep(delay)
                if (launch != launches.get() || !ProcessHelper.isWineServerRunning()) return@Thread
                bionic.execShellCommand("wine $winePath --watch")
            }.onFailure { Timber.w(it, "gn-activate spawn failed") }
        }.apply {
            name = "gn-activate"
            isDaemon = true
        }.start()
    }
}

private fun shiftXEnvironmentToContext(
    context: Context,
    xEnvironment: XEnvironment,
    xServer: XServer,
): XEnvironment {
    val environment = XEnvironment(context, xEnvironment.imageFs)
    val rootPath = xEnvironment.imageFs.rootDir.path
    xEnvironment.getComponent<SysVSharedMemoryComponent>(SysVSharedMemoryComponent::class.java).stop()
    val sysVSharedMemoryComponent = SysVSharedMemoryComponent(
        xServer,
        UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.SYSVSHM_SERVER_PATH),
    )
    // val sysVSharedMemoryComponent = xEnvironment.getComponent<SysVSharedMemoryComponent>(SysVSharedMemoryComponent::class.java)
    // sysVSharedMemoryComponent.connectToXServer(xServer)
    environment.addComponent(sysVSharedMemoryComponent)
    xEnvironment.getComponent<XServerComponent>(XServerComponent::class.java).stop()
    val xServerComponent = XServerComponent(xServer, UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.XSERVER_PATH))
    // val xServerComponent = xEnvironment.getComponent<XServerComponent>(XServerComponent::class.java)
    // xServerComponent.connectToXServer(xServer)
    environment.addComponent(xServerComponent)
    xEnvironment.getComponent<NetworkInfoUpdateComponent>(NetworkInfoUpdateComponent::class.java).stop()
    val networkInfoComponent = NetworkInfoUpdateComponent()
    environment.addComponent(networkInfoComponent)
    // environment.addComponent(xEnvironment.getComponent<NetworkInfoUpdateComponent>(NetworkInfoUpdateComponent::class.java))
    environment.addComponent(xEnvironment.getComponent<SteamClientComponent>(SteamClientComponent::class.java))
    val alsaComponent = xEnvironment.getComponent<ALSAServerComponent>(ALSAServerComponent::class.java)
    if (alsaComponent != null) {
        environment.addComponent(alsaComponent)
    }
    val pulseComponent = xEnvironment.getComponent<PulseAudioComponent>(PulseAudioComponent::class.java)
    if (pulseComponent != null) {
        environment.addComponent(pulseComponent)
    }
    val micComponent = xEnvironment.getComponent<MicrophoneComponent>(MicrophoneComponent::class.java)
    if (micComponent != null) {
        environment.addComponent(micComponent)
    }
    var virglComponent: VirGLRendererComponent? =
        xEnvironment.getComponent<VirGLRendererComponent>(VirGLRendererComponent::class.java)
    if (virglComponent != null) {
        virglComponent.stop()
        virglComponent = VirGLRendererComponent(
            xServer,
            UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.VIRGL_SERVER_PATH),
        )
        environment.addComponent(virglComponent)
    }
    environment.addComponent(xEnvironment.getComponent<GlibcProgramLauncherComponent>(GlibcProgramLauncherComponent::class.java))

    FileUtils.clear(XEnvironment.getTmpDir(context))
    sysVSharedMemoryComponent.start()
    xServerComponent.start()
    networkInfoComponent.start()
    virglComponent?.start()
    // environment.startEnvironmentComponents()

    return environment
}

private fun runSteamHostCegPass(
    appId: String,
    imageFs: ImageFs,
    launcher: GuestProgramLauncherComponent,
    onGameLaunchError: ((String) -> Unit)?,
) {
    val steamAppId = runCatching { ContainerUtils.extractGameIdFromContainerId(appId) }.getOrNull() ?: return
    val appDirPath = SteamService.getAppDirPath(steamAppId)
    if (MarkerUtils.hasMarker(appDirPath, Marker.STEAM_CEG_WRAPPED)) return
    if (!SteamUtils.hasCustomExecutables(steamAppId)) return

    if (launcher.envVars.has("STEAMHOST_OFFLINE")) return

    val resultFile = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/steamhost_ceg_result")
    resultFile.delete()
    val progressFile = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/steamhost_ceg")
    progressFile.delete()
    val batch = File(imageFs.wineprefix, "drive_c/steamhost_ceg.bat")
    batch.writeText("@\"C:\\Program Files (x86)\\Steam\\steam.exe\"\r\n")
    // Headless Steam never enters DRM through Steamless, so the CEG pass is this boot's DRM step.
    BootProgress.phase(
        BootProgress.Phase.DRM,
        BootProgress.text(R.string.boot_progress_steam_signing_in),
        legacy = "Preparing game executable...",
    )
    launcher.envVars.put("STEAMHOST_CEG_ONLY", "1")
    val passStartedAt = System.currentTimeMillis()
    val pollProgress = AtomicBoolean(true)
    thread(name = "steamhost-ceg-progress") {
        var lastText = ""
        while (pollProgress.get()) {
            lastText = reportCegProgress(progressFile, passStartedAt, lastText)
            Thread.sleep(500)
        }
    }
    try {
        Timber.i("Running steamhost CEG pass for $steamAppId")
        val output = launcher.execShellCommand("wine cmd /c C:\\steamhost_ceg.bat")
        Timber.i("Result of steamhost CEG pass $output")
    } catch (e: Exception) {
        Timber.e(e, "steamhost CEG pass failed to run")
    } finally {
        pollProgress.set(false)
        launcher.envVars.remove("STEAMHOST_CEG_ONLY")
    }
    try {
        launcher.execShellCommand("wineserver -k")
        launcher.execShellCommand("wineserver -w")
    } catch (e: Exception) {
        Timber.w(e, "wineserver -k after steamhost CEG pass (non-fatal)")
    }
    val result = runCatching { resultFile.readText().trim() }.getOrDefault("")
    Timber.i("steamhost CEG pass result: '$result'")
    if (result == "ok") {
        MarkerUtils.addMarker(appDirPath, Marker.STEAM_CEG_WRAPPED)
    } else {
        onGameLaunchError?.invoke("Steam could not prepare the game executable (${result.ifEmpty { "steamhost gave no result" }})")
    }
}

/**
 * Puts the steamhost CEG progress file on the splash through [BootProgress]. The legacy text is
 * what this pass showed before detailed progress existed; the detailed one drops the elapsed
 * seconds because BootProgress shows its own timer. Nothing is reported while the legacy text
 * equals [lastText], and the legacy text is returned for the next poll to compare against.
 */
private fun reportCegProgress(progressFile: File, startedAt: Long, lastText: String): String {
    val elapsed = (System.currentTimeMillis() - startedAt) / 1000
    val fields = runCatching { progressFile.readText().trim().split(' ') }.getOrNull()
    if (fields == null || fields.size < 6) {
        val legacy = "Preparing game executable... signing in to Steam (${elapsed}s)"
        if (legacy != lastText) BootProgress.detail(BootProgress.text(R.string.boot_progress_steam_signing_in), legacy = legacy)
        return legacy
    }
    val jobsDone = fields[1].toIntOrNull() ?: 0
    val jobs = fields[2].toIntOrNull() ?: 0
    val bytes = fields[3].toLongOrNull() ?: 0L
    val total = fields[4].toLongOrNull() ?: 0L
    val progress = if (total > 0) {
        "downloading %.1f / %.1f MB".format(bytes / 1_000_000.0, total / 1_000_000.0)
    } else {
        "waiting for Steam's DRM service"
    }
    val files = if (jobs > 1) ", file ${(jobsDone + 1).coerceAtMost(jobs)} of $jobs" else ""
    val legacy = "Preparing game executable... $progress$files (${elapsed}s)"
    if (legacy == lastText) return legacy
    val steamDetail = if (total > 0) {
        BootProgress.text(R.string.boot_progress_steam_downloading, bytes / 1_000_000.0, total / 1_000_000.0)
    } else {
        BootProgress.text(R.string.boot_progress_steam_waiting)
    }
    val fileDetail = if (jobs > 1) BootProgress.text(R.string.boot_progress_steam_file, (jobsDone + 1).coerceAtMost(jobs), jobs) else null
    val detail = steamDetail?.let { listOfNotNull(it, fileDetail).joinToString(", ") }
    if (total > 0) {
        BootProgress.update(bytes.toFloat() / total, detail, legacy = legacy)
    } else {
        BootProgress.detail(detail, legacy = legacy)
    }
    return legacy
}

private fun setupXEnvironment(
    context: Context,
    appId: String,
    execArgs: String?,
    bootToContainer: Boolean,
    testGraphics: Boolean,
    diagnostics: Boolean,
    debugRun: Boolean,
    xServerState: MutableState<XServerState>,
    envVars: EnvVars,
    container: Container?,
    appLaunchInfo: LaunchInfo?,
    xServer: XServer,
    containerVariantChanged: Boolean,
    sessionDisplay: SessionDisplay,
    onGameLaunchError: ((String) -> Unit)? = null,
    offline: Boolean = false,
    immersiveHooks: app.gamenative.ui.screen.xr.ImmersiveSessionHooks? = null,
    launchCancel: AtomicBoolean,
): XEnvironment {
    BootProgress.phase(BootProgress.Phase.ENVIRONMENT)
    val session = guestSession.incrementAndGet()
    val isX11Display = sessionDisplay == SessionDisplay.X11
    ProcessHelper.hardKillStaleWineProcesses()

    val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
    val lc_all = container!!.lC_ALL
    val imageFs = ImageFs.find(context)
    Timber.i("ImageFs paths:")
    Timber.i("- rootDir: ${imageFs.getRootDir().absolutePath}")
    Timber.i("- winePath: ${imageFs.winePath}")
    Timber.i("- home_path: ${imageFs.home_path}")
    Timber.i("- wineprefix: ${imageFs.wineprefix}")

    val contentsManager = ContentsManager(context)
    contentsManager.syncContents()
    envVars.put("LC_ALL", lc_all)
    envVars.put("MESA_DEBUG", "silent")
    envVars.put("MESA_NO_ERROR", "1")
    envVars.put("WINEPREFIX", imageFs.wineprefix)
    if (container.isSdlControllerAPI){
        if (container.inputType == PreferredInputApi.XINPUT.ordinal || container.inputType == PreferredInputApi.AUTO.ordinal){
            envVars.put("SDL_XINPUT_ENABLED", "1")
            envVars.put("SDL_DIRECTINPUT_ENABLED", "0")
            envVars.put("SDL_JOYSTICK_HIDAPI", "1")
        } else if (container.inputType == PreferredInputApi.DINPUT.ordinal) {
            envVars.put("SDL_XINPUT_ENABLED", "0")
            envVars.put("SDL_DIRECTINPUT_ENABLED", "1")
            envVars.put("SDL_JOYSTICK_HIDAPI", "0")
        } else if (container.inputType == PreferredInputApi.BOTH.ordinal) {
            envVars.put("SDL_XINPUT_ENABLED", "1")
            envVars.put("SDL_DIRECTINPUT_ENABLED", "1")
            envVars.put("SDL_JOYSTICK_HIDAPI", "1")
        }
        envVars.put("SDL_JOYSTICK_WGI", "0")
        envVars.put("SDL_JOYSTICK_RAWINPUT", "0")
        envVars.put("SDL_JOYSTICK_ALLOW_BACKGROUND_EVENTS", "1")
        envVars.put("SDL_HINT_FORCE_RAISEWINDOW", "0")
        envVars.put("SDL_ALLOW_TOPMOST", "0")
        envVars.put("SDL_MOUSE_FOCUS_CLICKTHROUGH", "1")
    }

    ProcessHelper.removeAllDebugCallbacks()
    // read user preferences
    val enableWineDebug = PrefManager.enableWineDebug
    val enableBox86Logs = WinlatorPrefManager.getBoolean("enable_box86_64_logs", false)
    val wineDebugChannels = PrefManager.wineDebugChannels
    // explicitly enable or disable Wine debug channels
    if (debugRun) {
        envVars.put("WINEDEBUG", "warn+seh,+loaddll,+process,+timestamp,+pid,+tid")
        envVars.put("DXVK_LOG_LEVEL", "info")
        envVars.put("DXVK_LOG_PATH", "none")
        envVars.put("VKD3D_DEBUG", "warn")
    } else if (diagnostics) {
        envVars.put("WRAPPER_DIAG", "1")
        envVars.put("WRAPPER_DIAG_APPID", appId)
        envVars.put("WRAPPER_LOG_LEVEL", "info")
        envVars.put("VKD3D_DEBUG", "warn")
        envVars.put("DXVK_LOG_LEVEL", "info")
        envVars.put("WINEDEBUG", "+vulkan")
    } else {
        envVars.put(
            "WINEDEBUG",
            if (enableWineDebug && wineDebugChannels.isNotEmpty())
                "+" + wineDebugChannels.replace(",", ",+")
            else
                "-all",
        )
    }
    // capture debug output to file if either Wine or Box86/64 logging is enabled
    var logFile: File? = null
    val captureLogs = debugRun || enableWineDebug || enableBox86Logs
    if (captureLogs) {
        val wineLogDir = File(context.getExternalFilesDir(null), "wine_logs")
        wineLogDir.mkdirs()
        logFile = File(wineLogDir, if (debugRun) "debug_run_$appId.log" else "wine_debug.log")
        if (logFile.exists()) logFile.delete()
        if (debugRun) DebugReportUtils.startLogcatCapture(context, appId)
    }

    GuestOutputTail.reset()
    ProcessHelper.addDebugCallback { line ->
        GuestOutputTail.append(line)
        if (captureLogs) {
            logFile?.appendText(line + "\n")
        }
    }

    val rootPath = imageFs.getRootDir().getPath()
    FileUtils.clear(imageFs.getTmpDir())

    val usrGlibc: Boolean = container.getContainerVariant().equals(Container.GLIBC, ignoreCase = true)
    val guestProgramLauncherComponent = if (usrGlibc) {
        Timber.i("Setting guestProgramLauncherComponent to GlibcProgramLauncherComponent")
        GlibcProgramLauncherComponent(
            contentsManager,
            contentsManager.getProfileByEntryName(container.wineVersion),
        )
    }
    else {
        Timber.i("Setting guestProgramLauncherComponent to BionicProgramLauncherComponent")
        BionicProgramLauncherComponent(
            contentsManager,
            contentsManager.getProfileByEntryName(container.wineVersion),
        )
    }

    // The guest command/env follows the session arm, not the container's raw choice: an X11 session
    // (open-container/setup) on a gamescope container must not wrap the command with gamescope or
    // export its env.
    (guestProgramLauncherComponent as? BionicProgramLauncherComponent)
        ?.setGamescopeModeOverride(!isX11Display)
    (guestProgramLauncherComponent as? BionicProgramLauncherComponent)?.setLaunchCancelled { launchCancel.get() }

    var preInstallCommands: List<PreInstallSteps.PreInstallCommand> = emptyList()
    var gameExecutable = ""

    if (container != null) {
        try {
            GameFixesRegistry.applyFor(context, appId, container)
        } catch (e: Exception) {
            Timber.tag("GameFixes").w(e, "Game fixes failed before launch")
        }
        try {
            SteamInstallScriptRegistry.applyForLaunch(container, appId)
        } catch (e: Exception) {
            Timber.w(e, "Install-script registry apply failed before launch")
        }
        if (container.startupSelection == Container.STARTUP_SELECTION_AGGRESSIVE) {
            if (container.containerVariant.equals(Container.BIONIC)){
                Timber.d("Incorrect startup selection detected. Reverting to essential startup selection")
                container.startupSelection = Container.STARTUP_SELECTION_ESSENTIAL
                container.putExtra("startupSelection", java.lang.String.valueOf(Container.STARTUP_SELECTION_ESSENTIAL))
                container.saveData()
            } else if (!container.isDisableEpicOverlay && EpicOverlayManager.isOverlayInstalled(container)) {
                // The EOS overlay needs RpcSs/BITS; services were forced to normal
                // in setupWineSystemFiles, so don't kill services.exe here.
                Timber.d("Keeping services.exe alive for EOS overlay despite aggressive startup selection")
            } else {
                xServer.winHandler.killProcess("services.exe");
            }
        }

        val wow64Mode = container.isWoW64Mode
        guestProgramLauncherComponent.setContainer(container);
        guestProgramLauncherComponent.setWineInfo(xServerState.value.wineInfo);
        if (guestProgramLauncherComponent is BionicProgramLauncherComponent && container.isLaunchBionicSteam) {
            // Bionic-Steam mode publishes SteamGameId/SteamAppId from this value.
            val numericAppId = runCatching { ContainerUtils.extractGameIdFromContainerId(appId) }.getOrNull()
            if (numericAppId != null && numericAppId > 0) {
                guestProgramLauncherComponent.setSteamAppId(numericAppId.toString())
            }
        }

        var finalExecArgs: String
        if (execArgs.isNullOrEmpty()) {
            finalExecArgs = container.execArgs
        } else {
            finalExecArgs = execArgs
            for (drive in Container.drivesIterator(container.drives)) {
                if (drive[1].isNotEmpty()) {
                    finalExecArgs = finalExecArgs.replace(drive[1], "${drive[0]}:")
                }
            }
        }

        gameExecutable = "wine explorer /desktop=shell," + xServer.screenInfo + " " +
            getWineStartCommand(context, appId, container, bootToContainer, testGraphics, appLaunchInfo, envVars, guestProgramLauncherComponent, gameSource, offline) +
            (if (finalExecArgs.isNotEmpty()) " $finalExecArgs" else "")
        preInstallCommands = PreInstallSteps.getPreInstallCommands(
            container,
            appId,
            gameSource,
            xServer.screenInfo.toString(),
            containerVariantChanged,
        )
        guestProgramLauncherComponent.guestExecutable =
            preInstallCommands.firstOrNull()?.executable ?: gameExecutable
        guestProgramLauncherComponent.isWoW64Mode = wow64Mode
        // Set steam type for selecting appropriate box64rc
        guestProgramLauncherComponent.setSteamType(container.getSteamType())
        if (!container.isLaunchRealSteam && !container.isLaunchBionicSteam) envVars.put("PROTON_DISABLE_LSTEAMCLIENT", "1")
        if (!bootToContainer && !testGraphics) {
            val installDir = container.drives?.let { ContainerUtils.getADrivePath(it) }?.let { File(it) }
            if (installDir != null && runCatching { DotNetCoreDetector.isDotNetCore(installDir) }.getOrDefault(false)) {
                Timber.i(".NET Core runtime found in $installDir, applying its runtime defaults")
                DotNetCoreDetector.DEFAULT_ENV.forEach { (name, value) -> envVars.put(name, value) }
            }
        }

        envVars.putAll(container.envVars)
        if (gameSource == GameSource.STEAM && !bootToContainer) addSteamOverlayStandIn(container, imageFs.getRootDir(), envVars)
        if (container.isLoadMods && !bootToContainer && !testGraphics) ModDllOverrides.apply(container, envVars)
        StoreLaunch.applyEnvironment(envVars, storeLaunchEnvironment)
        immersiveHooks?.windowsVr?.afterContainerEnvironmentMerged(envVars, container)
        envVars.remove("DXVK_FRAME_RATE")
        envVars.remove("VKD3D_FRAME_RATE")
        // Gamescope takes the present mode from the guest's own request, and the shim alone decides the
        // image count it advertises (3, floored). Neither variable belongs on that route: a mode would
        // have the shim declare one the guest never asked for, and a ceiling set here would compete
        // with what the surface capabilities report. Covers the container default, a best config, the
        // Environments tab and a game fix.
        if (!isX11Display) {
            envVars.remove("MESA_VK_WSI_PRESENT_MODE")
            envVars.remove("WRAPPER_MAX_IMAGE_COUNT")
        }
        if (!envVars.has("WINEESYNC")) envVars.put("WINEESYNC", "1")
        if (debugRun) {
            DebugRunParamsHolder.get(appId)?.let { DebugRunParams.applyToDebugEnv(envVars, appId, it) }
            PerfSampler.armCpuProfile(DebugRunParamsHolder.get(appId)?.attach?.contains(DebugRunParams.ATTACH_CPU) == true)
        }

        val graphicsDriverConfig = KeyValueSet(container.getGraphicsDriverConfig())
        if (graphicsDriverConfig.get("version").lowercase(Locale.getDefault()).contains("gen8")) {
            var tuDebug = envVars.get("TU_DEBUG")
            if (!tuDebug.contains("nolrz")) tuDebug = (if (!tuDebug.isEmpty()) "$tuDebug," else "") + "nolrz"
            envVars.put("TU_DEBUG", tuDebug)
        }

        // Timber.d("3 Container drives: ${container.drives}")
        val bindingPaths = mutableListOf<String>()
        for (drive in container.drivesIterator()) {
            Timber.i("Binding drive ${drive[0]} with path of ${drive[1]}")
            bindingPaths.add(drive[1])
        }
        guestProgramLauncherComponent.bindingPaths = bindingPaths.toTypedArray()
        guestProgramLauncherComponent.box64Version = container.box64Version
        guestProgramLauncherComponent.box86Version = container.box86Version
        guestProgramLauncherComponent.box86Preset = container.box86Preset
        guestProgramLauncherComponent.box64Preset = container.box64Preset
        if (guestProgramLauncherComponent is BionicProgramLauncherComponent) {
            guestProgramLauncherComponent.setFEXCorePreset(container.fexCorePreset)
        }
        guestProgramLauncherComponent.setPreUnpack {
            // First: the launcher has just stopped every Wine process, and the steps below may start Wine again.
            if (guestProgramLauncherComponent is BionicProgramLauncherComponent && !bootToContainer && !testGraphics) {
                FexCodeCaches.buildBeforeLaunch(context, guestProgramLauncherComponent) { launchCancel.get() }
            }
            unpackExecutableFile(
                context = context,
                needsUnpacking = container.isNeedsUnpacking,
                container = container,
                appId = appId,
                appLaunchInfo = appLaunchInfo,
                guestProgramLauncherComponent = guestProgramLauncherComponent,
                containerVariantChanged = containerVariantChanged,
                onError = onGameLaunchError
            )
            // Hybrid runs the game's files as shipped; the pass rewrites the executable.
            if (container.isLaunchHeadlessSteam && gameSource == GameSource.STEAM && !bootToContainer && !LinuxFexHybrid.isEnabled(container)) {
                runSteamHostCegPass(appId, imageFs, guestProgramLauncherComponent, onGameLaunchError)
            }
            if (guestProgramLauncherComponent is BionicProgramLauncherComponent && !bootToContainer && !testGraphics) {
                FossilizeManager.prepareBeforeLaunch(context, container, guestProgramLauncherComponent) { launchCancel.get() }
            }
            if (preInstallCommands.isNotEmpty()) {
                PreInstallSteps.beforeStep(container, preInstallCommands.first().marker)
                BootProgress.phase(BootProgress.Phase.PREREQS, "1/${preInstallCommands.size}")
            } else if (container.isLaunchHeadlessSteam && gameSource == GameSource.STEAM && !bootToContainer) {
                PluviaApp.events.emit(AndroidEvent.SetBootingSplashText(context.getString(R.string.steam_starting)))
                SteamHostStatusWatch.start(context, imageFs, onGameLaunchError)
            } else {
                BootProgress.phase(BootProgress.Phase.LAUNCH)
            }
        }

        val enableGstreamer = container.isGstreamerWorkaround()

        if (enableGstreamer) {
            for (envVar in Container.MEDIACONV_ENV_VARS) {
                val parts: Array<String?> = envVar.split("=".toRegex(), limit = 2).toTypedArray()
                if (parts.size == 2) {
                    envVars.put(parts[0], parts[1])
                }
            }
        }
    }

    val environment = XEnvironment(context, imageFs)
    environment.addComponent(
        SysVSharedMemoryComponent(
            xServer,
            UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.SYSVSHM_SERVER_PATH),
        ),
    )

    when (sessionDisplay) {
        SessionDisplay.X11 ->
            environment.addComponent(XServerComponent(xServer, UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.XSERVER_PATH)))
        SessionDisplay.GAMESCOPE ->
            environment.addComponent(GamescopeServerComponent(context.filesDir, imageFs, container))
    }

    environment.addComponent(NetworkInfoUpdateComponent())

    if (!container.isLaunchRealSteam && !container.isLaunchBionicSteam) {
        environment.addComponent(SteamClientComponent())
    }

    // environment.addComponent(SteamClientComponent(UnixSocketConfig.createSocket(
    //     rootPath,
    //     Paths.get(ImageFs.WINEPREFIX, "drive_c", UnixSocketConfig.STEAM_PIPE_PATH).toString()
    // )))
    // environment.addComponent(SteamClientComponent(UnixSocketConfig.createSocket(SteamService.getAppDirPath(appId), "/steam_pipe")))
    // environment.addComponent(SteamClientComponent(UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.STEAM_PIPE_PATH)))

    // Microphone support is published through PulseAudio (module-pipe-source), which Wine/Proton's
    // winepulse.drv enumerates as a normal recording device. Opt-in per container.
    val micEnabled = container.getMicEnabled() &&
        xServerState.value.audioDriver != Container.AUDIO_DRIVER_GNAUDIO &&
        PulseAudioComponent.isMicModuleAvailable(context)
    if (container.getMicEnabled() && !micEnabled) {
        Timber.w("Microphone enabled for this container but module-pipe-source.so is missing; skipping")
    }

    if (xServerState.value.audioDriver == Container.AUDIO_DRIVER_GNAUDIO) {
        envVars.put("ALSA_CONFIG_PATH", GameNativeAudio.configPath(context))
        envVars.put("GNAUDIO_LOW_LATENCY", if (container.gnaudioLowLatency) "1" else "0")
    } else if (xServerState.value.audioDriver == "alsa") {
        envVars.put("ANDROID_ALSA_SERVER", imageFs.getRootDir().getPath() + UnixSocketConfig.ALSA_SERVER_PATH)
        envVars.put("ANDROID_ASERVER_USE_SHM", "true")
        val options = ALSAClient.Options.fromKeyValueSet(null)
        environment.addComponent(ALSAServerComponent(UnixSocketConfig.createSocket(imageFs.getRootDir().getPath(), UnixSocketConfig.ALSA_SERVER_PATH), options))
        if (micEnabled) {
            // Playback stays on the ALSA server; run PulseAudio in mic-only mode (no AAudio sink, so
            // no extra output path and no added playback latency) purely to expose the capture device.
            envVars.put("PULSE_SERVER", imageFs.getRootDir().getPath() + UnixSocketConfig.PULSE_SERVER_PATH)
            environment.addComponent(PulseAudioComponent(
                UnixSocketConfig.createSocket(imageFs.getRootDir().getPath(), UnixSocketConfig.PULSE_SERVER_PATH),
                container.pulseaudioLowLatency,
                true,
                false
            ))
        }
    } else if (xServerState.value.audioDriver == "pulseaudio") {
        envVars.put("PULSE_SERVER", imageFs.getRootDir().getPath() + UnixSocketConfig.PULSE_SERVER_PATH)
        environment.addComponent(PulseAudioComponent(
            UnixSocketConfig.createSocket(imageFs.getRootDir().getPath(), UnixSocketConfig.PULSE_SERVER_PATH),
            container.pulseaudioLowLatency,
            micEnabled,
            true
        ))
    }

    if (micEnabled) {
        environment.addComponent(MicrophoneComponent(PulseAudioComponent.getMicFifoFile(context)))
    }

    if (xServerState.value.graphicsDriver == "virgl") {
        environment.addComponent(
            VirGLRendererComponent(
                xServer,
                UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.VIRGL_SERVER_PATH),
            ),
        )
    } else if (xServerState.value.graphicsDriver == "vortek" || xServerState.value.graphicsDriver == "adreno" || xServerState.value.graphicsDriver == "sd-8-elite") {
        Timber.i("Adding VortekRendererComponent to Environment")
        val gcfg = KeyValueSet(container.getGraphicsDriverConfig())
        val graphicsDriver = xServerState.value.graphicsDriver
        if (graphicsDriver == "sd-8-elite" || graphicsDriver == "adreno") {
            gcfg.put("adrenotoolsDriver", "vulkan.adreno.so")
            container.setGraphicsDriverConfig(gcfg.toString())
        }
        val options2: VortekRendererComponent.Options? = VortekRendererComponent.Options.fromKeyValueSet(context, gcfg)
        environment.addComponent(VortekRendererComponent(xServer, UnixSocketConfig.createSocket(rootPath, UnixSocketConfig.VORTEK_SERVER_PATH), options2, context))
    }

    guestProgramLauncherComponent.envVars = EnvVars().apply { putAll(envVars) }

    val gameTerminationCallback = Callback<Int> { status ->
        if (session != guestSession.get()) {
            Timber.w("Ignoring termination of a previous game session (status %d)", status)
            return@Callback
        }
        if (status != 0) {
            Timber.e("Guest program terminated with status: $status")
            onGameLaunchError?.invoke("Game terminated with error status: $status")
        }
        PluviaApp.events.emit(AndroidEvent.GuestProgramTerminated)
    }

    fun chainPreInstallSteps(remaining: List<PreInstallSteps.PreInstallCommand>) {
        (guestProgramLauncherComponent as? BionicProgramLauncherComponent)?.apply {
            setFEXCorePreset(
                if (remaining.firstOrNull()?.marker.let { it == Marker.GOG_SCRIPT_INSTALLED || it == Marker.GOG_BONUS_INSTALLER_RUN }) FEXCorePreset.STABILITY else container.fexCorePreset,
            )
            setGameStart(remaining.isEmpty())
        }
        if (remaining.isEmpty()) {
            guestProgramLauncherComponent.setGuestExecutable(gameExecutable)
            guestProgramLauncherComponent.setTerminationCallback(gameTerminationCallback)
            return
        }
        guestProgramLauncherComponent.setGuestExecutable(remaining.first().executable)
        guestProgramLauncherComponent.setTerminationCallback { status ->
            if (session != guestSession.get()) {
                Timber.w("Ignoring pre-install step termination of a previous game session (status %d)", status)
                return@setTerminationCallback
            }
            // A step the player quit is not done: its marker stays off, so the next launch runs it again.
            if (launchCancel.get()) {
                Timber.i("Launch exited during pre-install step %s", remaining.first().marker.name)
                return@setTerminationCallback
            }
            val current = remaining.first()
            PreInstallSteps.markStepDone(container, current.marker)
            guestProgramLauncherComponent.setPreUnpack(null)
            try {
                guestProgramLauncherComponent.execShellCommand("wineserver -k")
            } catch (e: Exception) {
                Timber.w(e, "wineserver -k between pre-install steps (non-fatal)")
            }
            PreInstallSteps.afterStep(container, current.marker)
            val nextRemaining = remaining.drop(1).filterNot { PreInstallSteps.isDone(container, it.marker) }
            nextRemaining.firstOrNull()?.let { PreInstallSteps.beforeStep(container, it.marker) }
            if (nextRemaining.isEmpty() && container.isLaunchHeadlessSteam && gameSource == GameSource.STEAM && !bootToContainer) {
                PluviaApp.events.emit(AndroidEvent.SetBootingSplashText(context.getString(R.string.steam_starting)))
                SteamHostStatusWatch.start(context, ImageFs.find(context), onGameLaunchError)
            } else if (nextRemaining.isEmpty()) {
                BootProgress.phase(BootProgress.Phase.LAUNCH)
            } else {
                val step = preInstallCommands.size - nextRemaining.size + 1
                BootProgress.phase(BootProgress.Phase.PREREQS, "$step/${preInstallCommands.size}")
            }
            chainPreInstallSteps(nextRemaining)
            guestProgramLauncherComponent.start()
        }
    }

    if (preInstallCommands.isNotEmpty()) {
        chainPreInstallSteps(preInstallCommands)
    } else {
        guestProgramLauncherComponent.setTerminationCallback(gameTerminationCallback)
    }

    environment.addComponent(guestProgramLauncherComponent)

    if (sessionDisplay == SessionDisplay.GAMESCOPE) {
        armGamescopeWindowHelper(context, guestProgramLauncherComponent)
    }

    environment.addComponent(WineRequestComponent())

    FEXCoreManager.ensureAppConfigOverrides(context)

    // Moved here, as guestProgramLauncherComponent.environment is setup after addComponent()
    if (container != null) {
        if (container.isLaunchRealSteam && !container.isLaunchHeadlessSteam) {
            SteamTokenLogin(
                steamId = PrefManager.steamUserSteamId64.toString(),
                login = PrefManager.username,
                token = PrefManager.refreshToken,
                imageFs = imageFs,
                guestProgramLauncherComponent = guestProgramLauncherComponent,
            ).setupSteamFiles()
        }
    }

    // Log container settings before starting
    if (container != null) {
        Timber.i("---- Launching Container ----")
        Timber.i("ID: ${container.id}")
        Timber.i("Name: ${container.name}")
        Timber.i("Screen Size: ${container.screenSize}")
        Timber.i("Graphics Driver: ${container.graphicsDriver}")
        Timber.i("DX Wrapper: ${container.dxWrapper} (Config: '${container.dxWrapperConfig}')")
        Timber.i("Audio Driver: ${container.audioDriver}")
        Timber.i("WoW64 Mode: ${container.isWoW64Mode}")
        Timber.i("Box64 Version: ${container.box64Version}")
        Timber.i("Box64 Preset: ${container.box64Preset}")
        Timber.i("Box86 Version: ${container.box86Version}")
        Timber.i("Box86 Preset: ${container.box86Preset}")
        Timber.i("FEXCore Preset: ${container.fexCorePreset}")
        Timber.i("CPU List: ${container.cpuList}")
        Timber.i("CPU List WoW64: ${container.cpuListWoW64}")
        Timber.i("Env Vars (Container Base): ${EnvVarRedaction.redact(container.envVars)}") // Log base container vars
        Timber.i("Env Vars (Final Guest): ${EnvVarRedaction.redact(envVars)}")   // Log the actual env vars being passed
        Timber.i("Guest Executable: ${guestProgramLauncherComponent.guestExecutable}") // Log the command
        Timber.i("---------------------------")
    }

    // Request encrypted app ticket for Steam games at launch time
    val isCustomGame = gameSource == GameSource.CUSTOM_GAME
    val gameIdForTicket = ContainerUtils.extractGameIdFromContainerId(appId)
    if (!bootToContainer && !isCustomGame && gameIdForTicket != null && !container.isLaunchRealSteam && !container.isLaunchBionicSteam) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val ticket = SteamService.instance?.getEncryptedAppTicket(gameIdForTicket)
                if (ticket != null) {
                    Timber.i("Successfully retrieved encrypted app ticket for app $gameIdForTicket")
                } else {
                    Timber.w("Failed to retrieve encrypted app ticket for app $gameIdForTicket")
                }
            } catch (e: Exception) {
                Timber.e(e, "Error requesting encrypted app ticket for app $gameIdForTicket")
            }
        }
    }

    if (container.wineVersion.lowercase().contains("proton-10") && container.getExtra("xaudioDllsExtracted").isEmpty()) {
        try {
            // Only proton 10 can apply this fix; gated so it only runs once per container
            // (cleared by applyGeneralPatches when it wipes system32 DLLs).
            XAudioUtils.replaceXAudioDllsFromRedistributable(context, guestProgramLauncherComponent, appId)
            container.putExtra("xaudioDllsExtracted", "1")
            container.saveData()
        } catch (e: Exception) {
            Timber.tag("replaceXAudioDllsFromRedistributable").w(e, "Failed to replace XAudio DLLs; continuing launch")
        }
    }

    xServer.winHandler.start()
    try {
        immersiveHooks?.windowsVr?.beforeGuestProcessStart()
        environment.startEnvironmentComponents()
        immersiveHooks?.windowsVr?.onEnvironmentStarted()
        // GW2 pad fork: start the MumbleLink helper that feeds the bottom-screen map.
        if (container != null && !bootToContainer &&
            container.externalDisplayMode == Container.EXTERNAL_DISPLAY_MODE_GW2_PAD
        ) {
            app.gamenative.externaldisplay.gw2.Gw2MumbleHelper.launch(context) { command ->
                guestProgramLauncherComponent.execShellCommand(command)
            }
        }
        if (container != null && !bootToContainer) {
            CoroutineScope(Dispatchers.IO).launch { GameFileDetection.ensure(context, container) }
        }
    } catch (e: Exception) {
        Timber.e(e, "Failed to start environment components, cleaning up")
        runCatching { xServer.winHandler.stop() }
        try {
            environment.stopEnvironmentComponents()
        } catch (cleanupEx: Exception) {
            Timber.e(cleanupEx, "Error during environment cleanup")
        }
        throw e
    }

    if (gameSource == GameSource.STEAM && container.isLaunchHeadlessSteam) {
        val gameIdInt = ContainerUtils.extractGameIdFromContainerId(appId)
        if (gameIdInt != null && !bootToContainer) {
            PluviaApp.steamHostAchievementPoller = SteamHostAchievementPoller(gameIdInt, context).also { it.start() }
            if (container.isOpenKeyboardOnGameRequest) GameKeyboardRequestWatcher.start()
        }
    } else if (gameSource == GameSource.STEAM) {
        Timber.tag("achievements").d("Setting up achievements for Steam appID=$appId...")
        val gameIdInt = ContainerUtils.extractGameIdFromContainerId(appId)
        val configDirectory = gameIdInt?.let { SteamService.findSteamSettingsDir(context, it) }
        var cachedAchAppId = SteamService.cachedAchievementsAppId

        if (gameIdInt != null && configDirectory != null) {
            // Re-generate achievements (it should keep the already existing ones if they're there).
            if (cachedAchAppId != gameIdInt && SteamService.isLoggedIn) {
                try {
                    runBlocking {
                        SteamService.generateAchievements(gameIdInt, configDirectory)
                        // Update reference to new value set by generateAchievements
                        cachedAchAppId = SteamService.cachedAchievementsAppId
                    }
                } catch (e: Exception) {
                    Timber.tag("achievements").e(e, "Failed to refresh achievement cache for appId=$gameIdInt")
                }
            }

            val watchDirs = SteamService.getGseSaveDirs(context, gameIdInt)
            val cachedAchievements = SteamService.cachedAchievements
                .takeIf { cachedAchAppId == gameIdInt }
            val displayNameMap = cachedAchievements?.associate { ach ->
                ach.name to (ach.displayName?.get(container.language)
                    ?: ach.displayName?.get("english")
                    ?: ach.name)
            } ?: emptyMap()
            val iconUrlMap = SteamService.cachedAchievements?.associate { ach ->
                ach.name to ach.icon?.let {
                    "https://steamcdn-a.akamaihd.net/steamcommunity/public/images/apps/$cachedAchAppId/$it"
                }
            } ?: emptyMap()
            PluviaApp.achievementWatcher = AchievementWatcher(
                appId = gameIdInt,
                watchDirs = watchDirs,
                displayNameMap = displayNameMap,
                iconUrlMap = iconUrlMap,
                configDirectory = configDirectory,
                context = context,
            ).also { it.start() }
        } else {
            Timber.tag("achievements").w("Skipping achievement watcher, no steam_settings dir found for appId=$appId")
        }
    }

    envVars.clear()
    xServerState.value = xServerState.value.copy(
        dxwrapperConfig = null,
    )
    return environment
}
private fun getWineStartCommand(
    context: Context,
    appId: String,
    container: Container,
    bootToContainer: Boolean,
    testGraphics: Boolean,
    appLaunchInfo: LaunchInfo?,
    envVars: EnvVars,
    guestProgramLauncherComponent: GuestProgramLauncherComponent,
    gameSource: GameSource,
    offline: Boolean
): String {
    realSteamRockstarDirectory = null
    realSteamUbisoftDirectory = null
    storeLaunchEnvironment = emptyMap()
    val tempDir = File(container.getRootDir(), ".wine/drive_c/windows/temp")
    FileUtils.clear(tempDir)

    Timber.tag("XServerScreen").d("appLaunchInfo is $appLaunchInfo")

    val isCustomGame = gameSource == GameSource.CUSTOM_GAME
    val isGOGGame = gameSource == GameSource.GOG
    val isEpicGame = gameSource == GameSource.EPIC
    val isSteamGame = gameSource == GameSource.STEAM
    val gameId = ContainerUtils.extractGameIdFromContainerId(appId)

    if (isSteamGame) {
        // Steam-specific setup
        SteamService.dropMissingExecutable(gameId, container)
        if (container.executablePath.isEmpty()){
            container.executablePath = SteamService.getInstalledExe(gameId)
            container.saveData()
        }
        if (!container.isUseLegacyDRM && !ContainerUtils.isAbsoluteWindowsPath(container.executablePath)){
            // Create ColdClientLoader.ini file
            SteamUtils.writeColdClientIni(gameId, container, appLaunchInfo)
        }
        val controllerVdfText = SteamService.resolveSteamControllerVdfText(gameId)
        if (controllerVdfText.isNullOrEmpty()) {
            Timber.tag("XServerScreen").i("No steam controller VDF resolved for $gameId")
        } else {
            Timber.tag("XServerScreen").i("Resolved steam controller VDF for $gameId")
        }
    }

    val args = if (testGraphics) {
        "\"Z:/opt/apps/TestD3D.exe\""
    } else if (bootToContainer) {
        "\"wfm.exe\""
    } else if (isGOGGame) {
        // For GOG games, use GOGService to get the launch command
        Timber.tag("XServerScreen").i("Launching GOG game: $gameId")

        // Create a LibraryItem from the appId
        val libraryItem = LibraryItem(
            appId = appId,
            name = "", // Name not needed for launch command
            gameSource = GameSource.GOG
        )

        if (GogGalaxyService.isActive(context, offline)) {
            GogGalaxyService.preparePrefix(context, container)
            GogGalaxyService.start(context)
        } else {
            GogGalaxyService.stop()
        }

        val gogCommand = GOGService.getGogWineStartCommand(
            libraryItem = libraryItem,
            container = container,
            bootToContainer = bootToContainer,
            appLaunchInfo = appLaunchInfo,
            envVars = envVars,
            guestProgramLauncherComponent = guestProgramLauncherComponent,
            gameId = gameId,
        )

        Timber.tag("XServerScreen").i("GOG launch command: $gogCommand")
        return "winhandler.exe $gogCommand"
    } else if (isEpicGame) {
        // For Epic games, get the launch command
        Timber.tag("XServerScreen").i("Launching Epic game: $gameId")
        val game = runBlocking {
            EpicService.getInstance()?.epicManager?.getGameById(gameId)
        }

        if (game == null || !game.isInstalled || game.installPath.isEmpty()) {
            Timber.tag("XServerScreen").e("Cannot launch: Epic game not installed")
            return "\"explorer.exe\""
        }

        // A Rockstar title starts through the stand-in, which starts the game with these arguments.
        realSteamRockstarDirectory = File(game.installPath).takeIf { RockstarLaunchSupport.servesEpicCopy(context.filesDir, it) }
        val manifestExe = if (LinuxFexHybrid.isEnabled(container)) {
            EpicInstallState.read(game.installPath)?.launchExecutable(File(game.installPath))
        } else {
            null
        }
        // Use container's configured executable path if available, otherwise auto-detect and persist
        val exePath = realSteamRockstarDirectory?.let(RockstarHelperDeployment::executable) ?: manifestExe ?: if (container.executablePath.isNotEmpty()) {
            container.executablePath
        } else {
            val detectedPath = runBlocking {
                EpicService.getInstance()?.epicManager?.getInstalledExe(game.id) ?: ""
            }
            if (detectedPath.isNotEmpty()) {
                container.executablePath = detectedPath
                container.saveData()
            }
            detectedPath
        }

        if (exePath.isEmpty()) {
            Timber.tag("XServerScreen").e("Cannot launch: executable not found for Epic game")
            return "\"explorer.exe\""
        }

        // Convert to relative path from install directory
        val relativePath = exePath.removePrefix(game.installPath).removePrefix("/")

        // Use A: drive (or the mapped drive letter) instead of Z:
        // The container setup in ContainerUtils maps the game install path to A: drive
        val isAbsoluteExe = ContainerUtils.isAbsoluteWindowsPath(exePath)
        val epicCommand = if (isAbsoluteExe) exePath else "A:\\$relativePath".replace("/", "\\")

        // Get Epic launch parameters
        Timber.tag("XServerScreen").d("Building Epic launch parameters for ${game.appName}...")
        val runArguments: List<String> = runBlocking {
            val epicLocale = EpicConstants.containerLanguageToEpicLocale(container.language)
            val result = EpicService.buildLaunchParameters(
                context,
                container,
                game,
                container.isEpicOfflineMode,
                epicLocale,
            )
            if (result.isFailure) {
                Timber.tag("XServerScreen").e(result.exceptionOrNull(), "Failed to build Epic launch parameters")
            }
            val params = result.getOrNull() ?: listOf()
            Timber.tag("XServerScreen").i("Got ${params.size} Epic launch parameters")
            params
        }
        // Set working directory to the folder containing the executable
        if (!isAbsoluteExe) {
            val executableDir = game.installPath + "/" + relativePath.substringBeforeLast("/", "")
            guestProgramLauncherComponent.workingDir = File(executableDir)
        }

        Timber.tag("XServerScreen").i("Epic launch command: \"$epicCommand\"")

        val launchCommand = if (runArguments.isNotEmpty()) {
            // Quote each argument to handle spaces in paths (e.g., ownership token paths)
            val args = runArguments.joinToString(" ") { arg ->
                // If argument contains '=' and the value part might have spaces, quote the whole arg
                if (arg.contains("=") && arg.substringAfter("=").contains(" ")) {
                    val (key, value) = arg.split("=", limit = 2)
                    "$key=\"$value\""
                } else if (arg.contains(" ")) {
                    // Quote standalone arguments with spaces
                    "\"$arg\""
                } else {
                    arg
                }
            }
            "winhandler.exe \"$epicCommand\" $args"
        } else {
            Timber.tag("XServerScreen").w("No Epic launch parameters available, launching without authentication")
            "winhandler.exe \"$epicCommand\""
        }

        // Log command with sensitive auth tokens redacted
        // Handle both quoted values (with spaces) and unquoted values
        val redactedCommand = launchCommand
            .replace(Regex("-AUTH_PASSWORD=(\"[^\"]*\"|[^ ]+)"), "-AUTH_PASSWORD=[REDACTED]")
            .replace(Regex("-epicovt=(\"[^\"]*\"|[^ ]+)"), "-epicovt=[REDACTED]")
        Timber.tag("XServerScreen").i("Epic launch command: $redactedCommand")

        return launchCommand
    } else if (gameSource == GameSource.AMAZON) {
        // For Amazon games, convert appId (integer) to productId (Amazon UUID string)
        val appIdInt = runCatching { ContainerUtils.extractGameIdFromContainerId(appId) }.getOrNull()
        val productId = if (appIdInt != null) {
            app.gamenative.service.amazon.AmazonService.getProductIdByAppId(appIdInt)
        } else null
        Timber.tag("XServerScreen").i("Launching Amazon game: appId=$appIdInt, productId=$productId")

        val installPath = if (appIdInt != null) {
            app.gamenative.service.amazon.AmazonService.getInstallPathByAppId(appIdInt)
        } else null

        if (installPath.isNullOrEmpty()) {
            Timber.tag("XServerScreen").e("Cannot launch: Amazon game not installed")
            return "\"explorer.exe\""
        }

        // ── Try fuel.json first (Amazon's launch manifest) ──────────────
        val fuelFile = File(installPath, "fuel.json")
        var fuelCommand: String? = null
        var fuelArgs: List<String> = emptyList()
        var fuelWorkingDir: String? = null

        if (fuelFile.exists()) {
            try {
                val json = org.json.JSONObject(fuelFile.readText())
                val main = json.optJSONObject("Main")
                if (main != null) {
                    fuelCommand = main.optString("Command", "").takeIf { it.isNotEmpty() }
                    fuelWorkingDir = main.optString("WorkingSubdirOverride", "").takeIf { it.isNotEmpty() }
                    val argsArray = main.optJSONArray("Args")
                    if (argsArray != null) {
                        fuelArgs = (0 until argsArray.length()).mapNotNull { argsArray.optString(it) }
                    }
                }
                Timber.tag("XServerScreen").i(
                    "fuel.json parsed: command=$fuelCommand, args=$fuelArgs, workingDir=$fuelWorkingDir"
                )
            } catch (e: Exception) {
                Timber.tag("XServerScreen").w(e, "Failed to parse fuel.json, falling back to heuristic")
            }
        } else {
            Timber.tag("XServerScreen").d("No fuel.json found at ${fuelFile.path}, using heuristic")
        }

        // Resolve executable path (fuel.json command, or fallback to largest .exe heuristic)
        if (fuelCommand != null) {
            val exeFile = File(installPath, fuelCommand.replace("\\", "/"))
            if (!exeFile.exists()) {
                Timber.tag("XServerScreen").w(
                    "fuel.json executable not found: ${exeFile.path}, falling back to heuristic"
                )
                fuelCommand = null
            }
        }

        var resolvedRelativePath = container.executablePath
        if (resolvedRelativePath.isEmpty()) {
            // Steam-style caching: resolve only once, then persist on the container.
            resolvedRelativePath = if (fuelCommand != null) {
                fuelCommand.replace("\\", "/")
            } else {
                val exeFile = ExecutableSelectionUtils.choosePrimaryExeFromDisk(
                    installDir = File(installPath),
                    gameName = File(installPath).name,
                )

                if (exeFile == null) {
                    Timber.tag("XServerScreen").e("Cannot find executable for Amazon game")
                    return "\"explorer.exe\""
                }
                Timber.tag("XServerScreen").d("Heuristic selected exe: ${exeFile.path}")
                exeFile.relativeTo(File(installPath)).path
            }
            container.executablePath = resolvedRelativePath
            container.saveData()
        } else {
            Timber.tag("XServerScreen").i("Using cached Amazon executablePath: $resolvedRelativePath")
        }

        val isAbsoluteExe = ContainerUtils.isAbsoluteWindowsPath(resolvedRelativePath)
        val winPath = resolvedRelativePath.replace("/", "\\")
        val amazonCommand = if (isAbsoluteExe) resolvedRelativePath else "A:\\$winPath"

        if (!isAbsoluteExe) {
            val workDir = if (fuelCommand != null && fuelWorkingDir != null && resolvedRelativePath.replace("\\", "/") == fuelCommand.replace("\\", "/")) {
                installPath + "/" + fuelWorkingDir.replace("\\", "/")
            } else {
                val exeDir = resolvedRelativePath.substringBeforeLast("/", "")
                if (exeDir.isNotEmpty()) installPath + "/" + exeDir else installPath
            }
            guestProgramLauncherComponent.workingDir = File(workDir)
        }

        // ── Set FuelPump environment variables (P3-2) ────────────────
        // Nile reference: nile/utils/launch.py — sets these for Amazon Games SDK / FuelPump DRM.
        // The CONFIG_PATH maps to C:\ProgramData inside the Wine prefix.
        val configPath = "C:\\ProgramData"
        envVars.put("FUEL_DIR", "$configPath\\Amazon Games Services\\Legacy")
        envVars.put("AMAZON_GAMES_SDK_PATH", "$configPath\\Amazon Games Services\\AmazonGamesSDK")

        // Fetch game metadata for per-game env vars
        val amazonGame = if (productId != null) {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                app.gamenative.service.amazon.AmazonService.getAmazonGameOf(productId)
            }
        } else null
        if (amazonGame != null) {
            envVars.put("AMAZON_GAMES_FUEL_ENTITLEMENT_ID", amazonGame.entitlementId)
            if (amazonGame.productSku.isNotEmpty()) {
                envVars.put("AMAZON_GAMES_FUEL_PRODUCT_SKU", amazonGame.productSku)
            }
            Timber.tag("XServerScreen").i(
                "FuelPump env: entitlementId=${amazonGame.entitlementId}, sku=${amazonGame.productSku}"
            )
        } else {
            Timber.tag("XServerScreen").w("Could not load AmazonGame for appId=$appIdInt — FuelPump env vars incomplete")
        }
        // Display name — Amazon doesn't expose the user's name in our auth flow;
        // use "Player" as a safe fallback (same as Nile when user info is unavailable).
        envVars.put("AMAZON_GAMES_FUEL_DISPLAY_NAME", "Player")

        // ── Deploy Amazon Games SDK files to Wine prefix (P3-1) ─────────
        // Downloads the FuelSDK + AmazonGamesSDK DLLs from Amazon's launcher
        // channel (once, cached on disk), then copies them into the Wine
        // prefix at C:\ProgramData\Amazon Games Services\{Legacy,AmazonGamesSDK}.
        val prefixProgramData = File(container.getRootDir(), ".wine/drive_c/ProgramData")
        try {
            File(prefixProgramData, "Amazon Games Services/Legacy").mkdirs()
            File(prefixProgramData, "Amazon Games Services/AmazonGamesSDK").mkdirs()

            // Ensure SDK files are downloaded (first launch downloads, subsequent are no-op)
            val sdkToken = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                app.gamenative.service.amazon.AmazonService.getInstance()
                    ?.amazonManager?.getBearerToken()
            }
            if (sdkToken != null) {
                val cached = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    app.gamenative.service.amazon.AmazonSdkManager.ensureSdkFiles(context, sdkToken)
                }
                if (cached) {
                    val deployed = app.gamenative.service.amazon.AmazonSdkManager
                        .deploySdkToPrefix(context, prefixProgramData)
                    Timber.tag("XServerScreen").i("SDK deployed: $deployed file(s) to Wine prefix")
                } else {
                    Timber.tag("XServerScreen").w("SDK download failed — game may not authenticate (non-fatal)")
                }
            } else {
                Timber.tag("XServerScreen").w("No Amazon bearer token — SDK files not deployed (non-fatal)")
            }
        } catch (e: Exception) {
            Timber.tag("XServerScreen").w(e, "Failed to deploy SDK files (non-fatal)")
        }

        // Build launch command with optional args
        val launchCommand = if (fuelArgs.isNotEmpty()) {
            val argsStr = fuelArgs.joinToString(" ") { arg ->
                if (arg.contains(" ")) "\"$arg\"" else arg
            }
            Timber.tag("XServerScreen").i("Amazon launch command: \"$amazonCommand\" $argsStr")
            "winhandler.exe \"$amazonCommand\" $argsStr"
        } else {
            Timber.tag("XServerScreen").i("Amazon launch command: \"$amazonCommand\"")
            "winhandler.exe \"$amazonCommand\""
        }

        return launchCommand
    } else if (StoreGames.isStore(gameSource)) {
        val game = StoreGames.game(gameId)?.takeIf { it.isInstalled }
        val store = game?.let { StoreGames.adapter(it) }
        if (game == null || store == null) {
            Timber.tag("XServerScreen").e("Cannot launch $appId: not installed")
            return "\"explorer.exe\""
        }
        if (gameSource == GameSource.UBISOFT) realSteamUbisoftDirectory = File(game.installPath)
        val launch = store.launchCommand(context, container, game, StoreGames.windowsDir(container, game.installPath))
        launch.workingDir?.let { guestProgramLauncherComponent.workingDir = it }
        storeLaunchEnvironment = launch.environment
        return launch.command
    } else if (isCustomGame) {
        // For Custom Games, we can launch even without appLaunchInfo
        // Use the executable path from container config. If missing, try to auto-detect
        // a unique .exe in the game folder (ignoring installers like "unins*").
        var executablePath = container.executablePath

        // Find the A: drive (which should map to the game folder)
        var gameFolderPath: String? = null
        for (drive in Container.drivesIterator(container.drives)) {
            if (drive[0] == "A") {
                gameFolderPath = drive[1]
                break
            }
        }

        if (executablePath.isEmpty()) {
            // Attempt auto-detection only when we have the physical folder path
            if (gameFolderPath == null) {
                Timber.tag("XServerScreen").e("Could not find A: drive for Custom Game: $appId")
                return "winhandler.exe \"wfm.exe\""
            }
            val auto = CustomGameScanner.findUniqueExeRelativeToFolder(gameFolderPath!!)
            if (auto != null) {
                Timber.tag("XServerScreen").i("Auto-selected Custom Game exe: $auto")
                executablePath = auto
                container.executablePath = auto
                container.saveData()
            } else {
                Timber.tag("XServerScreen").w("No unique executable found for Custom Game: $appId")
                return "winhandler.exe \"wfm.exe\""
            }
        }

        if (ContainerUtils.isAbsoluteWindowsPath(executablePath)) {
            return "winhandler.exe \"$executablePath\""
        }

        if (gameFolderPath == null) {
            Timber.tag("XServerScreen").e("Could not find A: drive for Custom Game: $appId")
            return "winhandler.exe \"wfm.exe\""
        }

        // Set working directory to the game folder
        val executableDir = gameFolderPath + "/" + executablePath.substringBeforeLast("/", "")
        guestProgramLauncherComponent.workingDir = File(executableDir)

        // Normalize path separators (ensure Windows-style backslashes)
        val normalizedPath = executablePath.replace('/', '\\')
        envVars.put("WINEPATH", "A:\\")
        "\"A:\\${normalizedPath}\""
    } else if (container.executablePath.isEmpty()) {
        // For Steam games, we need appLaunchInfo
        Timber.tag("XServerScreen").w("appLaunchInfo is null for Steam game: $appId")
        "\"wfm.exe\""
    } else {
        if (ContainerUtils.isAbsoluteWindowsPath(container.executablePath)) {
            "\"${container.executablePath}\""
        } else if (container.isLaunchBionicSteam) {
            // Bionic-Steam mode: launch the game executable directly.
            // The native libsteamclient.so is already running in the Android process
            // and will monitor the game via nativeWaitAppExit.
            val appDirPath = SteamService.getAppDirPath(gameId)
            val isRockstar = RockstarLaunchSupport.isRockstarTitle(File(appDirPath))
            val isUbisoft = usesUbisoftStandIn(File(appDirPath))
            val originalExe by lazy { container.executablePath.ifEmpty { SteamService.getInstalledExe(gameId) } }
            val exePath = when {
                isRockstar -> RockstarHelperDeployment.executable(File(appDirPath))
                isUbisoft -> UbisoftHelperDeployment.EXECUTABLE
                else -> originalExe
            }
            realSteamRockstarDirectory = if (isRockstar) File(appDirPath) else null
            realSteamUbisoftDirectory = if (isUbisoft) File(appDirPath) else null
            // The prefix pattern can be unpacked after the pre-launch step and replaces the registry files.
            if (isUbisoft) UbisoftLaunchSupport.writeRegistry(container, File(appDirPath), UbisoftLaunchSupport.productId(context, gameId))
            val normalizedExe = exePath.replace('/', '\\').trimStart('\\')
            // The stub starts the original exe itself, from that exe's folder.
            val workExe = if (isUbisoft) originalExe else exePath
            val executableDir = appDirPath + "/" + workExe.substringBeforeLast("/", "")
            guestProgramLauncherComponent.workingDir = File(executableDir)
            Timber.i("Bionic-Steam working directory is $executableDir")
            val gameFolderName = appDirPath.substringAfterLast('/').ifEmpty { gameId.toString() }
            val stubArgs = if (isUbisoft) {
                val gameRoot = "C:\\Program Files (x86)\\Steam\\steamapps\\common\\$gameFolderName"
                val original = "$gameRoot\\" + originalExe.replace('/', '\\').trimStart('\\')
                val originalArgs = SteamUtils.launchConfigArguments(appLaunchInfo, originalExe)
                " " + UbisoftHelperDeployment.stubArguments(original, originalArgs, ubisoftWorkDir(appLaunchInfo, originalExe, gameRoot))
                    .replace("\\", "\\\\")
            } else {
                ""
            }
            "\"C:\\\\Program Files (x86)\\\\Steam\\\\steamapps\\\\common\\\\$gameFolderName\\\\$normalizedExe\"" + stubArgs
        } else if (container.isLaunchRealSteam && !container.isLaunchHeadlessSteam) {
            // Valve GUI client boots and starts the game itself
            "\"C:\\\\Program Files (x86)\\\\Steam\\\\steam.exe\" -silent -vgui -tcp " +
                    "-nobigpicture -nofriendsui -nochatui -nointro -applaunch $gameId"
        } else if (container.isLaunchHeadlessSteam) {
            val appDirPath = SteamService.getAppDirPath(gameId)
            // Mirror Steam's LaunchApp: the app's launch config supplies executable,
            // arguments and working dir; a user-chosen exe in the container wins,
            // and keeps the config's arguments only when it is the same executable.
            val isEaLaunch = EaLaunchSupport.isEaTitle(gameId, File(appDirPath))
            val isRockstar = RockstarLaunchSupport.isRockstarTitle(File(appDirPath))
            realSteamRockstarDirectory = if (isRockstar) File(appDirPath) else null
            // The prefix pattern can be unpacked after the pre-launch step and replaces the registry files.
            if (!isEaLaunch && UbisoftLaunchSupport.isUbisoftTitle(File(appDirPath))) {
                UbisoftLaunchSupport.writeRegistry(container, File(appDirPath), UbisoftLaunchSupport.productId(context, gameId))
            }
            val launchExe = if (isEaLaunch) "" else appLaunchInfo?.executable?.trim('/').orEmpty()
            val exePath = if (isRockstar) RockstarHelperDeployment.executable(File(appDirPath)) else container.executablePath.ifEmpty { launchExe.ifEmpty { SteamService.getInstalledExe(gameId) } }
            val launchArgs = SteamUtils.launchConfigArguments(appLaunchInfo?.takeUnless { isEaLaunch }, exePath)
            val normalizedExe = exePath.replace('/', '\\').trimStart('\\')
            val gameFolderName = appDirPath.substringAfterLast('/').ifEmpty { gameId.toString() }
            val steamRoot = "C:\\Program Files (x86)\\Steam"
            val gameCmd = "\"$steamRoot\\steamapps\\common\\$gameFolderName\\$normalizedExe\"" + (if (launchArgs.isNotEmpty()) " $launchArgs" else "")
            val launchWorkDir = if (isRockstar) "" else appLaunchInfo?.workingDir?.trim('/').orEmpty()
            val relDir = if (launchWorkDir.isNotEmpty()) launchWorkDir else exePath.replace('\\', '/').substringBeforeLast("/", "")
            val exeSubDir = relDir.replace('/', '\\')
            val gameDir = "$steamRoot\\steamapps\\common\\$gameFolderName" + (if (exeSubDir.isNotEmpty()) "\\$exeSubDir" else "")
            guestProgramLauncherComponent.workingDir = File(appDirPath + (if (relDir.isNotEmpty()) "/$relDir" else ""))
            realSteamGameExecutable = normalizedExe
            if (isEaLaunch) {
                EaLaunchSupport.start(
                    context = context,
                    container = container,
                    steamAppId = gameId,
                    gameDir = File(appDirPath),
                    gameDirWindows = "$steamRoot\\steamapps\\common\\$gameFolderName",
                    exeRelative = normalizedExe,
                    arguments = launchArgs,
                )
            }
            envVars.put("PROTON_DISABLE_LSTEAMCLIENT", "1")
            envVars.put("PROTON_LIMIT_ADDRESS_SPACE", "1")
            if (offline || container.isSteamOfflineMode) envVars.put("STEAMHOST_OFFLINE", "1")
            envVars.put("STEAMHOST_PERSONA_STATE", PrefManager.personaState.code().toString())
            envVars.put("STEAMHOST_ACCOUNT", PrefManager.username)
            envVars.put("STEAMHOST_TOKEN", SteamHostAuth.seal(context.packageName, PrefManager.refreshToken))
            envVars.put("STEAMHOST_STEAMID64", PrefManager.steamUserSteamId64.toString())
            envVars.put("STEAMHOST_APPID", gameId.toString())
            envVars.put("STEAMHOST_GAME_CMD", gameCmd)
            envVars.put("STEAMHOST_GAME_DIR", gameDir)
            envVars.put("STEAMHOST_INSTALL_DIR", "$steamRoot\\steamapps\\common\\$gameFolderName")
            val exeRel = exePath.replace('\\', '/').trim('/')
            val launchOption = (SteamService.getWindowsLaunchInfos(gameId).firstOrNull { it.executable.trim('/').equals(exeRel, ignoreCase = true) } ?: appLaunchInfo)
                ?.option?.takeIf { it >= 0 }
            if (launchOption != null) envVars.put("STEAMHOST_LAUNCH_OPTION", launchOption.toString())
            if (isRockstar) {
                val launcher = "$steamRoot\\steamapps\\common\\$gameFolderName\\$normalizedExe"
                envVars.put("STEAMHOST_LAUNCH_PARAMS", "-forceLauncherPath \"$launcher\" -skipInstallers")
            }
            if (SteamUtils.isSteamInputEnabled(container, gameId)) envVars.put("STEAMHOST_STEAMINPUT", "1")
            if (container.isOpenKeyboardOnGameRequest) envVars.put("STEAMHOST_GAMEPAD_KEYBOARD", "1")
            Timber.i("Real-Steam via steamhost: game=$gameCmd dir=$gameDir option=$launchOption")
            "\"C:\\\\Program Files (x86)\\\\Steam\\\\steam.exe\""
        } else {
            var executablePath = ""
            if (container.executablePath.isNotEmpty()) {
                executablePath = container.executablePath
            } else {
                executablePath = SteamService.getInstalledExe(gameId)
                container.executablePath = executablePath
                container.saveData()
            }
            if (container.isUseLegacyDRM || executablePath.endsWith(".bat", ignoreCase = true)) {
                val appDirPath = SteamService.getAppDirPath(gameId)
                val executableDir = appDirPath + "/" + executablePath.substringBeforeLast("/", "")
                guestProgramLauncherComponent.workingDir = File(executableDir);
                Timber.i("Working directory is ${executableDir}")

                Timber.i("Final exe path is " + executablePath)
                val drives = container.drives
                val driveIndex = drives.indexOf(appDirPath)
                // greater than 1 since there is the drive character and the colon before the app dir path
                val drive = if (driveIndex > 1) {
                    drives[driveIndex - 2]
                } else {
                    Timber.e("Could not locate game drive")
                    'D'
                }
                if (appLaunchInfo != null){
                    envVars.put("WINEPATH", "$drive:/${appLaunchInfo.workingDir}")
                }
                "\"$drive:/${executablePath}\""
            } else {
                "\"C:\\\\Program Files (x86)\\\\Steam\\\\steamclient_loader_x64.exe\""
            }
        }
    }

    return "winhandler.exe $args"
}
private fun getSteamlessTarget(
    appId: String,
    container: Container,
    appLaunchInfo: LaunchInfo?,
): String {
    val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
    val appDirPath = SteamService.getAppDirPath(gameId)
    // Use container.executablePath if set, otherwise fall back to auto-detection
    val executablePath = if (container.executablePath.isNotEmpty()) {
        container.executablePath
    } else {
        SteamService.getInstalledExe(gameId)
    }
    val drives = container.drives
    val driveIndex = drives.indexOf(appDirPath)
    // greater than 1 since there is the drive character and the colon before the app dir path
    val drive = if (driveIndex > 1) {
        drives[driveIndex - 2]
    } else {
        Timber.e("Could not locate game drive")
        'D'
    }
    return "$drive:\\${executablePath}"
}

private fun exit(
    winHandler: WinHandler?,
    frameRating: FrameRating?,
    appInfo: SteamApp?,
    container: Container,
    appId: String,
    onExit: (onComplete: (() -> Unit)?) -> Unit,
    navigateBack: () -> Unit,
    reason: String,
) {
    Timber.i("Exit called: $reason")

    if (!isExiting.compareAndSet(false, true)) {
        Timber.i("Exit already in progress, ignoring duplicate request")
        return
    }
    launchCancelled.set(true)

    // Before container_config is read so the id rides into game_sessions and the rating payload.
    GameSessionId.active()?.let { uuid ->
        container.putSessionMetadata("session_uuid", uuid)
        container.saveData()
    }

    PerfSampler.halt()

    val sessionProperties = mapOf(
        "game_name" to ContainerUtils.resolveGameName(appId),
        "game_store" to ContainerUtils.extractGameSourceFromContainerId(appId).name,
        "runtime" to Container.RUNTIME_WINE,
        "session_length" to (frameRating?.sessionLengthSec ?: 0),
        "avg_fps" to (frameRating?.avgFPS ?: 0.0),
        "container_config" to container.containerJson,
    ) + runCatching {
        PluviaApp.xServerView?.getxServer()?.effectiveScreenInfo
            ?.let { mapOf("render_w" to it.width.toInt(), "render_h" to it.height.toInt()) }
    }.getOrNull().orEmpty() + runCatching {
        SessionReport.exitProperties(frameRating?.context ?: PluviaApp.xServerView?.context, frameRating, windowActivity, container, reason)
    }.getOrElse { emptyMap() } + runCatching {
        GameCompatibilityService.badgeProperties(ContainerUtils.resolveGameName(appId))
    }.getOrElse { emptyMap() } + runCatching {
        val fingerprint = CoroutineScope(Dispatchers.IO).async { SessionReport.crashFingerprintProperties(container, reason) }
        runBlocking { withTimeoutOrNull(200) { fingerprint.await() } }
    }.getOrNull().orEmpty()
    val exitProperties = OptimizeController.exitProperties(
        (frameRating?.context ?: PluviaApp.xServerView?.context)?.applicationContext, container, sessionProperties,
    )
    PostHog.capture(
        event = "game_exited",
        properties = exitProperties,
    )
    val optimizeContext = (frameRating?.context ?: PluviaApp.xServerView?.context)?.applicationContext
    val judging = CoroutineScope(Dispatchers.IO).launch {
        val run = SessionReport.recordRun(container, exitProperties)
        val judged = OptimizeCards.withCard(exitProperties, OptimizeController.afterExit(optimizeContext, appId, container, exitProperties))
        if (run != null && judged !== exitProperties) SessionReport.rewriteRun(run, judged)
    }
    (frameRating?.context ?: PluviaApp.xServerView?.context)?.let { ctx -> runCatching { AppExitRecorder.markSessionEnd(ctx) } }
    runCatching { windowActivity.stop() }

    // Store session data in container metadata
    frameRating?.let { rating ->
        container.putSessionMetadata("avg_fps", rating.avgFPS)
        container.putSessionMetadata("session_length_sec", rating.sessionLengthSec.toInt())
        container.putSessionMetadata("total_frames", rating.totalFrames)
        container.saveData()
    }
    GameSessionId.end()

    // only needed in exit() — OS reclaims on process death, so onDestroy fallback skips this
    ContainerAffinity.disarm()
    try {
        winHandler?.stop()
    } catch (e: Exception) {
        Timber.e(e, "winHandler.stop() failed during exit")
    }

    // The panel listener is session-wide, so both display types drop it here.
    releasePanelRefreshListener()

    if (GameNativeDrm.isLoaded) GameNativeDrm.nativeStop()
    PluviaApp.shutdownEnvironment()
    EaLaunchSupport.stop()

    // FEX writes its code maps as it goes and flushes on a normal guest exit; a process the teardown
    // had to kill loses only its unflushed tail. Ship what is on disk once the environment is down.
    (frameRating?.context ?: PluviaApp.xServerView?.context)?.applicationContext?.let { appContext ->
        val sessionLengthSec = frameRating?.sessionLengthSec?.toInt()
        val sessionLauncher = app.gamenative.utils.FexCodeCaches.endSession(container)
        CoroutineScope(Dispatchers.IO).launch {
            // Keeps this session's maps for the on-device compile before the upload deletes them; the compile runs on its own.
            runCatching { app.gamenative.utils.FexCodeCaches.afterSession(appContext, container, sessionLauncher) }
                .onFailure { Timber.w(it, "Code cache compile could not start") }
            // Read before the map upload deletes the maps it sent.
            val codePages = runCatching { FexCodePages.collect(appContext, container) }.getOrNull()
            app.gamenative.utils.RuntimeCapture.removePlaced(container)
            runCatching { FexCodeMaps.uploadAfterSession(appContext, container, appId, sessionLengthSec) }
                .onFailure { Timber.w(it, "Code map upload failed") }
            runCatching { FexCodePages.uploadAfterSession(appContext, container, appId, codePages) }
                .onFailure { Timber.w(it, "Code page upload failed") }
        }
    }
    // A step judged a crash comes off now that Wine is down, not at the next launch.
    optimizeContext?.let { appContext ->
        CoroutineScope(Dispatchers.IO).launch {
            judging.join()
            OptimizeController.revertCrashed(appContext, container)
        }
    }
    GogGalaxyService.stop(blocking = false)

    // Bionic-Steam mode brought up libsteamclient.so inside this Android process
    // (see BionicProgramLauncherComponent.bootstrapNativeSteamClient). Tear it
    // down so the next launch can stand up a fresh pipe / user instead of
    // inheriting the previous session's half-dead state.
    if (container.isLaunchBionicSteam) {
        // Launch async to avoid ANR if nativeShutdown() takes >5s
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Timber.d("SteamBootstrap stopping...")
                SteamBootstrap.stop()
                Timber.d("SteamBootstrap stopped successfully")
            } catch (e: Exception) {
                Timber.e(e, "SteamBootstrap.stop() failed during exit")
            }
        }
    }

    // empty Wine/XDG trash in background after container stops
    CoroutineScope(Dispatchers.IO).launch {
        try {
            val trashDir = File(container.rootDir, ".local/share/Trash")
            val children = trashDir.listFiles()
            if (children == null) {
                Timber.w("Trash dir missing or unreadable: ${trashDir.path}")
            } else if (children.isEmpty()) {
                Timber.d("Trash empty")
            } else {
                Timber.d("Emptying trash (${children.size} items)")
                val deleted = children.count { child -> FileUtils.delete(child) }
                Timber.d("Trash cleanup done: $deleted/${children.size} items deleted")
            }
        } catch (e: Exception) {
            Timber.e(e, "Error emptying Wine/XDG trash")
        }
    }
    frameRating?.writeSessionSummary()

    if (MainActivity.wasLaunchedViaExternalIntent) {
        Timber.i("[IntentLaunch]: Waiting for exit handling before returning to external launcher")
        onExit(navigateBack)
    } else {
        onExit(null)
        navigateBack()
    }
}

/**
 * Helper data class to hold redistributable installation context
 */
private data class RedistContext(
    val commonRedistDir: File,
    val driveLetter: Char,
    val guestProgramLauncherComponent: GuestProgramLauncherComponent
)

/**
 * Gets the _CommonRedist directory and drive letter for the game
 * @return RedistContext if valid, null otherwise
 */
private fun getRedistDirectory(
    appId: String,
    container: Container,
    guestProgramLauncherComponent: GuestProgramLauncherComponent
): RedistContext? {
    val steamAppId = ContainerUtils.extractGameIdFromContainerId(appId)
    val gameDirPath = SteamService.getAppDirPath(steamAppId)
    val commonRedistDir = File(gameDirPath, "_CommonRedist")

    if (!commonRedistDir.exists() || !commonRedistDir.isDirectory()) {
        Timber.tag("installRedist").i("_CommonRedist directory not found at ${commonRedistDir.absolutePath}")
        return null
    }

    // Get the drive letter for the game directory
    val drives = container.drives
    val driveIndex = drives.indexOf(gameDirPath)
    val driveLetter = if (driveIndex > 1) {
        drives[driveIndex - 2]
    } else {
        Timber.tag("installRedist").e("Could not locate game drive for redistributables")
        return null
    }

    return RedistContext(commonRedistDir, driveLetter, guestProgramLauncherComponent)
}

/**
 * Installs redistributables from _CommonRedist folder
 * if shared depots are present and the redistributable executables exist.
 */
private fun installRedistributables(
    context: Context,
    container: Container,
    appId: String,
    guestProgramLauncherComponent: GuestProgramLauncherComponent,
    imageFs: ImageFs,
) {
    try {
        val steamAppId = ContainerUtils.extractGameIdFromContainerId(appId)

        val installedBranch = SteamService.getInstalledApp(steamAppId)?.branch ?: "public"
        val downloadableDepots = SteamService.getDownloadableDepots(steamAppId)
        val sharedDepots = downloadableDepots.filter { (_, depotInfo) ->
            val manifest = depotInfo.manifests[installedBranch]
            manifest == null || manifest.gid == 0L
        }

        if (sharedDepots.isEmpty()) {
            Timber.tag("installRedist").i("No shared depots found, skipping redistributable installation")
            return
        }

        Timber.tag("installRedist").i("Found ${sharedDepots.size} shared depot(s), checking for redistributables")

        // Get redistributable directory context
        val redistContext = getRedistDirectory(appId, container, guestProgramLauncherComponent) ?: run {
            Timber.tag("installRedist").i("Could not set up redistributable context, skipping installation")
            return
        }

        Timber.tag("installRedist").i("Finished checking for redistributables")
    } catch (e: Exception) {
        Timber.tag("installRedist").e(e, "Error in installRedistributables: ${e.message}")
    }
}

private fun unpackExecutableFile(
    context: Context,
    needsUnpacking: Boolean,
    container: Container,
    appId: String,
    appLaunchInfo: LaunchInfo?,
    guestProgramLauncherComponent: GuestProgramLauncherComponent,
    containerVariantChanged: Boolean,
    onError: ((String) -> Unit)? = null,
) {
    val imageFs = ImageFs.find(context)
    var output = StringBuilder()
    val monoMsi = File(imageFs.getRootDir(), "opt/mono-gecko-offline/wine-mono-11.0.0-x86.msi")
    WineMsiCache.deleteCachedCopies(imageFs, monoMsi)
    WineMono.ensureBase(container, monoMsi, guestProgramLauncherComponent)
    WineMono.markOwnInstall(container, imageFs)
    if (needsUnpacking || containerVariantChanged){
        try {
            BootProgress.phase(BootProgress.Phase.MONO)
            // msiexec reports nothing back, so track the prefix directory it writes into instead.
            BootProgress.watchOutput(File(imageFs.wineprefix, "drive_c/windows/mono"))
            val monoOutput = WineMono.install(container, imageFs, monoMsi, guestProgramLauncherComponent)
            output.append(monoOutput)
            Timber.i("Result of mono command " + output)
        } catch (e: Exception) {
            Timber.e("Error during mono installation: $e")
        }

        // Install redistributables if shared depots are present
        try {
            installRedistributables(context, container, appId, guestProgramLauncherComponent, imageFs)
        } catch (e: Exception) {
            Timber.tag("installRedist").e(e, "Error installing redistributables: ${e.message}")
        }
    }
    if (!needsUnpacking || ContainerUtils.extractGameSourceFromContainerId(appId) != GameSource.STEAM){
        // We need to clear the flag here, otherwise Mono installs every boot for non-steam games
        if (needsUnpacking) {
            container.setNeedsUnpacking(false)
            container.saveData()
            Timber.d("Cleared needsUnpacking for non-Steam source after Mono/unpack pass")
        }
        return
    }
    try {
        val rootDir: File = imageFs.getRootDir()

        try {
            if (!container.isLaunchRealSteam && !container.isLaunchBionicSteam) {
                BootProgress.phase(BootProgress.Phase.DRM, BootProgress.text(R.string.boot_progress_reading_interfaces))
            }
            // a:/.../GameDir/orig_dll_path.txt  (same dir as the EXE inside A:)
            val origTxtFile  = File("${imageFs.wineprefix}/dosdevices/a:/orig_dll_path.txt")

            if (LinuxFexHybrid.isEnabled(container)) {
                Timber.i("Skipping interface generation (hybrid launch)")
            } else if (origTxtFile.exists()) {
                val relDllPaths = origTxtFile.readLines().map { it.trim() }.filter { it.isNotBlank() }
                if (relDllPaths.isNotEmpty()) {
                    Timber.i("Found ${relDllPaths.size} DLL path(s) in orig_dll_path.txt")
                    for (relDllPath in relDllPaths) {
                        try {
                            val origDll = File("${imageFs.wineprefix}/dosdevices/a:/$relDllPath")
                            if (origDll.exists()) {
                                val genCmd = "wine cmd /c \"z:\\generate_interfaces_file.exe A:\\" + relDllPath.replace('/', '\\') + " & wineserver -k\""
                                Timber.i("Running generate_interfaces_file $genCmd")
                                val genOutput = guestProgramLauncherComponent.execShellCommand(genCmd)

                                val origSteamInterfaces = File("${imageFs.wineprefix}/dosdevices/z:/steam_interfaces.txt")
                                if (origSteamInterfaces.exists()) {
                                    val finalSteamInterfaces = File(origDll.parent, "steam_interfaces.txt")
                                    try {
                                        Files.copy(
                                            origSteamInterfaces.toPath(),
                                            finalSteamInterfaces.toPath(),
                                            StandardCopyOption.REPLACE_EXISTING,
                                        )
                                        Timber.i("Copied steam_interfaces.txt to ${finalSteamInterfaces.absolutePath}")
                                    } catch (ioe: IOException) {
                                        Timber.w(ioe, "Failed to copy steam_interfaces.txt for $relDllPath")
                                    }
                                } else {
                                    Timber.w("steam_interfaces.txt not found at $origSteamInterfaces for $relDllPath")
                                }

                                Timber.i("Result of generate_interfaces_file command $genOutput")
                            } else {
                                Timber.w("DLL specified in orig_dll_path.txt not found: $origDll")
                            }
                        } catch (e: Exception) {
                            Timber.w(e, "Failed to process DLL path $relDllPath, continuing with next path")
                        }
                    }
                } else {
                    Timber.i("orig_dll_path.txt is empty; skipping interface generation")
                }
            } else {
                Timber.i("orig_dll_path.txt not present; skipping interface generation")
            }
        } catch (e: Exception) {
            Timber.e("Error running generate_interfaces_file: $e")
        }

        output = StringBuilder()

        if (!container.isLaunchRealSteam && !container.isLaunchBionicSteam) {
            val exePaths = if (container.isUnpackFiles) {
                val scanned = ContainerUtils.scanExecutablesInADrive(container.drives)
                val filtered = ContainerUtils.filterExesForUnpacking(scanned)
                if (filtered.isEmpty()) listOf(container.executablePath).filter { it.isNotEmpty() && !ContainerUtils.isAbsoluteWindowsPath(it) } else filtered
            } else {
                listOf(container.executablePath).filter { it.isNotEmpty() && !ContainerUtils.isAbsoluteWindowsPath(it) }
            }
            if (exePaths.isEmpty()) {
                Timber.w("No executable path set, skipping Steamless")
            } else {
                BootProgress.phase(BootProgress.Phase.DRM)
                for ((index, executablePath) in exePaths.withIndex()) {
                    BootProgress.update(
                        index.toFloat() / exePaths.size,
                        "${index + 1}/${exePaths.size}: ${extractExecutableBasename(executablePath)}",
                        legacy = "Handling DRM (${index + 1}/${exePaths.size})".takeIf { exePaths.size > 1 },
                    )
                    var batchFile: File? = null
                    try {
                        // Normalize path: use forward slashes for Unix format, backslashes for Windows
                        val normalizedPath = executablePath.replace('/', '\\')
                        val windowsPath = "A:\\$normalizedPath"

                        // Create a batch file that Wine can execute, to handle paths with spaces in them
                        batchFile = File(imageFs.getRootDir(), "tmp/steamless_wrapper.bat")
                        batchFile.parentFile?.mkdirs()
                        batchFile.writeText("@echo off\r\nz:\\Steamless\\Steamless.CLI.exe \"$windowsPath\"\r\n")

                        val slCmd = "wine z:\\tmp\\steamless_wrapper.bat"
                        // GW2 pad fork: never let the DRM step hang the launch. If Steamless has not
                        // finished in time (for example Wine waiting on an invisible prompt), stop Wine
                        // and carry on launching the game without the unpacked exe.
                        val slExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
                        val slFuture = slExecutor.submit<String> { guestProgramLauncherComponent.execShellCommand(slCmd) }
                        val slOutput = try {
                            slFuture.get(STEAMLESS_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                        } catch (timeout: java.util.concurrent.TimeoutException) {
                            Timber.w("Steamless did not finish within ${STEAMLESS_TIMEOUT_SECONDS}s on $executablePath; stopping Wine and continuing")
                            try {
                                guestProgramLauncherComponent.execShellCommand("wineserver -k")
                            } catch (e: Exception) {
                                Timber.w(e, "wineserver -k after Steamless timeout (non-fatal)")
                            }
                            "Steamless timed out on $executablePath\n"
                        } finally {
                            slExecutor.shutdown()
                        }
                        output.append(slOutput)
                        Timber.i("Finished processing executable. Result: $output")
                    } catch (e: Exception) {
                        Timber.e(e, "Error running Steamless on $executablePath")
                        output.append("Error processing $executablePath: ${e.message}\n")
                    } finally {
                        batchFile?.delete()
                    }

                    // Process file moving for the executable
                    try {
                        val unixPath = executablePath.replace('\\', '/')
                        val exe = File(imageFs.wineprefix + "/dosdevices/a:/" + unixPath)
                        val unpackedExe = File(
                            imageFs.wineprefix + "/dosdevices/a:/" + unixPath + ".unpacked.exe",
                        )
                        val originalExe = File(
                            imageFs.wineprefix + "/dosdevices/a:/" + unixPath + ".original.exe",
                        )

                        val windowsPathForLog = "A:\\${executablePath.replace('/', '\\')}"
                        Timber.i("Moving files for $windowsPathForLog")
                        if (exe.exists() && unpackedExe.exists()) {
                            if (originalExe.exists()) {
                                Timber.i("Original backup exists for $windowsPathForLog; skipping overwrite")
                            } else {
                                Files.copy(exe.toPath(), originalExe.toPath(), REPLACE_EXISTING)
                            }
                            Files.copy(unpackedExe.toPath(), exe.toPath(), REPLACE_EXISTING)
                            Timber.i("Successfully moved files for $windowsPathForLog")
                        } else {
                            val errorMsg =
                                "Either exe or unpacked exe does not exist for $windowsPathForLog. Exe: ${exe.exists()}, Unpacked: ${unpackedExe.exists()}"
                            Timber.w(errorMsg)
                        }
                    } catch (e: Exception) {
                        Timber.e(e, "Error moving files for $executablePath")
                    }
                }
            }
        } else {
            Timber.i("Skipping Steamless (launchRealSteam=${container.isLaunchRealSteam}, launchBionicSteam=${container.isLaunchBionicSteam}, useLegacyDRM=${container.isUseLegacyDRM}, unpackFiles=${container.isUnpackFiles})")
        }

        output = StringBuilder()
        try {
            val wsOutput = guestProgramLauncherComponent.execShellCommand("wineserver -k")
            output.append(wsOutput)
            Timber.i("Result of wineserver -k command " + output)
        } catch (e: Exception) {
            Timber.e("Error running wineserver: $e")
        }
        container.setNeedsUnpacking(false)
        Timber.d("Setting needs unpacking to false")
        container.saveData()
    } catch (e: Exception) {
        Timber.e("Error during unpacking: $e")
        onError?.invoke("Error during unpacking: ${e.message}")
    } finally {
        // no-op
    }
}

private fun extractArm64ecInputDLLs(context: Context, container: Container) {
    val inputAsset = "arm64ec_input_dlls.tzst"
    val imageFs = ImageFs.find(context)
    val wineVersion: String? = container.getWineVersion()
    Log.d("XServerDisplayActivity", "arm64ec Input DLL Extraction Verification: Container Wine version: " + wineVersion)

    // Check if the wineVersion string is not null and contains "arm64ec"
    if (wineVersion != null && wineVersion.contains("proton-9.0-arm64ec")) {
        val wineFolder: File = File(imageFs.getWinePath() + "/lib/wine/")
        Log.d("XServerDisplayActivity", "Wine version contains arm64ec. Extracting input dlls to " + wineFolder.getPath())
        val success: Boolean = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context.assets, inputAsset, wineFolder)
        if (!success) {
            Log.d("XServerDisplayActivity", "Failed to extract input dlls")
        }
    } else {
        // Updated log message for clarity
        Log.d("XServerDisplayActivity", "Wine version is not arm64ec, skipping input dlls extraction.")
    }
}

private fun extractx86_64InputDlls(context: Context, container: Container) {
    val inputAsset = "x86_64_input_dlls.tzst"
    val imageFs = ImageFs.find(context)
    val wineVersion: String? = container.getWineVersion()
    Log.d("XServerDisplayActivity", "x86_64 Input DLL Extraction Verification: Container Wine version: " + wineVersion)
    if ("proton-9.0-x86_64" == wineVersion) {
        val wineFolder: File = File(imageFs.getWinePath() + "/lib/wine/")
        Log.d("XServerDisplayActivity", "Extracting input dlls to " + wineFolder.getPath())
    } else Log.d("XServerDisplayActivity", "Wine version is not proton-9.0-x86_64, skipping input dlls extraction")
}

private suspend fun setupWineSystemFiles(
    context: Context,
    firstTimeBoot: Boolean,
    screenInfo: ScreenInfo,
    xServerState: MutableState<XServerState>,
    // xServerViewModel: XServerViewModel,
    container: Container,
    containerManager: ContainerManager,
    // shortcut: Shortcut?,
    envVars: EnvVars,
    contentsManager: ContentsManager,
    onExtractFileListener: OnExtractFileListener?,
    gameSession: Boolean,
) {
    val imageFs = ImageFs.find(context)
    val appVersion = AppUtils.getVersionCode(context).toString()
    val imgVersion = imageFs.getVersion().toString()
    var containerDataChanged = false

    val appliedContainerVariant = container.getExtra("appliedContainerVariant")
    val appliedWineVersion = container.getExtra("appliedWineVersion")
    val markersMissing = appliedContainerVariant.isEmpty() || appliedWineVersion.isEmpty()
    val firstBoot = container.getExtra("appVersion").isEmpty()
    val imgVersionChanged = container.getExtra("imgVersion") != imgVersion
    val variantChanged = !markersMissing && container.containerVariant != appliedContainerVariant
    val wineVersionChanged = !markersMissing && container.wineVersion != appliedWineVersion

    if (firstBoot || imgVersionChanged || variantChanged || wineVersionChanged) {
        applyGeneralPatches(context, container, imageFs, xServerState.value.wineInfo, containerManager, onExtractFileListener)
        container.putExtra("appliedContainerVariant", container.containerVariant)
        container.putExtra("appliedWineVersion", container.wineVersion)
        container.putExtra("appVersion", appVersion)
        container.putExtra("imgVersion", imgVersion)
        containerDataChanged = true
    } else if (markersMissing) {
        // Pre-existing container: trust the on-disk prefix and adopt it as-is.
        container.putExtra("appliedContainerVariant", container.containerVariant)
        container.putExtra("appliedWineVersion", container.wineVersion)
        containerDataChanged = true
    }

    check(ContainerOverlayMigrator.migrateIfNeeded(context, contentsManager, container)) {
        "No base prefix for ${container.wineVersion}, cannot launch thin container ${container.id}"
    }

    // Always refresh components files
    refreshComponentsFiles(context)

    val layers = DxWrapperSelection.layers(
        xServerState.value.dxwrapper,
        xServerState.value.dxwrapperConfig ?: KeyValueSet(),
        container.graphicsDriver,
        ::oldVulkan,
        ManifestComponentHelper.defaultVkd3dVersion(container.containerVariant),
        ManifestComponentHelper.defaultDxvkVersion(container.containerVariant),
    )
    val dxwrapper = if (layers == null) {
        dxWrapperForProton(context, container, contentsManager, xServerState.value.dxwrapper)
    } else {
        listOfNotNull(
            dxWrapperForProton(context, container, contentsManager, "dxvk-${layers.dxvk}"),
            layers.vkd3d?.let { dxWrapperForProton(context, container, contentsManager, "vkd3d-$it") },
        ).joinToString(LAYER_SEPARATOR)
    }
    if (layers != null) xServerState.value = xServerState.value.copy(dxwrapper = dxwrapper)
    val arm64DxWrapperOnX64 = !container.wineVersion.contains("arm64ec", ignoreCase = true) && listOf("d3d11.dll", "d3d12.dll").any {
        isArm64Pe(File(imageFs.rootDir, ImageFs.WINEPREFIX + "/drive_c/windows/system32/$it"))
    }
    val needReextract = ALWAYS_REEXTRACT || dxwrapper != container.getExtra("dxwrapper") || variantChanged || wineVersionChanged ||
        arm64DxWrapperOnX64

    Timber.i("needReextract is " + needReextract)
    Timber.i("dxwrapper is $dxwrapper (selected ${xServerState.value.dxwrapper})")
    Timber.i("container.getExtra(\"dxwrapper\") is " + container.getExtra("dxwrapper"))

    if (needReextract) {
        val dxWrapperApplied = extractDXWrapperFiles(
            context,
            firstTimeBoot,
            container,
            containerManager,
            dxwrapper,
            imageFs,
            contentsManager,
            onExtractFileListener,
        )
        container.putExtra("dxwrapper", if (dxWrapperApplied) dxwrapper else "")
        containerDataChanged = true
    }

    if (xServerState.value.dxwrapper == "cnc-ddraw") envVars.put("CNC_DDRAW_CONFIG_FILE", "C:\\ProgramData\\cnc-ddraw\\ddraw.ini")

    PhysXLayout.applyForLaunch(container)
    // val wincomponents = if (shortcut != null) shortcut.getExtra("wincomponents", container.winComponents) else container.winComponents
    val wincomponents = container.winComponents
    if (!wincomponents.equals(container.getExtra("wincomponents"))) {
        val previousWinComponents = container.getExtra("wincomponents", Container.FALLBACK_WINCOMPONENTS)
        val failedWinComponents = extractWinComponentFiles(context, firstTimeBoot, imageFs, container, containerManager, onExtractFileListener)
        container.putExtra("wincomponents", WinComponentInstall.appliedValue(wincomponents, previousWinComponents, failedWinComponents))
        containerDataChanged = true
    }
    // every launch, not only on a wincomponents change: containers made before the Wine 10 CLSID fix still
    // carry the winegstreamer.dll value, and a Wine version change moves the right DLL under the same toggle
    val nativeWmDecoder = KeyValueSet(wincomponents).firstOrNull { it[0] == "wmdecoder" }?.get(1) == "1"
    val builtinWmDecoderDlls = hasBuiltinWmDecoderDlls(imageFs)
    WineUtils.setWinComponentRegistryKeys(
        File(imageFs.rootDir, ImageFs.WINEPREFIX + "/system.reg"),
        "wmdecoder",
        nativeWmDecoder,
        builtinWmDecoderDlls,
    )
    WineUtils.setWmDecoderDllOverrides(
        File(imageFs.rootDir, ImageFs.WINEPREFIX + "/user.reg"),
        nativeWmDecoder,
        WineUtils.usesWineWmDecoders(container.wineVersion, builtinWmDecoderDlls),
    )

    OpenALRedist.applyForLaunch(container)
    // OpenAL audio: extract native DLLs if WINEDLLOVERRIDES mentions openal32 or soft_oal
    val dllOverrides = EnvVars(container.envVars).get("WINEDLLOVERRIDES")
    val needsOpenalDlls = dllOverrides.contains("openal32") || dllOverrides.contains("soft_oal")
    val openalState = if (needsOpenalDlls) "yes" else "no"
    if (openalState != container.getExtra("openal_dlls") || firstTimeBoot) {
        if (needsOpenalDlls) {
            val windowsDir = File(imageFs.rootDir, ImageFs.WINEPREFIX + "/drive_c/windows")

            // Download or use cached/bundled openal component
            val openalFile = WinComponentDownloader.ensureWinComponentAvailable(context, "openal") { progress ->
                Timber.d("Downloading openal component: ${(progress * 100).toInt()}%")
                BootProgress.download(BootProgress.text(R.string.boot_progress_component, "openal"), progress)
            }

            if (openalFile == null) {
                // Legacy variant: use bundled asset
                TarCompressorUtils.extract(
                    TarCompressorUtils.Type.ZSTD, context.assets,
                    "wincomponents/openal.tzst", windowsDir, onExtractFileListener,
                )
            } else {
                // Modern variant: use downloaded file
                TarCompressorUtils.extract(
                    TarCompressorUtils.Type.ZSTD, openalFile,
                    windowsDir, onExtractFileListener,
                )
            }
        }
        container.putExtra("openal_dlls", openalState)
        containerDataChanged = true
    }

    if (container.isLaunchRealSteam || container.isLaunchBionicSteam) {
        extractSteamFiles(context, container, onExtractFileListener)
    }

    // If bionic mode is off, scrub any bionic-installed files from a previous
    // enable. The Wine-side lsteamclient.dll comes from Proton's own tree in
    // non-bionic launches, and the native libsteamclient.so should not be
    // present at all unless bionic is on.
    if (!container.isLaunchBionicSteam) {
        cleanupBionicSteamAssets(imageFs)
    }

    // Better to directly update registry on every launch, no need to rely on container `desktopTheme` value
    val desktopTheme = if (gameSession) WineThemeManager.GAME_SESSION_THEME else WineThemeManager.DEFAULT_DESKTOP_THEME
    WineThemeManager.apply(context, WineThemeManager.ThemeInfo(desktopTheme), screenInfo, !gameSession)

    WineStartMenuCreator.create(context, container)
    WineUtils.createDosdevicesSymlinks(context, container)

    // Wine 11 moved TaskDialog (ordinals 344/345) into the Common-Controls 6.0 SxS assembly; heal prefixes that lack it.
    CommonControlsV6.ensureInstalled(context, container, xServerState.value.wineInfo)

    // VC++ 2005/2008 OpenMP and MFC DLLs only initialize when loaded through their SxS assembly.
    VcSideBySide.ensureInstalled(File(container.rootDir, ".wine/drive_c/windows"))

    // The EOS overlay's CEF browser needs RpcSs and BITS: without them it
    // crash-loops and EOS login fails. Force normal services only for containers
    // that actually have the overlay installed.
    val overlayInstalled = EpicOverlayManager.isOverlayInstalled(container)
    val needsOverlayServices = overlayInstalled && !container.isDisableEpicOverlay
    if (overlayInstalled && container.isDisableEpicOverlay) {
        EpicOverlayManager.removeRegistryPath(container)
    }
    if (needsOverlayServices) {
        // Prefix re-provisioning above (wine/proton version change) replaces user.reg,
        // so the overlay registry entries must be repaired here, not just at install time.
        EpicOverlayManager.ensureRegistryEntries(container)
    }
    val effectiveStartupSelection = if (needsOverlayServices) Container.STARTUP_SELECTION_NORMAL else container.startupSelection
    val startupSelection = effectiveStartupSelection.toString()
    if (startupSelection != container.getExtra("startupSelection")) {
        WineUtils.changeServicesStatus(container, effectiveStartupSelection != Container.STARTUP_SELECTION_NORMAL)
        container.putExtra("startupSelection", startupSelection)
        containerDataChanged = true
    }

    if (containerDataChanged) container.saveData()
}

private suspend fun applyGeneralPatches(
    context: Context,
    container: Container,
    imageFs: ImageFs,
    wineInfo: WineInfo,
    containerManager: ContainerManager,
    onExtractFileListener: OnExtractFileListener?,
) {
    Timber.i("Applying general patches")
    val rootDir = imageFs.getRootDir()
    val contentsManager = ContentsManager(context)
    if (container.containerVariant.equals(Container.GLIBC)) {
        FileUtils.delete(File(rootDir, "/opt/apps"))
        val downloaded = File(imageFs.getFilesDir(), "imagefs_patches_gamenative.tzst")
        Timber.i("Extracting imagefs_patches_gamenative.tzst")
        if (Arrays.asList<String?>(*context.getAssets().list("")).contains("imagefs_patches_gamenative.tzst") == true) {
            TarCompressorUtils.extract(
                TarCompressorUtils.Type.ZSTD,
                context.assets,
                "imagefs_patches_gamenative.tzst",
                rootDir,
                onExtractFileListener,
            )
        } else if (downloaded.exists()){
            TarCompressorUtils.extract(
                TarCompressorUtils.Type.ZSTD,
                downloaded,
                rootDir,
                onExtractFileListener,
            );
        }
        Timber.i("Extracting WFM from container_pattern_common.tzst")
        check(containerManager.extractContainerPatternCommonWfm(rootDir, onExtractFileListener)) {
            "Failed to extract WFM from container_pattern_common.tzst"
        }
    } else if (!container.isOverlay) {
        Timber.i("Extracting container_pattern_common.tzst")
        containerManager.extractContainerPatternCommon(rootDir, onExtractFileListener)
    }
    if (container.isOverlay) {
        check(ContainerOverlayMigrator.migrateIfNeeded(context, contentsManager, container)) {
            "No base prefix for ${container.wineVersion}, cannot switch thin container ${container.id}"
        }
    } else {
        Timber.i("Attempting to extract _container_pattern.tzst with wine version " + container.wineVersion)
        containerManager.extractContainerPatternFile(container.wineVersion, contentsManager, container.rootDir, onExtractFileListener)
        if (container.basePrefix.isNotEmpty()) {
            container.basePrefix = ""
            container.saveData()
        }
    }
    WineUtils.applySystemTweaks(context, wineInfo)
    SteamInstallScriptRegistry.clearPrefixStamps(File(container.rootDir, ".wine"))
    container.putExtra("graphicsDriver", null)
    container.putExtra("desktopTheme", null)
    container.putExtra("xaudioDllsExtracted", null)
    container.putExtra("wincomponents", null)
    container.putExtra("audioDriver", null)
    container.putExtra("startupSelection", null)
    WinlatorPrefManager.init(context)
    WinlatorPrefManager.putString("current_box64_version", "")
}

private fun hasContainerVariantChanged(container: Container, imageFs: ImageFs): Boolean {
    val appliedVariantSeen = container.getExtra("appliedContainerVariant")
    val appliedWineVersionSeen = container.getExtra("appliedWineVersion")
    val markersAvail = appliedVariantSeen.isNotEmpty() && appliedWineVersionSeen.isNotEmpty()
    val variantMismatch = markersAvail && container.containerVariant != appliedVariantSeen
    val wineVersionMismatch = markersAvail && container.wineVersion != appliedWineVersionSeen
    val imgVersionMismatch = container.getExtra("imgVersion") != imageFs.getVersion().toString()
    return variantMismatch || wineVersionMismatch || imgVersionMismatch
}

internal fun addSteamOverlayStandIn(container: Container, rootDir: File, envVars: EnvVars) {
    if (!container.isLaunchHeadlessSteam || LinuxFexHybrid.isEnabled(container)) return
    val dir = File(rootDir, "opt/steamhost-overlay")
    if (!dir.isDirectory) return
    val current = envVars.get("WINEDLLPATH")
    if (dir.path in current.split(':')) return
    envVars.put("WINEDLLPATH", if (current.isEmpty()) dir.path else "${dir.path}:$current")
}

/** Launch-time check that the container selects X11; */
internal fun resolveDisplayX11(container: Container?): Boolean {
    return container == null || Container.isX11Display(container.containerVariant, container.displayServer)
}

/**
 * The scan-out layout for buffers this process hands to SurfaceFlinger, "bgra" or "rgba": the container's
 * GNDRM_SCANOUT_LAYOUT override, else the gndrm daemon's device rule (RGBA on Android 16 with a GLES render
 * engine, which aborts surfaceflinger on a BGRA_8888 layer). The override is put in this process's
 * environment first, the way the daemon reads it, and cleared otherwise so an earlier session's does not linger.
 */
internal fun resolveScanoutLayout(container: Container): String {
    val override = EnvVars(container.envVars).get("GNDRM_SCANOUT_LAYOUT")
    try {
        if (override.isNotEmpty()) Os.setenv("GNDRM_SCANOUT_LAYOUT", override, true) else Os.unsetenv("GNDRM_SCANOUT_LAYOUT")
    } catch (e: ErrnoException) {
        Timber.w(e, "Could not set GNDRM_SCANOUT_LAYOUT")
    }
    val layout = try {
        GameNativeDrm.nativeScanoutLayout() ?: "bgra"
    } catch (e: LinkageError) {
        Timber.w(e, "Scan-out layout rule unavailable, assuming bgra")
        "bgra"
    }
    Timber.i("X11 scan-out layout %s (%s)", layout, if (override.isNotEmpty()) "container override" else "device rule")
    return layout
}

private fun refreshComponentsFiles(context: Context) {
    val extractionPairs = listOf(
        "pulseaudio-gamenative-20260919.tzst" to File(context.filesDir, "pulseaudio"),
    )

    AssetUtils.extractComponentsWithVersionCheck(
        extractionPairs,
        context.assets,
        TarCompressorUtils.Type.ZSTD
    )

    // Always refresh redirect
    val imageFs = ImageFs.find(context)
    ImageFsInstaller.installRedirectLibs(context, imageFs.rootDir)
}

/**
 * Helper function to extract a graphics driver component, downloading if needed (modern variant)
 * or using bundled assets (legacy variant).
 */
private suspend fun extractGraphicsDriverComponent(
    context: Context,
    componentId: String,
    rootDir: File,
    onExtractFileListener: OnExtractFileListener? = null
) {
    val componentFile = GraphicsDriverDownloader.ensureGraphicsDriverAvailable(context, componentId) { progress ->
        Timber.d("Downloading graphics driver $componentId: ${(progress * 100).toInt()}%")
        BootProgress.download(BootProgress.text(R.string.boot_progress_graphics_driver, componentId), progress)
    }

    if (componentFile == null) {
        // Legacy variant: use bundled asset
        Timber.d("Extracting graphics driver $componentId from bundled assets")
        TarCompressorUtils.extract(
            TarCompressorUtils.Type.ZSTD, context.assets,
            "graphics_driver/$componentId.tzst", rootDir, onExtractFileListener,
        )
    } else {
        // Modern variant: use downloaded file
        Timber.d("Extracting graphics driver $componentId from downloaded file: ${componentFile.absolutePath}")
        val extractType = if (componentFile.name.endsWith(".tar.xz")) {
            TarCompressorUtils.Type.XZ
        } else {
            TarCompressorUtils.Type.ZSTD
        }
        TarCompressorUtils.extract(
            extractType, componentFile,
            rootDir, onExtractFileListener,
        )
    }
}

/**
 * Helper function to extract a dxwrapper component, downloading if needed (modern variant)
 * or using bundled assets (legacy variant).
 */
private suspend fun extractDXWrapperComponent(
    context: Context,
    componentId: String,
    windowsDir: File,
    onExtractFileListener: OnExtractFileListener?
): Boolean {
    val componentFile = DXWrapperDownloader.ensureDXWrapperAvailable(context, componentId) { progress ->
        Timber.d("Downloading dxwrapper $componentId: ${(progress * 100).toInt()}%")
        BootProgress.download(BootProgress.text(R.string.boot_progress_dxwrapper, componentId), progress)
    }

    return if (componentFile == null) {
        // Legacy variant: use bundled asset
        Timber.d("Extracting dxwrapper $componentId from bundled assets")
        SharedComponents.extractAndLink(
            context, componentId, TarCompressorUtils.Type.ZSTD,
            "dxwrapper/$componentId.tzst", windowsDir, onExtractFileListener,
        )
    } else {
        // Modern variant: use downloaded file
        Timber.d("Extracting dxwrapper $componentId from downloaded file: ${componentFile.absolutePath}")
        SharedComponents.extractAndLink(
            context, componentId, TarCompressorUtils.Type.ZSTD,
            componentFile, windowsDir, onExtractFileListener,
        )
    }
}

/**
 * [dxWrapper] (a "dxvk-<id>" or "vkd3d-<id>" dxwrapper) as the container's Proton uses it: the manifest entry's ARM64EC
 * build on an ARM64EC Proton, when installed.
 */
private suspend fun dxWrapperForProton(context: Context, container: Container, contentsManager: ContentsManager, dxWrapper: String): String {
    val type = dxWrapper.substringBefore('-')
    if (type != ManifestContentTypes.DXVK && type != ManifestContentTypes.VKD3D) return dxWrapper
    if (!container.wineVersion.contains("arm64ec", ignoreCase = true)) return dxWrapper
    val entries = ManifestRepository.loadManifest(context).items[type].orEmpty()
    val arm64ec = "$type-" + ManifestComponentHelper.versionForProton(dxWrapper.removePrefix("$type-"), container.wineVersion, entries)
    return if (arm64ec != dxWrapper && contentsManager.getProfileByEntryName(arm64ec) != null) arm64ec else dxWrapper
}

/**
 * Applies [dxWrapper] (DXVK or VKD3D) from its content profile, else from the dxwrapper assets. When it cannot be
 * extracted, or is an ARM64 build on a Proton that is not ARM64EC, the bundled [fallback] goes in its place for this
 * launch and the result is false.
 */
private suspend fun applyDxWrapper(
    context: Context,
    container: Container,
    contentsManager: ContentsManager,
    dxWrapper: String,
    fallback: String,
    windowsDir: File,
    onExtractFileListener: OnExtractFileListener?,
): Boolean {
    val name = if (dxWrapper.startsWith("vkd3d-")) "VKD3D" else "DXVK"
    val version = fallback.substringAfter('-')
    val profile = contentsManager.getProfileByEntryName(dxWrapper)
    if (profile == null) {
        val extracted = try {
            extractDXWrapperComponent(context, dxWrapper, windowsDir, onExtractFileListener)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to get $dxWrapper")
            false
        }
        if (extracted || dxWrapper == fallback) return true
        Timber.w("$dxWrapper is not available: using $name $version for this launch")
        extractDXWrapperComponent(context, fallback, windowsDir, onExtractFileListener)
        return false
    }
    if (!container.wineVersion.contains("arm64ec", ignoreCase = true) && isArm64Build(context, profile)) {
        Timber.w("$dxWrapper is an ARM64 build and ${container.wineVersion} is not ARM64EC: using $name $version")
        if (extractDXWrapperComponent(context, fallback, windowsDir, onExtractFileListener)) {
            SnackbarManager.show(context.getString(R.string.dxwrapper_arm64_fallback, name, version))
        }
        return false
    }
    contentsManager.applyContent(profile)
    return true
}

/** The DXVK version in a launch wrapper string such as "dxvk-3.2.1-gn2-1+vkd3d-3.2-0", else the stored one. */
private fun loadedDxvkVersion(dxwrapper: String, config: KeyValueSet): String =
    dxwrapper.split(LAYER_SEPARATOR).first().takeIf { it.startsWith("dxvk-") }?.substringAfter("dxvk-") ?: config.get("version")

private fun oldVulkan(): Boolean = GPUHelper.vkGetApiVersionSafe() < GPUHelper.vkMakeVersion(1, 3, 0)

private fun isArm64Build(context: Context, profile: ContentProfile): Boolean {
    val dll = profile.fileList?.firstOrNull { it.target.startsWith("\${system32}/") && it.target.endsWith(".dll") } ?: return false
    return isArm64Pe(ContentsManager.getSourceFile(context, profile, dll.source))
}

private fun isArm64Pe(file: File): Boolean {
    val info = (if (file.isFile) PeVersionReader.read(file) else null) ?: return false
    return info.machine == PeVersionReader.MACHINE_ARM64 || info.hybrid
}

/** Returns false when the selected DXVK or VKD3D was replaced by the default for this launch (see [applyDxWrapper]). */
private suspend fun extractDXWrapperFiles(
    context: Context,
    firstTimeBoot: Boolean,
    container: Container,
    containerManager: ContainerManager,
    dxwrapper: String,
    imageFs: ImageFs,
    contentsManager: ContentsManager,
    onExtractFileListener: OnExtractFileListener?,
): Boolean {
    var dxWrapperApplied = true
    val dlls = arrayOf(
        "d3d10.dll",
        "d3d10_1.dll",
        "d3d10core.dll",
        "d3d11.dll",
        "d3d12.dll",
        "d3d12core.dll",
        "d3d8.dll",
        "d3d9.dll",
        "dxgi.dll",
        "ddraw.dll",
    )
    val splitDxWrapper = if (dxwrapper == "cnc-ddraw" || dxwrapper.startsWith("cnc-ddraw-")) {
        "cnc-ddraw"
    } else {
        dxwrapper.substringBefore('-')
    }
    if (firstTimeBoot && !container.isOverlay) cloneOriginalDllFiles(imageFs, *dlls)
    val rootDir = imageFs.getRootDir()
    val windowsDir = File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows")

    when (splitDxWrapper) {
        "wined3d" -> {
            restoreOriginalDllFiles(context, container, containerManager, imageFs, *dlls)
        }
        "cnc-ddraw" -> {
            restoreOriginalDllFiles(context, container, containerManager, imageFs, *dlls)
            val assetDir = "dxwrapper/cnc-ddraw-" + DefaultVersion.CNC_DDRAW
            val configFile = File(rootDir, ImageFs.WINEPREFIX + "/drive_c/ProgramData/cnc-ddraw/ddraw.ini")
            if (!configFile.isFile) FileUtils.copy(context, "$assetDir/ddraw.ini", configFile)
            val shadersDir = File(rootDir, ImageFs.WINEPREFIX + "/drive_c/ProgramData/cnc-ddraw/Shaders")
            FileUtils.delete(shadersDir)
            FileUtils.copy(context, "$assetDir/Shaders", shadersDir)
            TarCompressorUtils.extract(
                TarCompressorUtils.Type.ZSTD, context.assets,
                "$assetDir/ddraw.tzst", windowsDir, onExtractFileListener,
            )
        }
        else -> {
            val parts = dxwrapper.split(LAYER_SEPARATOR)
            val vkd3d = parts.firstOrNull { it.startsWith("vkd3d-") }
            val dxvk = parts.firstOrNull { !it.startsWith("vkd3d-") } ?: dxWrapperForProton(
                context, container, contentsManager,
                "dxvk-" + DxWrapperSelection.layers(
                    DxWrapperSelection.VKD3D, DXVKHelper.parseConfig(container.dxWrapperConfig), container.graphicsDriver, ::oldVulkan,
                    defaultDxvk = ManifestComponentHelper.defaultDxvkVersion(container.containerVariant),
                )!!.dxvk,
            )
            Timber.i("Extracting DXVK/D8VK DLLs for dxwrapper: $dxwrapper")
            // DXVK 2.x ships no d3d10.dll / d3d10_1.dll: put Wine's back so a 1.x copy left from an earlier
            // version does not import D3D10CoreCreateDevice@20 from the new d3d10core.dll. A 1.x package overwrites them again.
            val restored = if (vkd3d == null) {
                arrayOf("d3d10.dll", "d3d10_1.dll", "d3d12.dll", "d3d12core.dll", "ddraw.dll")
            } else {
                arrayOf("d3d10.dll", "d3d10_1.dll", "ddraw.dll")
            }
            restoreOriginalDllFiles(context, container, containerManager, imageFs, *restored)
            val dxvkFallback = ManifestComponentHelper.bundledDxvkFallback(
                dxvk.substringAfter('-'), vkd3d != null, DefaultVersion.DXVK_BUNDLED,
            )
            dxWrapperApplied = applyDxWrapper(
                context, container, contentsManager, dxvk, "dxvk-$dxvkFallback", windowsDir, onExtractFileListener,
            )
            if (vkd3d != null) {
                dxWrapperApplied = applyDxWrapper(
                    context, container, contentsManager, vkd3d, "vkd3d-${DefaultVersion.VKD3D_BUNDLED}", windowsDir, onExtractFileListener,
                ) && dxWrapperApplied
            }
            extractDXWrapperComponent(context, "d8vk-${DefaultVersion.D8VK}", windowsDir, onExtractFileListener)
        }
    }
    return dxWrapperApplied
}
private fun cloneOriginalDllFiles(imageFs: ImageFs, vararg dlls: String) {
    val rootDir = imageFs.rootDir
    val cacheDir = File(rootDir, ImageFs.CACHE_PATH + "/original_dlls")
    if (!cacheDir.isDirectory) cacheDir.mkdirs()
    val windowsDir = File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows")
    val dirnames = arrayOf("system32", "syswow64")

    for (dll in dlls) {
        for (dirname in dirnames) {
            val dllFile = File(windowsDir, "$dirname/$dll")
            if (dllFile.isFile) FileUtils.copy(dllFile, File(cacheDir, "$dirname/$dll"))
        }
    }
}
private fun restoreOriginalDllFiles(
    context: Context,
    container: Container,
    containerManager: ContainerManager,
    imageFs: ImageFs,
    vararg dlls: String,
) {
    val rootDir = imageFs.rootDir
    if (container.isOverlay) {
        val upperDir = ContainerFiles.upperDir(container)
        for (dll in dlls) {
            ContainerFiles.removeOverride(upperDir, "drive_c/windows/system32/$dll")
            ContainerFiles.removeOverride(upperDir, "drive_c/windows/syswow64/$dll")
        }
    } else if (container.containerVariant.equals(Container.GLIBC)) {
        val cacheDir = File(rootDir, ImageFs.CACHE_PATH + "/original_dlls")
        val contentsManager = ContentsManager(context)
        if (cacheDir.isDirectory) {
            val windowsDir = File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows")
            val dirnames = cacheDir.list()
            var filesCopied = 0

            for (dll in dlls) {
                var success = false
                for (dirname in dirnames!!) {
                    val srcFile = File(cacheDir, "$dirname/$dll")
                    val dstFile = File(windowsDir, "$dirname/$dll")
                    if (FileUtils.copy(srcFile, dstFile)) success = true
                }
                if (success) filesCopied++
            }

            if (filesCopied == dlls.size) return
        }

        containerManager.extractContainerPatternFile(
            container.wineVersion, contentsManager, container.rootDir,
            object : OnExtractFileListener {
                override fun onExtractFile(file: File, size: Long): File? {
                    val path = file.path
                    if (path.contains("system32/") || path.contains("syswow64/")) {
                        for (dll in dlls) {
                            if (path.endsWith("system32/$dll") || path.endsWith("syswow64/$dll")) return file
                        }
                    }
                    return null
                }
            },
        )

        if (!container.isOverlay) cloneOriginalDllFiles(imageFs, *dlls)
    } else {
        val windowsDir = File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows")
        var system32dlls: File? = null
        var syswow64dlls: File? = null

        if (container.wineVersion.contains("arm64ec")) system32dlls = File(imageFs.getWinePath() + "/lib/wine/aarch64-windows")
        else system32dlls = File(imageFs.getWinePath() + "/lib/wine/x86_64-windows")

        syswow64dlls = File(imageFs.getWinePath() + "/lib/wine/i386-windows")

        for (dll in dlls) {
            var srcFile = File(system32dlls, dll)
            var dstFile = File(windowsDir, "system32/" + dll)
            FileUtils.copy(srcFile, dstFile)
            srcFile = File(syswow64dlls, dll)
            dstFile = File(windowsDir, "syswow64/" + dll)
            FileUtils.copy(srcFile, dstFile)
        }
    }
}
private fun hasBuiltinWmDecoderDlls(imageFs: ImageFs): Boolean =
    File(imageFs.getWinePath(), "lib/wine/i386-windows/wmvdecod.dll").exists() &&
        File(imageFs.getWinePath(), "lib/wine/i386-windows/wmadmod.dll").exists()

private suspend fun extractWinComponentFiles(
    context: Context,
    firstTimeBoot: Boolean,
    imageFs: ImageFs,
    container: Container,
    containerManager: ContainerManager,
    // shortcut: Shortcut?,
    onExtractFileListener: OnExtractFileListener?,
): Set<String> {
    val rootDir = imageFs.rootDir
    val windowsDir = File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows")
    val systemRegFile = File(rootDir, ImageFs.WINEPREFIX + "/system.reg")
    val failed = linkedSetOf<String>()

    try {
        val wincomponentsJSONObject = JSONObject(FileUtils.readString(context, "wincomponents/wincomponents.json"))
        val dlls = mutableListOf<String>()
        // val wincomponents = if (shortcut != null) shortcut.getExtra("wincomponents", container.winComponents) else container.winComponents
        val wincomponents = container.winComponents

        if (firstTimeBoot) {
            for (wincomponent in KeyValueSet(wincomponents)) {
                val dlnames = wincomponentsJSONObject.getJSONArray(wincomponent[0])
                for (i in 0 until dlnames.length()) {
                    val dlname = dlnames.getString(i)
                    dlls.add(if (!dlname.endsWith(".exe")) "$dlname.dll" else dlname)
                }
            }

            if (!container.isOverlay) cloneOriginalDllFiles(imageFs, *dlls.toTypedArray())
            dlls.clear()
        }

        val oldWinComponentsMap = KeyValueSet(container.getExtra("wincomponents", Container.FALLBACK_WINCOMPONENTS)).associate { it[0] to it[1] }

        for (wincomponent in KeyValueSet(wincomponents)) {
            val oldValue = oldWinComponentsMap[wincomponent[0]]
            if (oldValue == null){

                Timber.d("Wincomponent ${wincomponent[0]} does not exist in oldwincomponents, skipping")
            }
            if (oldValue == wincomponent[1] && !firstTimeBoot) continue
            val identifier = wincomponent[0]
            val useNative = wincomponent[1].equals("1")
            val extractDir = if (identifier == PhysXLayout.COMPONENT) windowsDir.parentFile!! else windowsDir

            if (!container.wineVersion.contains("arm64ec") && identifier.contains("opengl") && useNative) continue

            // Note: GameNative do not bundle directinput and directinput8 dlls, need to skip them and use wine/proton dll instead
            if (useNative && (identifier != "directinput8" && identifier != "directinput")) {
                val placed = (onExtractFileListener == null && RedistInstallerExtractor.placeComponent(context, container, identifier, windowsDir)) ||
                    WinComponentInstall.attempt(identifier) {
                        // Download or use cached/bundled wincomponent
                        val componentFile = WinComponentDownloader.ensureWinComponentAvailable(
                            context, identifier
                        ) { progress ->
                            Timber.d("Downloading wincomponent $identifier: ${(progress * 100).toInt()}%")
                            BootProgress.download(BootProgress.text(R.string.boot_progress_component, identifier), progress)
                        }

                        if (componentFile == null) {
                            // Legacy variant: use bundled asset
                            Timber.d("Extracting wincomponent $identifier from bundled assets")
                            TarCompressorUtils.extract(
                                TarCompressorUtils.Type.ZSTD, context.assets,
                                "wincomponents/$identifier.tzst", extractDir, onExtractFileListener,
                            )
                        } else {
                            // Modern variant: use downloaded file
                            Timber.d("Extracting wincomponent $identifier from downloaded file: ${componentFile.absolutePath}")
                            TarCompressorUtils.extract(
                                TarCompressorUtils.Type.ZSTD, componentFile,
                                extractDir, onExtractFileListener,
                            )
                        }
                    }
                if (!placed) {
                    failed += identifier
                    continue
                }
                RedistInstallerExtractor.recordVcRuntime(identifier, windowsDir, systemRegFile.parentFile!!)
            } else {
                val dlnames = wincomponentsJSONObject.getJSONArray(identifier)
                for (i in 0 until dlnames.length()) {
                    val dlname = dlnames.getString(i)
                    dlls.add(if (!dlname.endsWith(".exe")) "$dlname.dll" else dlname)
                }
            }
            WineUtils.overrideWinComponentDlls(context, container, identifier, useNative)
            WineUtils.setWinComponentRegistryKeys(systemRegFile, identifier, useNative, hasBuiltinWmDecoderDlls(imageFs))
        }

        if (!dlls.isEmpty()) restoreOriginalDllFiles(context, container, containerManager, imageFs, *dlls.toTypedArray())
    } catch (e: JSONException) {
        Timber.e("Failed to read JSON: $e")
    } finally {
        RedistInstallerExtractor.clearCache()
    }
    return failed
}

private suspend fun extractGraphicsDriverFiles(
    context: Context,
    graphicsDriver: String,
    dxwrapper: String,
    dxwrapperConfig: KeyValueSet,
    container: Container,
    envVars: EnvVars,
    firstTimeBoot: Boolean,
    vkbasaltConfig: String,
    sessionDisplay: SessionDisplay,
) {
    if (container.containerVariant.equals(Container.GLIBC)) {
        // Get the configured driver version or use default
        val turnipVersion =
            container.graphicsDriverVersion.takeIf { it.isNotEmpty() && graphicsDriver == "turnip" } ?: DefaultVersion.TURNIP
        val virglVersion = container.graphicsDriverVersion.takeIf { it.isNotEmpty() && graphicsDriver == "virgl" } ?: DefaultVersion.VIRGL
        val zinkVersion = container.graphicsDriverVersion.takeIf { it.isNotEmpty() && graphicsDriver == "zink" } ?: DefaultVersion.ZINK
        val adrenoVersion =
            container.graphicsDriverVersion.takeIf { it.isNotEmpty() && graphicsDriver == "adreno" } ?: DefaultVersion.ADRENO
        val sd8EliteVersion =
            container.graphicsDriverVersion.takeIf { it.isNotEmpty() && graphicsDriver == "sd-8-elite" } ?: DefaultVersion.SD8ELITE

        var cacheId = graphicsDriver
        if (graphicsDriver == "turnip") {
            cacheId += "-" + turnipVersion + "-" + zinkVersion
            if (GPUInformation.isAdreno710_720_732(context)) {
                val userEnvVars = EnvVars(container.envVars)
                val tuDebug = userEnvVars.get("TU_DEBUG")
                if (!tuDebug.contains("gmem")) userEnvVars.put("TU_DEBUG", (if (!tuDebug.isEmpty()) "$tuDebug," else "") + "gmem")
                container.envVars = userEnvVars.toString()
            } else if (turnipVersion == "25.2.0" || turnipVersion == "25.3.0") {
                envVars.put("TU_DEBUG", "sysmem");
            }
        } else if (graphicsDriver == "virgl") {
            cacheId += "-" + DefaultVersion.VIRGL
        } else if (graphicsDriver == "vortek" || graphicsDriver == "adreno" || graphicsDriver == "sd-8-elite") {
            cacheId += "-" + DefaultVersion.VORTEK
        }

        val imageFs = ImageFs.find(context)
        val configDir = imageFs.configDir
        val sentinel = File(configDir, ".current_graphics_driver")   // lives in shared tree
        val onDiskId = sentinel.takeIf { it.exists() }?.readText() ?: ""
        val changed = ALWAYS_REEXTRACT || cacheId != container.getExtra("graphicsDriver") || cacheId != onDiskId
        Timber.i("Changed is " + changed + " will re-extract drivers accordingly.")
        val rootDir = imageFs.rootDir
        envVars.put("vblank_mode", "0")

        if (changed) {
            FileUtils.delete(File(imageFs.lib32Dir, "libvulkan_freedreno.so"))
            FileUtils.delete(File(imageFs.lib64Dir, "libvulkan_freedreno.so"))
            FileUtils.delete(File(imageFs.lib64Dir, "libvulkan_vortek.so"))
            FileUtils.delete(File(imageFs.lib32Dir, "libvulkan_vortek.so"))
            FileUtils.delete(File(imageFs.lib32Dir, "libGL.so.1.7.0"))
            FileUtils.delete(File(imageFs.lib64Dir, "libGL.so.1.7.0"))
            val vulkanICDDir = File(rootDir, "/usr/share/vulkan/icd.d")
            FileUtils.delete(vulkanICDDir)
            vulkanICDDir.mkdirs()
            container.putExtra("graphicsDriver", cacheId)
            container.saveData()
            if (!sentinel.exists()) {
                sentinel.parentFile?.mkdirs()
                sentinel.createNewFile()
            }
            sentinel.writeText(cacheId)
        }
        if (dxwrapper.contains("dxvk")) {
            DXVKHelper.setEnvVars(context, dxwrapperConfig, envVars, loadedDxvkVersion(dxwrapper, dxwrapperConfig))
        }
        if (dxwrapper.contains("vkd3d")) {
            DXVKHelper.setVKD3DEnvVars(context, dxwrapperConfig, envVars)
        }

        if (graphicsDriver == "turnip") {
            envVars.put("GALLIUM_DRIVER", "zink")
            envVars.put("TU_OVERRIDE_HEAP_SIZE", "4096")
            if (!envVars.has("MESA_VK_WSI_PRESENT_MODE")) envVars.put("MESA_VK_WSI_PRESENT_MODE", "mailbox")
            envVars.put("vblank_mode", "0")

            if (!GPUInformation.isAdreno6xx(context) && !GPUInformation.isAdreno710_720_732(context)) {
                val userEnvVars = EnvVars(container.envVars)
                val tuDebug = userEnvVars.get("TU_DEBUG")
                if (!tuDebug.contains("sysmem")) userEnvVars.put("TU_DEBUG", (if (!tuDebug.isEmpty()) "$tuDebug," else "") + "sysmem")
                container.envVars = userEnvVars.toString()
            }

            if (changed) {
                extractGraphicsDriverComponent(context, "turnip-$turnipVersion", rootDir)
                extractGraphicsDriverComponent(context, "zink-$zinkVersion", rootDir)
            }
        } else if (graphicsDriver == "virgl") {
            envVars.put("GALLIUM_DRIVER", "virpipe")
            envVars.put("VIRGL_NO_READBACK", "true")
            envVars.put("VIRGL_SERVER_PATH", imageFs.getRootDir().getPath() + UnixSocketConfig.VIRGL_SERVER_PATH)
            envVars.put("MESA_EXTENSION_OVERRIDE", "-GL_EXT_vertex_array_bgra")
            envVars.put("MESA_GL_VERSION_OVERRIDE", "3.1")
            envVars.put("vblank_mode", "0")
            if (changed) {
                extractGraphicsDriverComponent(context, "virgl-$virglVersion", rootDir)
            }
        } else if (graphicsDriver == "vortek") {
            Timber.i("Setting Vortek env vars")
            envVars.put("GALLIUM_DRIVER", "zink")
            envVars.put("ZINK_CONTEXT_THREADED", "1")
            envVars.put("MESA_GL_VERSION_OVERRIDE", "3.3")
            envVars.put("WINEVKUSEPLACEDADDR", "1")
            envVars.put("VORTEK_SERVER_PATH", imageFs.getRootDir().getPath() + UnixSocketConfig.VORTEK_SERVER_PATH)
            Timber.i("dxwrapper is " + dxwrapper)
            if (dxwrapper.contains("dxvk")) {
                envVars.put("WINE_D3D_CONFIG", "renderer=gdi")
            }
            if (changed) {
                extractGraphicsDriverComponent(context, "vortek-2.1", rootDir)
                extractGraphicsDriverComponent(context, "zink-22.2.5", rootDir)
            }
        } else if (graphicsDriver == "adreno" || graphicsDriver == "sd-8-elite") {
            val assetZip = if (graphicsDriver == "adreno") "Adreno_${adrenoVersion}_adpkg.zip" else "SD8Elite_${sd8EliteVersion}.zip"

            val componentRoot = com.winlator.core.GeneralComponents.getComponentDir(
                com.winlator.core.GeneralComponents.Type.ADRENOTOOLS_DRIVER,
                context,
            )

            // Download or get cached core driver
            val driverFile = CoreDriverDownloader.ensureCoreDriverAvailable(context, assetZip) { progress ->
                Timber.d("Downloading core driver $assetZip: ${(progress * 100).toInt()}%")
                BootProgress.download(BootProgress.text(R.string.boot_progress_core_driver, assetZip), progress)
            }

            // Read manifest name from zip to determine folder name
            val identifier = if (driverFile != null) {
                // Modern variant: read from downloaded file
                com.winlator.core.FileUtils.readZipManifestNameFromFile(driverFile) ?: assetZip.substringBeforeLast('.')
            } else {
                // Legacy variant: read from assets
                readZipManifestNameFromAssets(context, assetZip) ?: assetZip.substringBeforeLast('.')
            }

            // Only (re)extract if changed
            val adrenoCacheId = "${graphicsDriver}-${identifier}"
            val needsExtract = changed || adrenoCacheId != container.getExtra("graphicsDriverAdreno")

            if (needsExtract) {
                val destinationDir = File(componentRoot.toString())
                if (destinationDir.isDirectory) {
                    FileUtils.delete(destinationDir)
                }
                destinationDir.mkdirs()

                if (driverFile != null) {
                    // Modern variant: extract from downloaded file
                    Timber.d("Extracting core driver from downloaded file: ${driverFile.absolutePath}")
                    com.winlator.core.FileUtils.extractZipFromFile(driverFile, destinationDir)
                } else {
                    // Legacy variant: extract from assets
                    Timber.d("Extracting core driver from bundled assets: $assetZip")
                    com.winlator.core.FileUtils.extractZipFromAssets(context, assetZip, destinationDir)
                }

                val targetLibName = "vulkan.adreno.so"

                // Update cache and only the adrenotoolsDriver key within graphics driver config
                container.putExtra("graphicsDriverAdreno", adrenoCacheId)
                container.saveData()
            }
            envVars.put("GALLIUM_DRIVER", "zink")
            envVars.put("ZINK_CONTEXT_THREADED", "1")
            envVars.put("MESA_GL_VERSION_OVERRIDE", "3.3")
            envVars.put("WINEVKUSEPLACEDADDR", "1")
            envVars.put("VORTEK_SERVER_PATH", imageFs.getRootDir().getPath() + UnixSocketConfig.VORTEK_SERVER_PATH)
            Timber.i("dxwrapper is " + dxwrapper)
            if (dxwrapper.contains("dxvk")) {
                envVars.put("WINE_D3D_CONFIG", "renderer=gdi")
            }
            if (changed) {
                extractGraphicsDriverComponent(context, "vortek-2.1", rootDir)
                extractGraphicsDriverComponent(context, "zink-22.2.5", rootDir)
            }
        }
    } else {
        var adrenoToolsDriverId: String? = ""
        val selectedDriverVersion: String?
        val graphicsDriverConfig = KeyValueSet(container.getGraphicsDriverConfig())
        val imageFs = ImageFs.find(context)

        val currentWrapperVersion: String? = graphicsDriverConfig.get("version", DefaultVersion.WRAPPER)
        val isAdrenotoolsTurnip: String? = graphicsDriverConfig.get("adrenotoolsTurnip", "1") // Default to "1"

        selectedDriverVersion = currentWrapperVersion

        adrenoToolsDriverId =
            if (selectedDriverVersion!!.contains(DefaultVersion.WRAPPER)) DefaultVersion.WRAPPER else selectedDriverVersion
        Log.d("GraphicsDriverExtraction", "Adrenotools DriverID: " + adrenoToolsDriverId)

        val rootDir: File? = imageFs.getRootDir()

        if (dxwrapper.contains("dxvk")) {
            DXVKHelper.setEnvVars(context, dxwrapperConfig, envVars, loadedDxvkVersion(dxwrapper, dxwrapperConfig))
            if (dxwrapper.split(LAYER_SEPARATOR).first() == "dxvk-1.11.1-sarek") {
                Timber.tag("GraphicsDriverExtraction").d("Disabling Wrapper PATCH_OPCONSTCOMP SPIR-V pass")
                envVars.put("WRAPPER_NO_PATCH_OPCONSTCOMP", "1")
            }
        }
        if (dxwrapper.contains("vkd3d")) {
            DXVKHelper.setVKD3DEnvVars(context, dxwrapperConfig, envVars)
        }

        val useDRI3: Boolean = container.isUseDRI3
        if (!useDRI3) {
            envVars.put("MESA_VK_WSI_DEBUG", "sw")
        }

        if (currentWrapperVersion.lowercase(Locale.getDefault())
                .contains("turnip") && isAdrenotoolsTurnip == "0"
        ) envVars.put("VK_ICD_FILENAMES", imageFs.getShareDir().path + "/vulkan/icd.d/freedreno_icd.aarch64.json")
        else envVars.put("VK_ICD_FILENAMES", imageFs.getShareDir().path + "/vulkan/icd.d/wrapper_icd.aarch64.json")
        envVars.put("GALLIUM_DRIVER", "zink")
        if (sessionDisplay == SessionDisplay.X11) envVars.put("LIBGL_KOPPER_DISABLE", "true")

        if (currentWrapperVersion.lowercase(Locale.getDefault()).contains("turnip")
            && GPUInformation.isAdreno710_720_732(context)) {
            var tuDebug = envVars.get("TU_DEBUG").replace("sysmem", "gmem")
            if (!tuDebug.contains("gmem")) tuDebug = (if (tuDebug.isEmpty()) "" else "$tuDebug,") + "gmem"
            envVars.put("TU_DEBUG", tuDebug)
        }

        // 1. Get the main WRAPPER selection (e.g., "Wrapper-v2") from the class field.
        val mainWrapperSelection: String = graphicsDriver

        // 2. Get the WRAPPER that was last saved to the container's settings.
        val lastInstalledMainWrapper = container.getExtra("lastInstalledMainWrapper")

        // 3. Check if we need to extract a new wrapper file.
        if (ALWAYS_REEXTRACT || firstTimeBoot || mainWrapperSelection != lastInstalledMainWrapper) {
            // We only extract if the selection is actually a wrapper file.
            if (mainWrapperSelection.lowercase(Locale.getDefault()).startsWith("wrapper")) {
                val wrapperComponentId = mainWrapperSelection.lowercase(Locale.getDefault())
                Log.d("GraphicsDriverExtraction", "WRAPPER selection changed or first boot. Extracting: $wrapperComponentId")
                try {
                    val wrapperContentsManager = ContentsManager(context)
                    val wrapperProfile: ContentProfile? =
                        wrapperContentsManager.getProfileByEntryName(wrapperComponentId)
                    if (wrapperProfile != null) {
                        Timber.d("Applying user-defined wrapper content profile: $wrapperComponentId")
                        wrapperContentsManager.applyContent(wrapperProfile)
                    } else {
                        extractGraphicsDriverComponent(context, wrapperComponentId, rootDir!!)
                    }
                    // After success, save the new version so we don't re-extract next time.
                    container.putExtra("lastInstalledMainWrapper", mainWrapperSelection)
                    container.saveData()
                } catch (e: Exception) {
                    throw IllegalStateException(
                        "Failed to install graphics driver '$wrapperComponentId'. An internet connection is required the first time this driver is used.",
                        e,
                    )
                }
                Log.d("XServerDisplayActivity", "First time container boot, extracting extra_libs.tzst")
                extractGraphicsDriverComponent(context, "extra_libs", rootDir!!)
                val renderer = GPUInformation.getRenderer(null, null)
                if (container.wineVersion.contains("arm64ec") && renderer?.contains("Mali") != true) {
                    extractGraphicsDriverComponent(
                        context,
                        "zink_dlls",
                        File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows")
                    )
                }
            }
        }

        if (adrenoToolsDriverId !== "System") {
            val adrenotoolsManager: AdrenotoolsManager = AdrenotoolsManager(context)
            adrenotoolsManager.setDriverById(envVars, imageFs, adrenoToolsDriverId)
        }

        var vulkanVersion = graphicsDriverConfig.get("vulkanVersion") ?: "1.0"
        val vulkanVersionPatch = GPUHelper.vkVersionPatch()

        vulkanVersion = "$vulkanVersion.$vulkanVersionPatch"
        envVars.put("WRAPPER_VK_VERSION", vulkanVersion)

        val blacklistedExtensions: String? = graphicsDriverConfig.get("blacklistedExtensions")
        envVars.put("WRAPPER_EXTENSION_BLACKLIST", blacklistedExtensions)

        val gpuName = graphicsDriverConfig.get("gpuName")
        if (gpuName != "Device") {
            envVars.put("WRAPPER_DEVICE_NAME", GPUInformation.getCardNameFromGPUName(context, gpuName))
            envVars.put("WRAPPER_DEVICE_ID", GPUInformation.getDeviceIdFromGPUName(context, gpuName))
            envVars.put("WRAPPER_VENDOR_ID", GPUInformation.getVendorIdFromGPUName(context, gpuName))
        }

        val maxDeviceMemory: String? = graphicsDriverConfig.get("maxDeviceMemory", "0")
        if (maxDeviceMemory != null && maxDeviceMemory.toInt() > 0)
            envVars.put("WRAPPER_VMEM_MAX_SIZE", maxDeviceMemory)

        val presentMode = graphicsDriverConfig.get("presentMode")
        if (presentMode.contains("immediate")) {
            envVars.put("WRAPPER_MAX_IMAGE_COUNT", "1")
        }
        envVars.put("MESA_VK_WSI_PRESENT_MODE", presentMode)

        val resourceType = graphicsDriverConfig.get("resourceType")
        envVars.put("WRAPPER_RESOURCE_TYPE", resourceType)

        val syncFrame = graphicsDriverConfig.get("syncFrame")
        if (syncFrame == "1") envVars.put("MESA_VK_WSI_DEBUG", "forcesync")

        val disablePresentWait = graphicsDriverConfig.get("disablePresentWait")
        envVars.put("WRAPPER_DISABLE_PRESENT_WAIT", disablePresentWait)

        val isWrapperGamenative = graphicsDriver.equals("wrapper-gamenative", ignoreCase = true)
        val vendorId = GPUInformation.getVendorID(null, null)
        val isAdreno = vendorId == 0x5143
        val isXclipse = vendorId == 0x144D
        val excludeBcnCompute = isAdreno || (isWrapperGamenative && isXclipse)
        val bcnEmulation = graphicsDriverConfig.get("bcnEmulation")
        val bcnEmulationType = graphicsDriverConfig.get("bcnEmulationType")
        when (bcnEmulation) {
            "auto" -> {
                if (bcnEmulationType.equals("compute") && !excludeBcnCompute) {
                    envVars.put("ENABLE_BCN_COMPUTE", "1");
                    envVars.put("BCN_COMPUTE_AUTO", "1");
                }
                envVars.put("WRAPPER_EMULATE_BCN", "3");
            }
            "full" -> {
                if (bcnEmulationType.equals("compute") && !excludeBcnCompute) {
                    envVars.put("ENABLE_BCN_COMPUTE", "1");
                    envVars.put("BCN_COMPUTE_AUTO", "0");
                }
                envVars.put("WRAPPER_EMULATE_BCN", "2");
            }
            "none" -> envVars.put("WRAPPER_EMULATE_BCN", "0")
            else -> envVars.put("WRAPPER_EMULATE_BCN", "1")
        }

        val bcnEmulationCache = graphicsDriverConfig.get("bcnEmulationCache")
        envVars.put("WRAPPER_USE_BCN_CACHE", bcnEmulationCache)

        val transcoder = graphicsDriverConfig.get("transcoder", "cpu")
        envVars.put("WRAPPER_BCN_GPU", if (transcoder.equals("gpu", ignoreCase = true)) "1" else "0")

        val wrapperQuality = graphicsDriverConfig.get("quality", "low")
        envVars.put("WRAPPER_ASTC_BLOCK", if (wrapperQuality.equals("high", ignoreCase = true)) "4x4" else "8x8")

        if (!vkbasaltConfig.isEmpty()) {
            envVars.put("ENABLE_VKBASALT", "1")
            envVars.put("VKBASALT_CONFIG", vkbasaltConfig)
        }
    }
}

private fun buildVkBasaltConfig(
    effect: String,
    sharpnessLevel: Int,
    sharpnessDenoise: Int,
): String {
    val normalizedEffect = effect.trim().lowercase(Locale.getDefault())
    val normalizedSharpness = sharpnessLevel.coerceIn(0, 100) / 100.0
    val normalizedDenoise = sharpnessDenoise.coerceIn(0, 100) / 100.0
    return when (normalizedEffect) {
        "cas" -> "effects=cas;casSharpness=$normalizedSharpness;enableOnLaunch=True"
        "dls" -> "effects=dls;dlsSharpness=$normalizedSharpness;dlsDenoise=$normalizedDenoise;enableOnLaunch=True"
        else -> ""
    }
}

private fun extractSteamFiles(
    context: Context,
    container: Container,
    onExtractFileListener: OnExtractFileListener?,
) {
    val imageFs = ImageFs.find(context)
    val steamExe = File(
        imageFs.rootDir.absolutePath,
        ImageFs.WINEPREFIX + "/drive_c/Program Files (x86)/Steam/steam.exe",
    )

    if (container.isLaunchBionicSteam) {
        val steamDir = steamExe.parentFile ?: return
        steamDir.mkdirs()
        val staleSessionFiles = listOf(
            File(steamDir, ".gamenative_headless"),
            File(steamDir, "config/config.vdf"),
            File(steamDir, "config/loginusers.vdf"),
            File(steamDir, "local.vdf"),
            File(
                imageFs.rootDir,
                ImageFs.WINEPREFIX + "/drive_c/users/${ImageFs.USER}/AppData/Local/Steam/local.vdf",
            ),
            File(imageFs.rootDir, "/opt/apps/steam-token.exe"),
        )
        for (f in staleSessionFiles) {
            try {
                if (Files.deleteIfExists(f.toPath())) {
                    Timber.i("Deleted stale session file ${f.absolutePath} (bionic mode)")
                }
            } catch (e: IOException) {
                Timber.w(e, "Failed to delete ${f.absolutePath}")
            }
        }

        val steamclientDllsArchive = File(imageFs.getFilesDir(), "steamclient-dlls-20260619.tzst")
        if (steamclientDllsArchive.exists()) {
            Timber.i("Extracting steamclient-dlls.tzst (genuine Valve steamclient.dll for SteamStub)")
            TarCompressorUtils.extract(
                TarCompressorUtils.Type.ZSTD,
                steamclientDllsArchive,
                imageFs.getRootDir(),
                onExtractFileListener,
            )
        } else {
            Timber.e("steamclient-dlls-20260619.tzst missing at ${steamclientDllsArchive.absolutePath}")
        }

        try {
            val steamExeSource = File(imageFs.getFilesDir(), BionicSteamAssetsDependency.steamExeAssetFor(container))
            if (!steamExeSource.exists()) {
                Timber.e("steam.exe cache missing at ${steamExeSource.absolutePath} (expected from BionicSteamAssetsDependency)")
            } else {
                steamExeSource.inputStream().use { input ->
                    Files.copy(input, steamExe.toPath(), REPLACE_EXISTING)
                }
            }
        } catch (e: IOException) {
            Timber.e(e, "Failed to copy cached steam.exe")
        }

        // Re-extract the active Proton's lsteamclient into its tree + prefix every boot,
        // so switching a container's Proton version can't leave a stale ABI-mismatched build.
        BionicSteamAssetsDependency.extractLsteamclientIntoPrefix(context, container)

        try {
            val accountId = SteamService.userSteamId?.accountID?.toInt() ?: 0
            val userRegFile = File(container.rootDir, ".wine/user.reg")
            val steamRoot = "C:\\Program Files (x86)\\Steam"
            val activeProcessKey = "Software\\Valve\\Steam\\ActiveProcess"
            WineRegistryEditor(userRegFile).use { editor ->
                editor.setCreateKeyIfNotExist(true)
                editor.setDwordValue(activeProcessKey, "ActiveUser", accountId)
                editor.setStringValue(activeProcessKey, "SteamClientDll", "$steamRoot\\steamclient.dll")
                editor.setStringValue(activeProcessKey, "SteamClientDll64", "$steamRoot\\steamclient64.dll")
                editor.setStringValue(activeProcessKey, "Universe", "Public")
            }
            Timber.i("Set HKCU\\Software\\Valve\\Steam\\ActiveProcess registry values (bionic mode, ActiveUser=$accountId)")
        } catch (e: Exception) {
            Timber.e(e, "Failed to write ActiveProcess registry values")
        }
        return
    }

    // Real-Steam mode: extract the full real-Steam tree once; subsequent boots
    val installedIsBionic = BionicSteamAssetsDependency.bionicSteamExeNames().any { name ->
        val cached = File(imageFs.getFilesDir(), name)
        cached.exists() && FileUtils.contentEquals(steamExe, cached)
    }
    val steamhostArchive = File(imageFs.getFilesDir(), app.gamenative.ui.REAL_STEAM_CLIENT_ARCHIVE)
    val steamDir = steamExe.parentFile
    val headlessMarker = steamDir?.let { File(it, ".gamenative_headless") }
    // Client binaries only; per-game data (steamapps, config, userdata, logs, appcache) is kept.
    val clearClientBinaries = {
        if (steamDir != null && steamDir.isDirectory) {
            steamDir.listFiles()?.forEach { f ->
                val n = f.name.lowercase()
                if (f.isFile && (n.endsWith(".dll") || n.endsWith(".exe") || n.endsWith(".old") || n.endsWith(".crypt"))) f.delete()
                if (f.isDirectory && (n == "bin" || n == "win64")) f.deleteRecursively()
            }
        }
    }
    if (container.isLaunchHeadlessSteam && steamhostArchive.exists()) {
        if (headlessMarker?.takeIf { it.isFile }?.readText() == steamhostArchive.name) return
        // Current Valve client tree (build 1788652215, 2026-09-03) + headless host as steam.exe.
        clearClientBinaries()
        Timber.i("Extracting ${steamhostArchive.name} (Valve client 1788652215 + headless steam.exe)")
        TarCompressorUtils.extract(
            TarCompressorUtils.Type.ZSTD,
            steamhostArchive,
            imageFs.getRootDir(),
            onExtractFileListener,
        )
        headlessMarker?.writeText(steamhostArchive.name)
        return
    }

    val headlessInstalled = headlessMarker?.exists() == true
    if (steamExe.exists() && !installedIsBionic && !headlessInstalled) return
    if (headlessInstalled) {
        clearClientBinaries()
        headlessMarker?.delete()
    }
    val downloaded = File(imageFs.getFilesDir(), "steam.tzst")
    Timber.i("Extracting steam.tzst")
    TarCompressorUtils.extract(
        TarCompressorUtils.Type.ZSTD,
        downloaded,
        imageFs.getRootDir(),
        onExtractFileListener,
    )
}

private fun cleanupBionicSteamAssets(imageFs: ImageFs) {
    val targets = listOf(
        File(imageFs.rootDir, ImageFs.WINEPREFIX + "/drive_c/windows/system32/lsteamclient.dll"),
        File(imageFs.rootDir, ImageFs.WINEPREFIX + "/drive_c/windows/syswow64/lsteamclient.dll"),
        File(imageFs.libDir, "libsteamclient.so"),
    )
    for (target in targets) {
        if (target.exists() && !target.delete()) {
            Timber.w("Failed to delete bionic-Steam asset at ${target.absolutePath}")
        }
    }
}

private fun readZipManifestNameFromAssets(context: Context, assetName: String): String? {
    return com.winlator.core.FileUtils.readZipManifestNameFromAssets(context, assetName)
}

private fun readLibraryNameFromExtractedDir(destinationDir: File): String? {
    return try {
        val manifests = destinationDir.listFiles { _, name -> name.endsWith(".json") }
        if (manifests != null && manifests.isNotEmpty()) {
            val manifest = manifests[0]
            val content = com.winlator.core.FileUtils.readString(manifest)
            val json = org.json.JSONObject(content)
            val libraryName = json.optString("libraryName", "").trim()
            if (libraryName.isNotEmpty()) libraryName else null
        } else null
    } catch (_: Exception) {
        null
    }
}
private fun changeWineAudioDriver(audioDriver: String, container: Container, imageFs: ImageFs) {
    if (audioDriver != container.getExtra("audioDriver")) {
        val rootDir = imageFs.rootDir
        val userRegFile = File(rootDir, ImageFs.WINEPREFIX + "/user.reg")
        WineRegistryEditor(userRegFile).use { registryEditor ->
            when (audioDriver) {
                "alsa", Container.AUDIO_DRIVER_GNAUDIO ->
                    registryEditor.setStringValue("Software\\Wine\\Drivers", "Audio", "alsa")
                "pulseaudio" -> registryEditor.setStringValue("Software\\Wine\\Drivers", "Audio", "pulse")
                "disabled" -> registryEditor.setStringValue("Software\\Wine\\Drivers", "Audio", "")
            }
        }
        container.putExtra("audioDriver", audioDriver)
        container.saveData()
    }
}
private fun setImagefsContainerVariant(context: Context, container: Container) {
    val imageFs = ImageFs.find(context)
    val containerVariant = container.containerVariant
    imageFs.createVariantFile(containerVariant)
}
