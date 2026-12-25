package app.gamenative

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.mutableStateOf
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.gamenative.data.EulaInfo
import app.gamenative.data.GameSource
import app.gamenative.data.SteamApp
import app.gamenative.data.filterForCountry
import app.gamenative.display.GamescopeSettings
import app.gamenative.neuralscale.NeuralscaleSettings
import app.gamenative.powercontrol.autotuning.DeviceGate
import app.gamenative.enums.AppTheme
import app.gamenative.ui.enums.AppFilter
import app.gamenative.ui.enums.HomeDestination
import app.gamenative.ui.enums.LibraryTab
import app.gamenative.ui.enums.Orientation
import app.gamenative.ui.enums.PaneType
import com.materialkolor.PaletteStyle
import com.winlator.box86_64.Box86_64Preset
import com.winlator.container.Container
import com.winlator.core.DefaultVersion
import `in`.dragonbra.javasteam.enums.EPersonaState
import java.io.IOException
import java.util.EnumSet
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import timber.log.Timber

/**
 * A universal Preference Manager that can be used anywhere within gamenative.
 * Note: King of ugly though.
 */
object PrefManager {

    // NOT Dispatchers.IO: getPref runBlocking-waits on the datastore from IO threads, so if the read also
    // needed an IO thread, enough concurrent readers would starve the pool and deadlock.
    private val dataStoreDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "PrefDataStore") }.asCoroutineDispatcher()

    private val Context.datastore by preferencesDataStore(
        name = "PluviaPreferences",
        corruptionHandler = ReplaceFileCorruptionHandler {
            Timber.e("Preferences (somehow got) corrupted, resetting.")
            emptyPreferences()
        },
        scope = CoroutineScope(dataStoreDispatcher + SupervisorJob()),
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val favoritePersistenceLock = Any()
    private var favoritePersistenceVersion = 0L

    private lateinit var dataStore: DataStore<Preferences>

    fun init(context: Context) {
        dataStore = context.datastore

        // Note: Should remove after a few release versions. we've moved to encrypted values.
        val oldPassword = stringPreferencesKey("password")
        removePref(oldPassword)

        val oldAccessToken = stringPreferencesKey("access_token")
        val oldRefreshToken = stringPreferencesKey("refresh_token")
        getPref(oldAccessToken, "").let {
            if (it.isNotEmpty()) {
                Timber.i("Converting old access token to encrypted")
                accessToken = it
                removePref(oldAccessToken)
            }
        }
        getPref(oldRefreshToken, "").let {
            if (it.isNotEmpty()) {
                Timber.i("Converting old refresh token to encrypted")
                refreshToken = it
                removePref(oldRefreshToken)
            }
        }
    }

    fun clearPreferences() {
        scope.launch {
            editPrefs { it.clear() }
        }
    }

    /**
     * Clears only Steam account/session state while preserving app-wide settings.
     *
     * This is used during Steam logout so user-configured defaults (container
     * settings, download preferences, tips, theme, etc.) are not wiped.
     */
    fun clearSteamSessionPreferences() {
        scope.launch {
            editPrefs { pref ->
                pref.remove(USER_NAME)
                pref.remove(ACCESS_TOKEN_ENC)
                pref.remove(REFRESH_TOKEN_ENC)
                pref.remove(CLIENT_ID)
                pref.remove(PERSONA_STATE)
                pref.remove(STEAM_USER_ACCOUNT_ID)
                pref.remove(STEAM_USER_STEAM_ID_64)
                pref.remove(STEAM_USER_AVATAR_HASH)
                pref.remove(STEAM_USER_NAME)
                pref.remove(STEAM_IP_COUNTRY_CODE)
                pref.remove(LAST_PICS_CHANGE_NUMBER)
                pref.remove(STEAM_GAMES_COUNT)
                pref.remove(PREFERRED_FAMILY_LENDERS_JSON)
            }
        }
    }

    fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        getPref(booleanPreferencesKey(key), defaultValue)

    fun getString(key: String, defaultValue: String): String =
        getPref(stringPreferencesKey(key), defaultValue)

    fun getFloat(key: String, defaultValue: Float): Float =
        getPref(floatPreferencesKey(key), defaultValue)

    fun setFloat(key: String, value: Float): Unit =
        setPref(floatPreferencesKey(key), value)

    @Suppress("SameParameterValue")
    private fun <T> getPref(key: Preferences.Key<T>, defaultValue: T): T = runBlocking {
        try {
            dataStore.data.first()[key] ?: defaultValue
        } catch (e: IOException) {
            Timber.w(e, "Failed to read preference ${key.name}, using default")
            defaultValue
        }
    }

    @Suppress("SameParameterValue")
    private fun <T> setPref(key: Preferences.Key<T>, value: T) {
        scope.launch {
            editPrefs { pref -> pref[key] = value }
        }
    }

    private fun <T> removePref(key: Preferences.Key<T>) {
        scope.launch {
            editPrefs { pref -> pref.remove(key) }
        }
    }

    private suspend fun editPrefs(transform: suspend (MutablePreferences) -> Unit) {
        try {
            dataStore.edit(transform)
        } catch (e: IOException) {
            Timber.e(e, "Failed to write preferences")
        }
    }

    /* Manifest Cache */
    private val COMPONENT_MANIFEST_JSON = stringPreferencesKey("component_manifest_json")
    var componentManifestJson: String
        get() = getPref(COMPONENT_MANIFEST_JSON, "")
        set(value) {
            setPref(COMPONENT_MANIFEST_JSON, value)
        }

    private val COMPONENT_MANIFEST_FETCHED_AT = longPreferencesKey("component_manifest_fetched_at")
    var componentManifestFetchedAt: Long
        get() = getPref(COMPONENT_MANIFEST_FETCHED_AT, 0L)
        set(value) {
            setPref(COMPONENT_MANIFEST_FETCHED_AT, value)
        }

    /* Latest component builds */
    private val LATEST_COMPONENTS_JSON = stringPreferencesKey("latest_components_json")
    var latestComponentsJson: String
        get() = getPref(LATEST_COMPONENTS_JSON, "")
        set(value) {
            setPref(LATEST_COMPONENTS_JSON, value)
        }

    private val LATEST_COMPONENTS_FETCHED_AT = longPreferencesKey("latest_components_fetched_at")
    var latestComponentsFetchedAt: Long
        get() = getPref(LATEST_COMPONENTS_FETCHED_AT, 0L)
        set(value) {
            setPref(LATEST_COMPONENTS_FETCHED_AT, value)
        }

    private val OPTIMIZE_DEVICE_ID = stringPreferencesKey("optimize_device_id")

    @Volatile
    private var optimizeDeviceIdCache: String? = null

    /** Random id created once; Optimize outcome reports carry only its sha256. */
    val optimizeDeviceId: String
        get() = optimizeDeviceIdCache ?: synchronized(OPTIMIZE_DEVICE_ID) {
            optimizeDeviceIdCache ?: getPref(OPTIMIZE_DEVICE_ID, "").ifEmpty {
                java.util.UUID.randomUUID().toString().also { setPref(OPTIMIZE_DEVICE_ID, it) }
            }.also { optimizeDeviceIdCache = it }
        }

    private val OPTIMIZE_LAST_ENTITLEMENT = stringPreferencesKey("optimize_last_entitlement")

    /** The newest Optimize entitlement any game's request or outcome returned, as JSON; empty when none yet. */
    var optimizeLastEntitlementJson: String
        get() = getPref(OPTIMIZE_LAST_ENTITLEMENT, "")
        set(value) {
            setPref(OPTIMIZE_LAST_ENTITLEMENT, value)
        }

    private val OPTIMIZE_LAST_ENTITLEMENT_AT = longPreferencesKey("optimize_last_entitlement_at")

    /** When [optimizeLastEntitlementJson] was received, epoch milliseconds; 0 when unknown. */
    var optimizeLastEntitlementAt: Long
        get() = getPref(OPTIMIZE_LAST_ENTITLEMENT_AT, 0L)
        set(value) {
            setPref(OPTIMIZE_LAST_ENTITLEMENT_AT, value)
        }

    private val OPTIMIZE_ACCOUNT_CHANGED_AT = longPreferencesKey("optimize_account_changed_at")

    /** When the account last signed in, signed out or changed plan, epoch milliseconds; 0 when never seen. */
    var optimizeAccountChangedAt: Long
        get() = getPref(OPTIMIZE_ACCOUNT_CHANGED_AT, 0L)
        set(value) {
            setPref(OPTIMIZE_ACCOUNT_CHANGED_AT, value)
        }

    private val OPTIMIZE_LAST_PLAN = stringPreferencesKey("optimize_last_plan")

    /** The account's plan as last refreshed, as an opaque key; empty when not seen yet. */
    var optimizeLastPlan: String
        get() = getPref(OPTIMIZE_LAST_PLAN, "")
        set(value) {
            setPref(OPTIMIZE_LAST_PLAN, value)
        }

    private val OPTIMIZE_LAST_RULES_VERSION = stringPreferencesKey("optimize_last_rules_version")

    /** The newest Optimize rules build any game's answer carried; empty when none yet. */
    var optimizeLastRulesVersion: String
        get() = getPref(OPTIMIZE_LAST_RULES_VERSION, "")
        set(value) {
            setPref(OPTIMIZE_LAST_RULES_VERSION, value)
        }

    /* PICS */
    private val LAST_PICS_CHANGE_NUMBER = intPreferencesKey("last_pics_change_number")
    var lastPICSChangeNumber: Int
        get() = getPref(LAST_PICS_CHANGE_NUMBER, 0)
        set(value) {
            setPref(LAST_PICS_CHANGE_NUMBER, value)
        }

    /* Container Default Settings */
    private val SCREEN_SIZE = stringPreferencesKey("screen_size")
    var screenSize: String
        get() = getPref(SCREEN_SIZE, PluviaApp.getDefaultScreenSize())
        set(value) {
            setPref(SCREEN_SIZE, value)
        }

    private val ENV_VARS = stringPreferencesKey("env_vars")
    var envVars: String
        get() = getPref(ENV_VARS, Container.DEFAULT_ENV_VARS)
        set(value) {
            setPref(ENV_VARS, value)
        }

    private val GRAPHICS_DRIVER = stringPreferencesKey("graphics_driver")
    var graphicsDriver: String
        get() = getPref(GRAPHICS_DRIVER, Container.DEFAULT_GRAPHICS_DRIVER)
        set(value) {
            setPref(GRAPHICS_DRIVER, value)
        }

    private val GRAPHICS_DRIVER_VERSION = stringPreferencesKey("graphics_driver_version")
    var graphicsDriverVersion: String
        get() = getPref(GRAPHICS_DRIVER_VERSION, "")
        set(value) {
            setPref(GRAPHICS_DRIVER_VERSION, value)
        }

    private val GRAPHICS_DRIVER_CONFIG = stringPreferencesKey("graphics_driver_config")
    var graphicsDriverConfig: String
        get() = getPref(GRAPHICS_DRIVER_CONFIG, Container.DEFAULT_GRAPHICSDRIVERCONFIG)
        set(value) {
            setPref(GRAPHICS_DRIVER_CONFIG, value)
        }

    private val RENDERER_PRESENT_MODE = stringPreferencesKey("renderer_present_mode")
    var rendererPresentMode: String
        get() = getPref(RENDERER_PRESENT_MODE, "fifo")
        set(value) {
            setPref(RENDERER_PRESENT_MODE, value)
        }

    private val DISPLAY_SERVER = stringPreferencesKey("display_server")
    var displayServer: String
        get() = getPref(DISPLAY_SERVER, DefaultVersion.DISPLAY_SERVER)
        set(value) {
            setPref(DISPLAY_SERVER, value)
        }

    private val GAMESCOPE_OUTPUT_RESOLUTION = stringPreferencesKey("gamescopeOutputResolution")
    var gamescopeOutputResolution: String
        get() = getPref(GAMESCOPE_OUTPUT_RESOLUTION, GamescopeSettings.OUTPUT_RESOLUTION_DEFAULT)
        set(value) {
            setPref(GAMESCOPE_OUTPUT_RESOLUTION, value)
        }

    private val GAMESCOPE_GUEST_GL = stringPreferencesKey("gamescopeGuestGl")
    var gamescopeGuestGl: String
        get() = getPref(GAMESCOPE_GUEST_GL, GamescopeSettings.GUEST_GL_DEFAULT)
        set(value) {
            setPref(GAMESCOPE_GUEST_GL, value)
        }

    private val NEURALSCALE_BACKEND = stringPreferencesKey("neuralscaleBackend")
    var neuralscaleBackend: String
        get() = getPref(NEURALSCALE_BACKEND, NeuralscaleSettings.BACKEND_DEFAULT)
        set(value) {
            setPref(NEURALSCALE_BACKEND, value)
        }

    private val NEURALSCALE_SHARPNESS = intPreferencesKey("neuralscaleSharpness")
    var neuralscaleSharpness: Int
        get() = getPref(NEURALSCALE_SHARPNESS, NeuralscaleSettings.SHARPNESS_DEFAULT)
        set(value) {
            setPref(NEURALSCALE_SHARPNESS, value)
        }

    private val NEURALSCALE_SPOOF = stringPreferencesKey("neuralscaleSpoof")
    var neuralscaleSpoof: String
        get() = getPref(NEURALSCALE_SPOOF, NeuralscaleSettings.SPOOF_DEFAULT)
        set(value) {
            setPref(NEURALSCALE_SPOOF, value)
        }

    private val NEURALSCALE_POWER = stringPreferencesKey("neuralscalePower")
    var neuralscalePower: String
        get() = getPref(NEURALSCALE_POWER, NeuralscaleSettings.POWER_DEFAULT)
        set(value) {
            setPref(NEURALSCALE_POWER, value)
        }

    private val NEURALSCALE_ULTRAPERF = booleanPreferencesKey("neuralscaleUltraPerf")
    var neuralscaleUltraPerf: Boolean
        get() = getPref(NEURALSCALE_ULTRAPERF, false)
        set(value) {
            setPref(NEURALSCALE_ULTRAPERF, value)
        }

    private val DISPLAY_RENDERER_MODE = stringPreferencesKey("display_renderer_mode")
    var displayRendererMode: String
        get() {
            val stored = getPref(DISPLAY_RENDERER_MODE, "")
            if (stored.isNotEmpty()) return stored
            return if (getPref(USE_LEGACY_RENDERER, false)) "gl" else "vulkan"
        }
        set(value) {
            setPref(DISPLAY_RENDERER_MODE, value)
        }

    private val SF_COMPAT_MODE = booleanPreferencesKey("sf_compat_mode")
    var sfCompatMode: Boolean
        get() = getPref(SF_COMPAT_MODE, true)
        set(value) {
            setPref(SF_COMPAT_MODE, value)
        }

    private val USE_LEGACY_RENDERER = booleanPreferencesKey("use_legacy_renderer")
    var useLegacyRenderer: Boolean
        get() = getPref(USE_LEGACY_RENDERER, false)
        set(value) {
            setPref(USE_LEGACY_RENDERER, value)
        }

    private val SHARPNESS_EFFECT = stringPreferencesKey("sharpness_effect")
    var sharpnessEffect: String
        get() = getPref(SHARPNESS_EFFECT, "None")
        set(value) {
            setPref(SHARPNESS_EFFECT, value)
        }

    private val SHARPNESS_LEVEL = intPreferencesKey("sharpness_level")
    var sharpnessLevel: Int
        get() = getPref(SHARPNESS_LEVEL, 100)
        set(value) {
            setPref(SHARPNESS_LEVEL, value.coerceIn(0, 100))
        }

    private val SHARPNESS_DENOISE = intPreferencesKey("sharpness_denoise")
    var sharpnessDenoise: Int
        get() = getPref(SHARPNESS_DENOISE, 100)
        set(value) {
            setPref(SHARPNESS_DENOISE, value.coerceIn(0, 100))
        }

    private val VIBRATION_INTENSITY = intPreferencesKey("vibration_intensity")
    var vibrationIntensity: Int
        get() = getPref(VIBRATION_INTENSITY, 100).coerceIn(0, 100)
        set(value) {
            setPref(VIBRATION_INTENSITY, value.coerceIn(0, 100))
        }

    private val CONTAINER_VARIANT = stringPreferencesKey("container_variant")
    var containerVariant: String
        get() = getPref(CONTAINER_VARIANT, Container.DEFAULT_VARIANT)
        set(value) {
            setPref(CONTAINER_VARIANT, value)
        }

    private val WINE_VERSION = stringPreferencesKey("wine_version")
    var wineVersion: String
        get() = getPref(WINE_VERSION, Container.DEFAULT_WINE_VERSION)
        set(value) {
            setPref(WINE_VERSION, value)
        }

    private val EMULATOR = stringPreferencesKey("emulator")
    var emulator: String
        get() = getPref(EMULATOR, Container.DEFAULT_EMULATOR)
        set(value) {
            setPref(EMULATOR, value)
        }

    private val FEXCORE_VERSION = stringPreferencesKey("fexcore_version")
    var fexcoreVersion: String
        get() = getPref(FEXCORE_VERSION, DefaultVersion.FEXCORE)
        set(value) {
            setPref(FEXCORE_VERSION, value)
        }

    private val FEXCORE_TSO_MODE = stringPreferencesKey("fexcore_tso_mode")
    var fexcoreTSOMode: String
        get() = getPref(FEXCORE_TSO_MODE, "Fast")
        set(value) {
            setPref(FEXCORE_TSO_MODE, value)
        }

    private val FEXCORE_X87_MODE = stringPreferencesKey("fexcore_x87_mode")
    var fexcoreX87Mode: String
        get() = getPref(FEXCORE_X87_MODE, "Fast")
        set(value) {
            setPref(FEXCORE_X87_MODE, value)
        }

    private val FEXCORE_MULTIBLOCK = stringPreferencesKey("fexcore_multiblock")
    var fexcoreMultiBlock: String
        get() = getPref(FEXCORE_MULTIBLOCK, "Disabled")
        set(value) {
            setPref(FEXCORE_MULTIBLOCK, value)
        }

    private val DXWRAPPER = stringPreferencesKey("dxwrapper")
    var dxWrapper: String
        get() = getPref(DXWRAPPER, Container.DEFAULT_DXWRAPPER)
        set(value) {
            setPref(DXWRAPPER, value)
        }

    private val DXWRAPPER_CONFIG = stringPreferencesKey("dxwrapperConfig")
    var dxWrapperConfig: String
        get() = getPref(DXWRAPPER_CONFIG, Container.DEFAULT_DXWRAPPERCONFIG)
        set(value) {
            setPref(DXWRAPPER_CONFIG, value)
        }

    private val AUDIO_DRIVER = stringPreferencesKey("audio_driver")
    var audioDriver: String
        get() = getPref(AUDIO_DRIVER, Container.DEFAULT_AUDIO_DRIVER)
        set(value) {
            setPref(AUDIO_DRIVER, value)
        }

    private val PULSEAUDIO_LOW_LATENCY = booleanPreferencesKey("pulseaudio_low_latency")
    var pulseaudioLowLatency: Boolean
        get() = getPref(PULSEAUDIO_LOW_LATENCY, false)
        set(value) {
            setPref(PULSEAUDIO_LOW_LATENCY, value)
        }

    private val GNAUDIO_LOW_LATENCY = booleanPreferencesKey("gnaudio_low_latency")
    var gnaudioLowLatency: Boolean
        get() = getPref(GNAUDIO_LOW_LATENCY, false)
        set(value) {
            setPref(GNAUDIO_LOW_LATENCY, value)
        }

    private val UBISOFT_CLOUD_SAVE_UPLOADS = booleanPreferencesKey("ubisoft_cloud_save_uploads")
    var ubisoftCloudSaveUploads: Boolean
        get() = getPref(UBISOFT_CLOUD_SAVE_UPLOADS, false)
        set(value) {
            setPref(UBISOFT_CLOUD_SAVE_UPLOADS, value)
        }

    private val MIC_ENABLED = booleanPreferencesKey("mic_enabled")
    var micEnabled: Boolean
        get() = getPref(MIC_ENABLED, false)
        set(value) {
            setPref(MIC_ENABLED, value)
        }

    private val WIN_COMPONENTS = stringPreferencesKey("wincomponents")
    var winComponents: String
        get() = getPref(WIN_COMPONENTS, Container.DEFAULT_WINCOMPONENTS)
        set(value) {
            setPref(WIN_COMPONENTS, value)
        }

    private val DRIVES = stringPreferencesKey("drives")
    var drives: String
        get() = getPref(DRIVES, Container.DEFAULT_DRIVES)
        set(value) {
            setPref(DRIVES, value)
        }

    private val QUICK_MENU_LAST_TAB = intPreferencesKey("quick_menu_last_tab")
    var quickMenuLastTab: Int
        get() = getPref(QUICK_MENU_LAST_TAB, 0)
        set(value) {
            setPref(QUICK_MENU_LAST_TAB, value.coerceIn(0, 9))
        }

    private val SHOW_FPS = booleanPreferencesKey("show_fps")
    var showFps: Boolean
        get() = getPref(SHOW_FPS, false)
        set(value) {
            setPref(SHOW_FPS, value)
        }

    private val PERFORMANCE_HUD_COMPACT_MODE = booleanPreferencesKey("performance_hud_compact_mode")
    var performanceHudCompactMode: Boolean
        get() = getPref(PERFORMANCE_HUD_COMPACT_MODE, false)
        set(value) {
            setPref(PERFORMANCE_HUD_COMPACT_MODE, value)
        }

    private val PERFORMANCE_HUD_SHOW_FRAME_RATE = booleanPreferencesKey("performance_hud_show_frame_rate")
    var performanceHudShowFrameRate: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_FRAME_RATE, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_FRAME_RATE, value)
        }

    private val PERFORMANCE_HUD_SHOW_CPU_USAGE = booleanPreferencesKey("performance_hud_show_cpu_usage")
    var performanceHudShowCpuUsage: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_CPU_USAGE, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_CPU_USAGE, value)
        }

    private val PERFORMANCE_HUD_SHOW_GPU_USAGE = booleanPreferencesKey("performance_hud_show_gpu_usage")
    var performanceHudShowGpuUsage: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_GPU_USAGE, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_GPU_USAGE, value)
        }

    private val PERFORMANCE_HUD_SHOW_RAM_USAGE = booleanPreferencesKey("performance_hud_show_ram_usage")
    var performanceHudShowRamUsage: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_RAM_USAGE, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_RAM_USAGE, value)
        }

    private val PERFORMANCE_HUD_SHOW_BATTERY_LEVEL = booleanPreferencesKey("performance_hud_show_battery_level")
    var performanceHudShowBatteryLevel: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_BATTERY_LEVEL, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_BATTERY_LEVEL, value)
        }

    private val PERFORMANCE_HUD_SHOW_POWER_DRAW = booleanPreferencesKey("performance_hud_show_power_draw")
    var performanceHudShowPowerDraw: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_POWER_DRAW, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_POWER_DRAW, value)
        }

    private val PERFORMANCE_HUD_SHOW_BATTERY_RUNTIME = booleanPreferencesKey("performance_hud_show_battery_runtime")
    var performanceHudShowBatteryRuntime: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_BATTERY_RUNTIME, false)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_BATTERY_RUNTIME, value)
        }

    private val PERFORMANCE_HUD_SHOW_BATTERY_TEMPERATURE = booleanPreferencesKey("performance_hud_show_battery_temperature")
    var performanceHudShowBatteryTemperature: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_BATTERY_TEMPERATURE, false)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_BATTERY_TEMPERATURE, value)
        }

    private val PERFORMANCE_HUD_SHOW_CLOCK_TIME = booleanPreferencesKey("performance_hud_show_clock_time")
    var performanceHudShowClockTime: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_CLOCK_TIME, false)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_CLOCK_TIME, value)
        }

    private val PERFORMANCE_HUD_SHOW_CPU_TEMPERATURE = booleanPreferencesKey("performance_hud_show_cpu_temperature")
    var performanceHudShowCpuTemperature: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_CPU_TEMPERATURE, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_CPU_TEMPERATURE, value)
        }

    private val PERFORMANCE_HUD_SHOW_GPU_TEMPERATURE = booleanPreferencesKey("performance_hud_show_gpu_temperature")
    var performanceHudShowGpuTemperature: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_GPU_TEMPERATURE, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_GPU_TEMPERATURE, value)
        }

    private val PERFORMANCE_HUD_SHOW_BOTTLENECK = booleanPreferencesKey("performance_hud_show_bottleneck")
    var performanceHudShowBottleneck: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_BOTTLENECK, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_BOTTLENECK, value)
        }

    private val PERFORMANCE_HUD_SHOW_FAN = booleanPreferencesKey("performance_hud_show_fan")
    var showPerformanceHudFan: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_FAN, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_FAN, value)
        }

    private val PERFORMANCE_HUD_SHOW_TUNER_CAPS = booleanPreferencesKey("performance_hud_show_tuner_caps")
    var showPerformanceHudTunerCaps: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_TUNER_CAPS, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_TUNER_CAPS, value)
        }

    private val PERFORMANCE_HUD_SHOW_FRAME_RATE_GRAPH = booleanPreferencesKey("performance_hud_show_frame_rate_graph")
    var performanceHudShowFrameRateGraph: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_FRAME_RATE_GRAPH, false)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_FRAME_RATE_GRAPH, value)
        }

    private val PERFORMANCE_HUD_SHOW_CPU_USAGE_GRAPH = booleanPreferencesKey("performance_hud_show_cpu_usage_graph")
    var performanceHudShowCpuUsageGraph: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_CPU_USAGE_GRAPH, false)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_CPU_USAGE_GRAPH, value)
        }

    private val PERFORMANCE_HUD_SHOW_GPU_USAGE_GRAPH = booleanPreferencesKey("performance_hud_show_gpu_usage_graph")
    var performanceHudShowGpuUsageGraph: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_GPU_USAGE_GRAPH, false)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_GPU_USAGE_GRAPH, value)
        }

    private val PERFORMANCE_HUD_BACKGROUND_OPACITY = floatPreferencesKey("performance_hud_background_opacity")
    var performanceHudBackgroundOpacity: Float
        get() = getPref(PERFORMANCE_HUD_BACKGROUND_OPACITY, 0.72f)
        set(value) {
            setPref(PERFORMANCE_HUD_BACKGROUND_OPACITY, value.coerceIn(0f, 1f))
        }

    private val PERFORMANCE_HUD_COLOR_INTENSITY = floatPreferencesKey("performance_hud_color_intensity")
    var performanceHudColorIntensity: Float
        get() = getPref(PERFORMANCE_HUD_COLOR_INTENSITY, 1f)
        set(value) {
            setPref(PERFORMANCE_HUD_COLOR_INTENSITY, value.coerceIn(0f, 1f))
        }

    private val PERFORMANCE_HUD_SHOW_TEXT_OUTLINE = booleanPreferencesKey("performance_hud_show_text_outline")
    var performanceHudShowTextOutline: Boolean
        get() = getPref(PERFORMANCE_HUD_SHOW_TEXT_OUTLINE, true)
        set(value) {
            setPref(PERFORMANCE_HUD_SHOW_TEXT_OUTLINE, value)
        }

    private val PERFORMANCE_HUD_SIZE = stringPreferencesKey("performance_hud_size")
    var performanceHudSize: String
        get() = getPref(PERFORMANCE_HUD_SIZE, "medium")
        set(value) {
            setPref(PERFORMANCE_HUD_SIZE, value)
        }

    private val PERFORMANCE_HUD_X_FRACTION = floatPreferencesKey("performance_hud_x_fraction")
    var performanceHudXFraction: Float
        get() = getPref(PERFORMANCE_HUD_X_FRACTION, -1f)
        set(value) {
            setPref(PERFORMANCE_HUD_X_FRACTION, value.coerceIn(-1f, 1f))
        }

    private val PERFORMANCE_HUD_Y_FRACTION = floatPreferencesKey("performance_hud_y_fraction")
    var performanceHudYFraction: Float
        get() = getPref(PERFORMANCE_HUD_Y_FRACTION, -1f)
        set(value) {
            setPref(PERFORMANCE_HUD_Y_FRACTION, value.coerceIn(-1f, 1f))
        }

    private val LAUNCH_REAL_STEAM = booleanPreferencesKey("launch_real_steam")
    var launchRealSteam: Boolean
        get() = getPref(LAUNCH_REAL_STEAM, false)
        set(value) {
            setPref(LAUNCH_REAL_STEAM, value)
        }

    private val SHOW_CONTROLLER_DEBUG_MENU = booleanPreferencesKey("show_controller_debug_menu")
    var showControllerDebugMenu: Boolean
        get() = getPref(SHOW_CONTROLLER_DEBUG_MENU, false)
        set(value) {
            setPref(SHOW_CONTROLLER_DEBUG_MENU, value)
        }

    private val LAUNCH_BIONIC_STEAM = booleanPreferencesKey("launch_bionic_steam")
    var launchBionicSteam: Boolean
        get() = getPref(LAUNCH_BIONIC_STEAM, false)
        set(value) {
            setPref(LAUNCH_BIONIC_STEAM, value)
        }

    private val FORCE_DLC = booleanPreferencesKey("force_dlc")
    var forceDlc: Boolean
        get() = getPref(FORCE_DLC, false)
        set(value) {
            setPref(FORCE_DLC, value)
        }

    private val LOCAL_SAVES_ONLY = booleanPreferencesKey("local_saves_only")
    var localSavesOnly: Boolean
        get() = getPref(LOCAL_SAVES_ONLY, false)
        set(value) {
            setPref(LOCAL_SAVES_ONLY, value)
        }

    private val STEAM_OFFLINE_MODE = booleanPreferencesKey("steam_offline_mode")
    var steamOfflineMode: Boolean
        get() = getPref(STEAM_OFFLINE_MODE, false)
        set(value) {
            setPref(STEAM_OFFLINE_MODE, value)
        }

    private val LOAD_MODS = booleanPreferencesKey("load_mods")
    var loadMods: Boolean
        get() = getPref(LOAD_MODS, false)
        set(value) {
            setPref(LOAD_MODS, value)
        }

    private val EPIC_OFFLINE_MODE = booleanPreferencesKey("epic_offline_mode")
    var epicOfflineMode: Boolean
        get() = getPref(EPIC_OFFLINE_MODE, false)
        set(value) {
            setPref(EPIC_OFFLINE_MODE, value)
        }


    private val USE_LEGACY_DRM = booleanPreferencesKey("use_legacy_drm")
    var useLegacyDRM: Boolean
        get() = getPref(USE_LEGACY_DRM, false)
        set(value) {
            setPref(USE_LEGACY_DRM, value)
        }

    private val UNPACK_FILES = booleanPreferencesKey("unpack_files")
    var unpackFiles: Boolean
        get() = getPref(UNPACK_FILES, false)
        set(value) {
            setPref(UNPACK_FILES, value)
        }

    private val FASTER_EXTERNAL_LOADING = booleanPreferencesKey("faster_external_loading")
    var fasterExternalLoading: Boolean
        get() = getPref(FASTER_EXTERNAL_LOADING, false)
        set(value) {
            setPref(FASTER_EXTERNAL_LOADING, value)
        }

    private val SUSPEND_POLICY = stringPreferencesKey("suspend_policy")
    var suspendPolicy: String
        get() = Container.normalizeSuspendPolicy(getPref(SUSPEND_POLICY, Container.SUSPEND_POLICY_MANUAL))
        set(value) {
            setPref(SUSPEND_POLICY, Container.normalizeSuspendPolicy(value))
        }

    private val CPU_LIST = stringPreferencesKey("cpu_list")
    var cpuList: String
        get() = getPref(CPU_LIST, Container.getFallbackCPUList())
        set(value) {
            setPref(CPU_LIST, value)
        }

    private val CPU_LIST_WOW64 = stringPreferencesKey("cpu_list_wow64")
    var cpuListWoW64: String
        get() = getPref(CPU_LIST_WOW64, Container.getFallbackCPUListWoW64())
        set(value) {
            setPref(CPU_LIST_WOW64, value)
        }

    private val WOW64_MODE = booleanPreferencesKey("wow64_mode")
    var wow64Mode: Boolean
        get() = getPref(WOW64_MODE, true)
        set(value) {
            setPref(WOW64_MODE, value)
        }

    private val STARTUP_SELECTION = intPreferencesKey("startup_selection")
    var startupSelection: Int
        get() = getPref(STARTUP_SELECTION, Container.STARTUP_SELECTION_ESSENTIAL.toInt())
        set(value) {
            setPref(STARTUP_SELECTION, value)
        }

    private val CONTAINER_LANGUAGE = stringPreferencesKey("container_language")
    var containerLanguage: String
        get() = getPref(CONTAINER_LANGUAGE, "english")
        set(value) {
            setPref(CONTAINER_LANGUAGE, value)
        }

    private val BOX86_PRESET = stringPreferencesKey("box86_preset")
    var box86Preset: String
        get() = getPref(BOX86_PRESET, Box86_64Preset.COMPATIBILITY)
        set(value) {
            setPref(BOX86_PRESET, value)
        }

    private val BOX64_PRESET = stringPreferencesKey("box64_preset")
    var box64Preset: String
        get() = getPref(BOX64_PRESET, Box86_64Preset.COMPATIBILITY)
        set(value) {
            setPref(BOX64_PRESET, value)
        }

    private val FEXCORE_PRESET = stringPreferencesKey("fexcore_preset")
    var fexcorePreset: String
        get() = getPref(FEXCORE_PRESET, com.winlator.fexcore.FEXCorePreset.INTERMEDIATE)
        set(value) {
            setPref(FEXCORE_PRESET, value)
        }

    private val RENDERER = stringPreferencesKey("renderer")
    var renderer: String
        get() = getPref(RENDERER, "gl")
        set(value) {
            setPref(RENDERER, value)
        }

    private val CSMT = booleanPreferencesKey("csmt")
    var csmt: Boolean
        get() = getPref(CSMT, true)
        set(value) {
            setPref(CSMT, value)
        }

    private val VIDEO_PCI_DEVICE_ID = intPreferencesKey("videoPciDeviceID")
    var videoPciDeviceID: Int
        get() = getPref(VIDEO_PCI_DEVICE_ID, 1728)
        set(value) {
            setPref(VIDEO_PCI_DEVICE_ID, value)
        }

    private val OFFSCREEN_RENDERING_MODE = stringPreferencesKey("offScreenRenderingMode")
    var offScreenRenderingMode: String
        get() = getPref(OFFSCREEN_RENDERING_MODE, "fbo")
        set(value) {
            setPref(OFFSCREEN_RENDERING_MODE, value)
        }

    private val STRICT_SHADER_MATH = booleanPreferencesKey("strictShaderMath")
    var strictShaderMath: Boolean
        get() = getPref(STRICT_SHADER_MATH, true)
        set(value) {
            setPref(STRICT_SHADER_MATH, value)
        }

    private val USE_DRI3 = booleanPreferencesKey("useDRI3")
    var useDRI3: Boolean
        get() = getPref(USE_DRI3, true)
        set(value) {
            setPref(USE_DRI3, value)
        }

    private val HDR_ENABLED = booleanPreferencesKey("hdrEnabled")
    var hdrEnabled: Boolean
        get() = getPref(HDR_ENABLED, false)
        set(value) {
            setPref(HDR_ENABLED, value)
        }

    private val VIDEO_MEMORY_SIZE = stringPreferencesKey("videoMemorySize")
    var videoMemorySize: String
        get() = getPref(VIDEO_MEMORY_SIZE, "2048")
        set(value) {
            setPref(VIDEO_MEMORY_SIZE, value)
        }

    private val MOUSE_WARP_OVERRIDE = stringPreferencesKey("mouseWarpOverride")
    var mouseWarpOverride: String
        get() = getPref(MOUSE_WARP_OVERRIDE, "disable")
        set(value) {
            setPref(MOUSE_WARP_OVERRIDE, value)
        }

    // Controller Input Defaults
    private val USE_STEAM_INPUT = booleanPreferencesKey("use_steam_input")
    var useSteamInput: Boolean
        get() = getPref(USE_STEAM_INPUT, false)
        set(value) {
            setPref(USE_STEAM_INPUT, value)
        }

    private val XINPUT_ENABLED = booleanPreferencesKey("xinput_enabled")
    var xinputEnabled: Boolean
        get() = getPref(XINPUT_ENABLED, true)
        set(value) {
            setPref(XINPUT_ENABLED, value)
        }

    private val DINPUT_ENABLED = booleanPreferencesKey("dinput_enabled")
    var dinputEnabled: Boolean
        get() = getPref(DINPUT_ENABLED, true)
        set(value) {
            setPref(DINPUT_ENABLED, value)
        }

    private val DINPUT_MAPPER_TYPE = intPreferencesKey("dinput_mapper_type")
    var dinputMapperType: Int
        get() = getPref(DINPUT_MAPPER_TYPE, 1)
        set(value) {
            setPref(DINPUT_MAPPER_TYPE, value)
        }

    // External display input mode (off|touchpad|keyboard|hybrid)
    private val EXTERNAL_DISPLAY_INPUT_MODE = stringPreferencesKey("external_display_input_mode")
    var externalDisplayInputMode: String
        get() = getPref(EXTERNAL_DISPLAY_INPUT_MODE, Container.DEFAULT_EXTERNAL_DISPLAY_MODE)
        set(value) { setPref(EXTERNAL_DISPLAY_INPUT_MODE, value) }

    private val EXTERNAL_DISPLAY_SWAP = booleanPreferencesKey("external_display_swap")
    var externalDisplaySwap: Boolean
        get() = getPref(EXTERNAL_DISPLAY_SWAP, false)
        set(value) { setPref(EXTERNAL_DISPLAY_SWAP, value) }

    // Disable Mouse Input (prevents external mouse events)
    private val DISABLE_MOUSE_INPUT = booleanPreferencesKey("disable_mouse_input")
    var disableMouseInput: Boolean
        get() = getPref(DISABLE_MOUSE_INPUT, false)
        set(value) {
            setPref(DISABLE_MOUSE_INPUT, value)
        }

    private val PORTRAIT_MODE = booleanPreferencesKey("portrait_mode")
    var portraitMode: Boolean
        get() = getPref(PORTRAIT_MODE, false)
        set(value) {
            setPref(PORTRAIT_MODE, value)
        }

    private val PORTRAIT_BELOW_CUTOUT = booleanPreferencesKey("portrait_below_cutout")
    var portraitBelowCutout: Boolean
        get() = getPref(PORTRAIT_BELOW_CUTOUT, false)
        set(value) {
            setPref(PORTRAIT_BELOW_CUTOUT, value)
        }

    private val BOX_86_VERSION = stringPreferencesKey("box86_version")
    var box86Version: String
        get() = getPref(BOX_86_VERSION, DefaultVersion.BOX86)
        set(value) {
            setPref(BOX_86_VERSION, value)
        }

    private val BOX_64_VERSION = stringPreferencesKey("box64_version")
    var box64Version: String
        get() = getPref(BOX_64_VERSION, DefaultVersion.BOX64)
        set(value) {
            setPref(BOX_64_VERSION, value)
        }

    private val EXEC_ARGS = stringPreferencesKey("exec_args")
    var execArgs: String
        get() = getPref(EXEC_ARGS, "")
        set(value) {
            setPref(EXEC_ARGS, value)
        }


    /* Recent Crash Flag */
    private val RECENTLY_CRASHED = booleanPreferencesKey("recently_crashed")
    var recentlyCrashed: Boolean
        get() = getPref(RECENTLY_CRASHED, false)
        set(value) {
            setPref(RECENTLY_CRASHED, value)
        }

    /* Login Info */
    private val CELL_ID = intPreferencesKey("cell_id")
    private val CELL_ID_MANUALLY_SET = booleanPreferencesKey("cell_id_manually_set")

    var cellId: Int
        get() = getPref(CELL_ID, 0)
        set(value) {
            setPref(CELL_ID, value)
            if (value == 0) {
                setPref(CELL_ID_MANUALLY_SET, false)
            }
        }

    var cellIdManuallySet: Boolean
        get() = getPref(CELL_ID_MANUALLY_SET, false)
        set(value) {
            setPref(CELL_ID_MANUALLY_SET, value)
        }

    private val STEAM_IP_COUNTRY_CODE = stringPreferencesKey("steam_ip_country_code")
    var steamIpCountryCode: String
        get() = getPref(STEAM_IP_COUNTRY_CODE, "")
        set(value) {
            setPref(STEAM_IP_COUNTRY_CODE, value)
        }

    private val USER_NAME = stringPreferencesKey("user_name")
    var username: String
        get() = getPref(USER_NAME, "")
        set(value) {
            setPref(USER_NAME, value)
        }

    private val ACCESS_TOKEN_ENC = byteArrayPreferencesKey("access_token_enc")
    var accessToken: String
        get() {
            val encryptedBytes = getPref(ACCESS_TOKEN_ENC, ByteArray(0))
            return if (encryptedBytes.isEmpty()) {
                ""
            } else {
                val bytes = Crypto.decrypt(encryptedBytes)
                String(bytes)
            }
        }
        set(value) {
            val bytes = Crypto.encrypt(value.toByteArray())
            setPref(ACCESS_TOKEN_ENC, bytes)
        }

    private val REFRESH_TOKEN_ENC = byteArrayPreferencesKey("refresh_token_enc")
    var refreshToken: String
        get() {
            val encryptedBytes = getPref(REFRESH_TOKEN_ENC, ByteArray(0))
            return if (encryptedBytes.isEmpty()) {
                ""
            } else {
                val bytes = Crypto.decrypt(encryptedBytes)
                String(bytes)
            }
        }
        set(value) {
            val bytes = Crypto.encrypt(value.toByteArray())
            setPref(REFRESH_TOKEN_ENC, bytes)
        }

    // Signed-in checks run during composition, and reading the token itself is a Keystore call.
    val hasRefreshToken: Boolean
        get() = getPref(REFRESH_TOKEN_ENC, ByteArray(0)).isNotEmpty()

    // Special: Because null value.
    private val CLIENT_ID = longPreferencesKey("client_id")
    var clientId: Long?
        get() = runBlocking {
            try {
                dataStore.data.first()[CLIENT_ID]
            } catch (e: IOException) {
                Timber.w(e, "Failed to read client_id preference")
                null
            }
        }
        set(value) {
            scope.launch {
                editPrefs { pref -> pref[CLIENT_ID] = value!! }
            }
        }

    private val LIBRARY_LAYOUT = intPreferencesKey("library_layout")
    var libraryLayout: PaneType
        get() {
            val value = getPref(LIBRARY_LAYOUT, PaneType.UNDECIDED.ordinal)
            return PaneType.entries.getOrNull(value) ?: PaneType.UNDECIDED
        }
        set(value) {
            setPref(LIBRARY_LAYOUT, value.ordinal)
        }

    /** The layout picked while a theme is on; [PaneType.UNDECIDED] leaves the choice to the theme. */
    private val THEMED_LIBRARY_LAYOUT = intPreferencesKey("themed_library_layout")
    var themedLibraryLayout: PaneType
        get() = PaneType.entries.getOrNull(getPref(THEMED_LIBRARY_LAYOUT, PaneType.UNDECIDED.ordinal)) ?: PaneType.UNDECIDED
        set(value) {
            setPref(THEMED_LIBRARY_LAYOUT, value.ordinal)
        }

    fun clearThemedLibraryLayout() = removePref(THEMED_LIBRARY_LAYOUT)

    private val LIBRARY_FILTER = intPreferencesKey("library_filter")
    var libraryFilter: EnumSet<AppFilter>
        get() {
            val defaultFilter = EnumSet.of(AppFilter.GAME, AppFilter.SHARED)
            if (BuildConfig.XR_BUILD) defaultFilter.add(AppFilter.VR)
            val value = getPref(LIBRARY_FILTER, AppFilter.toFlags(defaultFilter))
            return AppFilter.fromFlags(value)
        }
        set(value) {
            setPref(LIBRARY_FILTER, AppFilter.toFlags(value))
        }

    private val LIBRARY_SORT_KEY = stringPreferencesKey("library_sort_key")
    private val LIBRARY_SORT_LEGACY = intPreferencesKey("library_sort")
    var librarySortOption: app.gamenative.ui.enums.SortOption
        get() {
            // Try string key first, fall back to legacy ordinal for migration
            val keyValue = getPref(LIBRARY_SORT_KEY, "")
            return if (keyValue.isNotEmpty()) {
                app.gamenative.ui.enums.SortOption.fromKey(keyValue)
            } else {
                val ordinal = getPref(LIBRARY_SORT_LEGACY, app.gamenative.ui.enums.SortOption.INSTALLED_FIRST.ordinal)
                @Suppress("DEPRECATION")
                app.gamenative.ui.enums.SortOption.fromOrdinal(ordinal)
            }
        }
        set(value) {
            setPref(LIBRARY_SORT_KEY, value.key)
        }

    /** The sort picked while the Shelf layout is shown; null until one is picked there. */
    private val SHELF_LIBRARY_SORT = stringPreferencesKey("shelf_library_sort")
    var shelfLibrarySortOption: app.gamenative.ui.enums.SortOption?
        get() = getPref(SHELF_LIBRARY_SORT, "").takeIf { it.isNotEmpty() }?.let(app.gamenative.ui.enums.SortOption::fromKey)
        set(value) {
            if (value == null) removePref(SHELF_LIBRARY_SORT) else setPref(SHELF_LIBRARY_SORT, value.key)
        }

    private val LIBRARY_STEAM_COLLECTIONS_CACHE = stringPreferencesKey("library_steam_collections_cache")
    var librarySteamCollectionsCache: String
        get() = getPref(LIBRARY_STEAM_COLLECTIONS_CACHE, "")
        set(value) { setPref(LIBRARY_STEAM_COLLECTIONS_CACHE, value) }

    private val LIBRARY_STEAM_COLLECTIONS_SKIPPED_DYNAMIC = booleanPreferencesKey("library_steam_collections_skipped_dynamic")
    var librarySteamCollectionsSkippedDynamic: Boolean
        get() = getPref(LIBRARY_STEAM_COLLECTIONS_SKIPPED_DYNAMIC, false)
        set(value) { setPref(LIBRARY_STEAM_COLLECTIONS_SKIPPED_DYNAMIC, value) }

    private val LIBRARY_STEAM_COLLECTIONS = stringPreferencesKey("library_steam_collections")
    private const val COLLECTION_ID_SEPARATOR = "" // unit separator; cannot appear in a collection id
    var librarySteamCollections: Set<String>
        get() {
            val raw = getPref(LIBRARY_STEAM_COLLECTIONS, "")
            if (raw.isEmpty()) return emptySet()
            return raw.split(COLLECTION_ID_SEPARATOR).filter { it.isNotEmpty() }.toSet()
        }
        set(value) {
            setPref(LIBRARY_STEAM_COLLECTIONS, value.joinToString(COLLECTION_ID_SEPARATOR))
        }

    private val LIBRARY_CURATED_LISTS = stringPreferencesKey("library_curated_lists")
    var libraryCuratedLists: Set<String>
        get() {
            val raw = getPref(LIBRARY_CURATED_LISTS, "")
            if (raw.isEmpty()) return emptySet()
            return raw.split(COLLECTION_ID_SEPARATOR).filter { it.isNotEmpty() }.toSet()
        }
        set(value) {
            setPref(LIBRARY_CURATED_LISTS, value.joinToString(COLLECTION_ID_SEPARATOR))
        }

    private val LIBRARY_CURATED_LISTS_CACHE = stringPreferencesKey("library_curated_lists_cache")
    var libraryCuratedListsCache: String
        get() = getPref(LIBRARY_CURATED_LISTS_CACHE, "")
        set(value) { setPref(LIBRARY_CURATED_LISTS_CACHE, value) }

    private val LIBRARY_TAB_PREFERENCES = stringPreferencesKey("library_tab_preferences")
    var libraryTabs: List<LibraryTab>
        get() = LibraryTab.normalizeVisibleTabs(
            getPref(LIBRARY_TAB_PREFERENCES, ""),
            LibraryTab.entries.toList(),
        )
        set(value) {
            val normalized = LibraryTab.normalizeVisibleTabs(
                LibraryTab.serializeVisibleTabs(value),
                LibraryTab.entries.toList(),
            )
            setPref(LIBRARY_TAB_PREFERENCES, LibraryTab.serializeVisibleTabs(normalized))
        }

    /**
     * Get or Set the last known Persona State. See [EPersonaState]
     */
    private val PERSONA_STATE = intPreferencesKey("persona_state")
    var personaState: EPersonaState
        get() {
            val value = getPref(PERSONA_STATE, EPersonaState.Online.code())
            return EPersonaState.from(value)
        }
        set(value) {
            setPref(PERSONA_STATE, value.code())
        }

    private val STEAM_USER_ACCOUNT_ID = intPreferencesKey("steam_user_account_id")
    var steamUserAccountId: Int
        get() = getPref(STEAM_USER_ACCOUNT_ID, 0)
        set(value) {
            setPref(STEAM_USER_ACCOUNT_ID, value)
        }

    private val STEAM_USER_STEAM_ID_64 = longPreferencesKey("steam_user_steam_id_64")
    var steamUserSteamId64: Long
        get() = getPref(STEAM_USER_STEAM_ID_64, 0L)
        set(value) {
            setPref(STEAM_USER_STEAM_ID_64, value)
        }

    /**
     * Get or Set the last known avatar hash for the user.
     */
    private val STEAM_USER_AVATAR_HASH = stringPreferencesKey("steam_user_avatar_hash")
    var steamUserAvatarHash: String
        get() = getPref(STEAM_USER_AVATAR_HASH, "")
        set(value) {
            setPref(STEAM_USER_AVATAR_HASH, value)
        }

    /**
     * Get or Set the last known name for the user.
     */
    private val STEAM_USER_NAME = stringPreferencesKey("steam_user_name")
    var steamUserName: String
        get() = getPref(STEAM_USER_NAME, "")
        set(value) {
            setPref(STEAM_USER_NAME, value)
        }

    private val ALLOWED_ORIENTATION = intPreferencesKey("allowed_orientation")
    var allowedOrientation: EnumSet<Orientation>
        get() {
            val defaultValue = Orientation.toInt(
                EnumSet.of(Orientation.LANDSCAPE, Orientation.REVERSE_LANDSCAPE),
            )
            val value = getPref(ALLOWED_ORIENTATION, defaultValue)
            return Orientation.fromInt(value)
        }
        set(value) {
            setPref(ALLOWED_ORIENTATION, Orientation.toInt(value))
        }

    /**
     * Last orientation chosen with the System menu's rotate button, stored as an
     * [android.content.pm.ActivityInfo] screen orientation value so it can be
     * re-applied when the launcher starts.
     */
    private val LAUNCHER_ORIENTATION = intPreferencesKey("launcher_orientation")
    var launcherOrientation: Int
        get() = getPref(LAUNCHER_ORIENTATION, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        set(value) {
            setPref(LAUNCHER_ORIENTATION, value)
        }

    private val TIPPED = booleanPreferencesKey("tipped")
    var tipped: Boolean
        get() {
            val value = getPref(TIPPED, false)
            return value
        }
        set(value) {
            setPref(TIPPED, value)
        }

    private val HAS_ATTEMPTED_GAME_LAUNCH = booleanPreferencesKey("has_attempted_game_launch")
    var hasAttemptedGameLaunch: Boolean
        get() = getPref(HAS_ATTEMPTED_GAME_LAUNCH, false)
        set(value) {
            setPref(HAS_ATTEMPTED_GAME_LAUNCH, value)
        }

    private val LAST_LAUNCH_PITCH_TIME = longPreferencesKey("last_launch_pitch_time")
    var lastLaunchPitchTime: Long
        get() = getPref(LAST_LAUNCH_PITCH_TIME, 0L)
        set(value) {
            setPref(LAST_LAUNCH_PITCH_TIME, value)
        }

    private val LAST_WARM_PITCH_TIME = longPreferencesKey("last_warm_pitch_time")
    var lastWarmPitchTime: Long
        get() = getPref(LAST_WARM_PITCH_TIME, 0L)
        set(value) {
            setPref(LAST_WARM_PITCH_TIME, value)
        }

    private val DISCORD_RELAY_TOKEN = stringPreferencesKey("discord_relay_token")
    private val DISCORD_RELAY_TOKEN_ENC = byteArrayPreferencesKey("discord_relay_token_enc")
    val discordRelayTokenPresent = mutableStateOf(false)
    var discordRelayToken: String
        get() {
            val encryptedBytes = getPref(DISCORD_RELAY_TOKEN_ENC, ByteArray(0))
            if (encryptedBytes.isNotEmpty()) {
                return String(Crypto.decrypt(encryptedBytes))
            }
            val legacy = getPref(DISCORD_RELAY_TOKEN, "")
            if (legacy.isNotEmpty()) {
                setPref(DISCORD_RELAY_TOKEN_ENC, Crypto.encrypt(legacy.toByteArray()))
                removePref(DISCORD_RELAY_TOKEN)
            }
            return legacy
        }
        set(value) {
            if (value.isEmpty()) {
                removePref(DISCORD_RELAY_TOKEN_ENC)
            } else {
                setPref(DISCORD_RELAY_TOKEN_ENC, Crypto.encrypt(value.toByteArray()))
            }
            removePref(DISCORD_RELAY_TOKEN)
            discordRelayTokenPresent.value = value.isNotEmpty()
        }

    private val DISCORD_OAUTH_NONCE = stringPreferencesKey("discord_oauth_nonce")
    var discordOauthNonce: String
        get() = getPref(DISCORD_OAUTH_NONCE, "")
        set(value) {
            setPref(DISCORD_OAUTH_NONCE, value)
        }

    private val DISCORD_MERGE_PENDING = booleanPreferencesKey("discord_merge_pending")
    var discordMergePending: Boolean
        get() = getPref(DISCORD_MERGE_PENDING, false)
        set(value) {
            setPref(DISCORD_MERGE_PENDING, value)
        }

    private val DISCORD_LINKED_NAME = stringPreferencesKey("discord_linked_name")
    var discordLinkedName: String
        get() = getPref(DISCORD_LINKED_NAME, "")
        set(value) {
            setPref(DISCORD_LINKED_NAME, value)
        }

    private val SUPPORT_LAST_SEEN = stringPreferencesKey("support_last_seen")
    var supportLastSeen: String
        get() = getPref(SUPPORT_LAST_SEEN, "")
        set(value) {
            setPref(SUPPORT_LAST_SEEN, value)
        }

    private val GAMENATIVE_ACCESS_TOKEN_ENC = byteArrayPreferencesKey("gamenative_access_token_enc")
    val gameNativeAccessToken: String
        get() {
            val encryptedBytes = getPref(GAMENATIVE_ACCESS_TOKEN_ENC, ByteArray(0))
            return if (encryptedBytes.isEmpty()) "" else String(Crypto.decrypt(encryptedBytes))
        }

    private val GAMENATIVE_REFRESH_TOKEN_ENC = byteArrayPreferencesKey("gamenative_refresh_token_enc")
    val gameNativeSignedIn = mutableStateOf(false)
    val gameNativeRefreshToken: String
        get() {
            val encryptedBytes = getPref(GAMENATIVE_REFRESH_TOKEN_ENC, ByteArray(0))
            return if (encryptedBytes.isEmpty()) "" else String(Crypto.decrypt(encryptedBytes))
        }

    suspend fun saveGameNativeTokens(accessToken: String, refreshToken: String) {
        val encryptedAccess = if (accessToken.isEmpty()) null else Crypto.encrypt(accessToken.toByteArray())
        val encryptedRefresh = Crypto.encrypt(refreshToken.toByteArray())
        gameNativeSignedIn.value = true
        dataStore.edit { pref ->
            if (encryptedAccess == null) {
                pref.remove(GAMENATIVE_ACCESS_TOKEN_ENC)
            } else {
                pref[GAMENATIVE_ACCESS_TOKEN_ENC] = encryptedAccess
            }
            pref[GAMENATIVE_REFRESH_TOKEN_ENC] = encryptedRefresh
        }
    }

    private val PENDING_CHECKOUTS_ENC = byteArrayPreferencesKey("pending_checkouts_enc")
    val pendingCheckouts: String
        get() {
            val encryptedBytes = getPref(PENDING_CHECKOUTS_ENC, ByteArray(0))
            return if (encryptedBytes.isEmpty()) "" else String(Crypto.decrypt(encryptedBytes))
        }

    suspend fun savePendingCheckouts(value: String) {
        dataStore.edit { pref ->
            if (value.isEmpty()) {
                pref.remove(PENDING_CHECKOUTS_ENC)
            } else {
                pref[PENDING_CHECKOUTS_ENC] = Crypto.encrypt(value.toByteArray())
            }
        }
    }

    private val ANALYTICS_LAST_PLAN = stringPreferencesKey("analytics_last_plan")
    val analyticsLastPlan: String
        get() = getPref(ANALYTICS_LAST_PLAN, "")

    suspend fun saveAnalyticsLastPlan(value: String) {
        dataStore.edit { pref -> pref[ANALYTICS_LAST_PLAN] = value }
    }

    suspend fun clearGameNativeTokens() {
        gameNativeSignedIn.value = false
        dataStore.edit { pref ->
            pref.remove(GAMENATIVE_ACCESS_TOKEN_ENC)
            pref.remove(GAMENATIVE_REFRESH_TOKEN_ENC)
        }
    }

    private val APP_THEME = intPreferencesKey("app_theme")
    var appTheme: AppTheme
        get() {
            val value = getPref(APP_THEME, AppTheme.AUTO.ordinal)
            return AppTheme.entries.getOrNull(value) ?: AppTheme.AUTO
        }
        set(value) {
            setPref(APP_THEME, value.ordinal)
        }

    private val APP_THEME_PALETTE = intPreferencesKey("app_theme_palette")
    var appThemePalette: PaletteStyle
        get() {
            val value = getPref(APP_THEME_PALETTE, PaletteStyle.TonalSpot.ordinal)
            return PaletteStyle.entries.getOrNull(value) ?: PaletteStyle.TonalSpot
        }
        set(value) {
            setPref(APP_THEME_PALETTE, value.ordinal)
        }

    private val START_SCREEN = intPreferencesKey("start screen")
    var startScreen: HomeDestination
        get() {
            val value = getPref(START_SCREEN, HomeDestination.Library.ordinal)
            return HomeDestination.entries.getOrNull(value) ?: HomeDestination.Library
        }
        set(value) {
            setPref(START_SCREEN, value.ordinal)
        }

    private val FRIENDS_LIST_HEADER = stringPreferencesKey("friends_list_header")
    var friendsListHeader: Set<String>
        get() {
            val value = getPref(FRIENDS_LIST_HEADER, "[]")
            return Json.decodeFromString<Set<String>>(value)
        }
        set(value) {
            setPref(FRIENDS_LIST_HEADER, Json.encodeToString(value))
        }

    // NOTE: This should be removed once chat is considered stable.
    private val ACK_CHAT_PREVIEW = booleanPreferencesKey("ack_chat_preview")
    var ackChatPreview: Boolean
        get() = getPref(ACK_CHAT_PREVIEW, false)
        set(value) {
            setPref(ACK_CHAT_PREVIEW, value)
        }

    // Whether to open links internally with a webview or open externally with a user's browser.
    private val OPEN_WEB_LINKS_EXTERNALLY = booleanPreferencesKey("open_web_links_externally")
    var openWebLinksExternally: Boolean
        get() = getPref(OPEN_WEB_LINKS_EXTERNALLY, true)
        set(value) {
            setPref(OPEN_WEB_LINKS_EXTERNALLY, value)
        }

    // Whether to hide the Android status bar when not in a game (in game list, settings, etc.)
    private val HIDE_STATUS_BAR_WHEN_NOT_IN_GAME = booleanPreferencesKey("hide_status_bar_when_not_in_game")
    var hideStatusBarWhenNotInGame: Boolean
        get() = getPref(HIDE_STATUS_BAR_WHEN_NOT_IN_GAME, true)
        set(value) {
            setPref(HIDE_STATUS_BAR_WHEN_NOT_IN_GAME, value)
        }

    // Whether to swap A↔B and X↔Y button icons to match Xbox controller layout.
    private val SWAP_FACE_BUTTONS = booleanPreferencesKey("swap_face_buttons")
    var swapFaceButtons: Boolean
        get() = getPref(SWAP_FACE_BUTTONS, false)
        set(value) {
            setPref(SWAP_FACE_BUTTONS, value)
        }

    // Whether to show the on-screen gamepad hints/action bar in the UI
    private val SHOW_GAMEPAD_HINTS = booleanPreferencesKey("show_gamepad_hints")
    var showGamepadHints: Boolean
        get() = getPref(SHOW_GAMEPAD_HINTS, true)
        set(value) {
            setPref(SHOW_GAMEPAD_HINTS, value)
        }

    private val ITEMS_PER_PAGE = intPreferencesKey("items_per_page")
    var itemsPerPage: Int
        get() = getPref(ITEMS_PER_PAGE, 50)
        set(value) {
            setPref(ITEMS_PER_PAGE, value)
        }

    // App Source filters
    private val SHOW_STEAM_IN_LIBRARY = booleanPreferencesKey("show_steam_in_library")
    var showSteamInLibrary: Boolean
        get() = getPref(SHOW_STEAM_IN_LIBRARY, true)
        set(value) {
            setPref(SHOW_STEAM_IN_LIBRARY, value)
        }

    private val SHOW_CUSTOM_GAMES_IN_LIBRARY = booleanPreferencesKey("show_custom_games_in_library")
    var showCustomGamesInLibrary: Boolean
        get() = getPref(SHOW_CUSTOM_GAMES_IN_LIBRARY, true)
        set(value) {
            setPref(SHOW_CUSTOM_GAMES_IN_LIBRARY, value)
        }

    private val SHOW_GOG_IN_LIBRARY = booleanPreferencesKey("show_gog_in_library")
    var showGOGInLibrary: Boolean
        get() = getPref(SHOW_GOG_IN_LIBRARY, true)
        set(value) {
            setPref(SHOW_GOG_IN_LIBRARY, value)
        }

    private val SHOW_EPIC_IN_LIBRARY = booleanPreferencesKey("show_epic_in_library")
    var showEpicInLibrary: Boolean
        get() = getPref(SHOW_EPIC_IN_LIBRARY, true)
        set(value) {
            setPref(SHOW_EPIC_IN_LIBRARY, value)
        }

    private val SHOW_AMAZON_IN_LIBRARY = booleanPreferencesKey("show_amazon_in_library")
    var showAmazonInLibrary: Boolean
        get() = getPref(SHOW_AMAZON_IN_LIBRARY, true)
        set(value) {
            setPref(SHOW_AMAZON_IN_LIBRARY, value)
        }

    private fun showStoreInLibraryKey(source: GameSource) = booleanPreferencesKey("show_${source.name.lowercase()}_in_library")

    /** Whether the All tab lists games of [source], a store served through the shared store adapter. */
    fun showStoreInLibrary(source: GameSource): Boolean = getPref(showStoreInLibraryKey(source), true)

    fun setShowStoreInLibrary(source: GameSource, value: Boolean) = setPref(showStoreInLibraryKey(source), value)

    // Game counts for skeleton loaders
    private val CUSTOM_GAMES_COUNT = intPreferencesKey("custom_games_count")
    var customGamesCount: Int
        get() = getPref(CUSTOM_GAMES_COUNT, 0)
        set(value) {
            setPref(CUSTOM_GAMES_COUNT, value)
        }

    // cached parental control allowed app IDs for the last logged-in account.
    // Stored as "<steamid64>|<comma-separated ids>" so a different account never inherits them.
    private val PARENTAL_ALLOWED_APP_IDS = stringPreferencesKey("parental_allowed_app_ids")
    var parentalAllowedAppIds: Set<Int>?
        get() {
            val raw = getPref(PARENTAL_ALLOWED_APP_IDS, "")
            val sep = raw.indexOf('|')
            if (sep < 0) return null
            if (raw.substring(0, sep).toLongOrNull() != steamUserSteamId64) return null
            return raw.substring(sep + 1).split(',').mapNotNull { it.toIntOrNull() }.toSet()
        }
        set(value) {
            setPref(
                PARENTAL_ALLOWED_APP_IDS,
                if (value == null) "" else "$steamUserSteamId64|${value.joinToString(",")}",
            )
        }

    private val STEAM_GAMES_COUNT = intPreferencesKey("steam_games_count")
    var steamGamesCount: Int
        get() = getPref(STEAM_GAMES_COUNT, 0)
        set(value) {
            setPref(STEAM_GAMES_COUNT, value)
        }

    private val GOG_GAMES_COUNT = intPreferencesKey("gog_games_count")
    var gogGamesCount: Int
        get() = getPref(GOG_GAMES_COUNT, 0)
        set(value) {
            setPref(GOG_GAMES_COUNT, value)
        }

    private val GOG_OWNED_PRODUCT_IDS = stringPreferencesKey("gog_owned_product_ids")
    var gogOwnedProductIds: Set<String>
        get() {
            val value = getPref(GOG_OWNED_PRODUCT_IDS, "[]")
            return try {
                Json.decodeFromString<Set<String>>(value)
            } catch (e: Exception) {
                emptySet()
            }
        }
        set(value) {
            setPref(GOG_OWNED_PRODUCT_IDS, Json.encodeToString(value))
        }

    private val EPIC_GAMES_COUNT = intPreferencesKey("epic_games_count")
    var epicGamesCount: Int
        get() = getPref(EPIC_GAMES_COUNT, 0)
        set(value) {
            setPref(EPIC_GAMES_COUNT, value)
        }

    private val GOG_INSTALLED_GAMES_COUNT = intPreferencesKey("gog_installed_games_count")
    var gogInstalledGamesCount: Int
        get() = getPref(GOG_INSTALLED_GAMES_COUNT, 0)
        set(value) {
            setPref(GOG_INSTALLED_GAMES_COUNT, value)
        }

    private val EPIC_INSTALLED_GAMES_COUNT = intPreferencesKey("epic_installed_games_count")
    var epicInstalledGamesCount: Int
        get() = getPref(EPIC_INSTALLED_GAMES_COUNT, 0)
        set(value) {
            setPref(EPIC_INSTALLED_GAMES_COUNT, value)
        }

    private val AMAZON_INSTALLED_GAMES_COUNT = intPreferencesKey("amazon_installed_games_count")
    var amazonInstalledGamesCount: Int
        get() = getPref(AMAZON_INSTALLED_GAMES_COUNT, 0)
        set(value) {
            setPref(AMAZON_INSTALLED_GAMES_COUNT, value)
        }

    // Cached recommendation JSON (single game) and timestamp
    private val RECOMMENDATION_CACHE_JSON = stringPreferencesKey("recommendation_cache_json")
    var recommendationCacheJson: String
        get() = getPref(RECOMMENDATION_CACHE_JSON, "")
        set(value) {
            setPref(RECOMMENDATION_CACHE_JSON, value)
        }

    private val RECOMMENDATION_CACHE_TIMESTAMP = longPreferencesKey("recommendation_cache_timestamp")
    var recommendationCacheTimestamp: Long
        get() = getPref(RECOMMENDATION_CACHE_TIMESTAMP, 0L)
        set(value) {
            setPref(RECOMMENDATION_CACHE_TIMESTAMP, value)
        }

    private val FILE_DETECTION_RULES_FETCHED_AT = longPreferencesKey("file_detection_rules_fetched_at")
    var fileDetectionRulesFetchedAt: Long
        get() = getPref(FILE_DETECTION_RULES_FETCHED_AT, 0L)
        set(value) {
            setPref(FILE_DETECTION_RULES_FETCHED_AT, value)
        }

    // Cached boot-screen sponsor payload; boot renders from this, never from network
    private val BOOT_AD_CACHE_JSON = stringPreferencesKey("boot_ad_cache_json")
    var bootAdCacheJson: String
        get() = getPref(BOOT_AD_CACHE_JSON, "")
        set(value) {
            setPref(BOOT_AD_CACHE_JSON, value)
        }

    // campaignId shown on the most recent boot, so rotation never repeats back-to-back
    private val BOOT_AD_LAST_SHOWN = stringPreferencesKey("boot_ad_last_shown")
    var bootAdLastShown: String
        get() = getPref(BOOT_AD_LAST_SHOWN, "")
        set(value) {
            setPref(BOOT_AD_LAST_SHOWN, value)
        }

    // Comma-separated "campaignId:daySeed:count" entries — per-campaign daily frequency caps
    private val BOOT_AD_SHOW_COUNT = stringPreferencesKey("boot_ad_show_count")
    var bootAdShowCount: String
        get() = getPref(BOOT_AD_SHOW_COUNT, "")
        set(value) {
            setPref(BOOT_AD_SHOW_COUNT, value)
        }

    // Show the day's game recommendation on the booting splash when no sponsor card is eligible
    private val BOOT_SCREEN_RECOMMENDATIONS_ENABLED = booleanPreferencesKey("boot_screen_recommendations_enabled")
    var bootScreenRecommendationsEnabled: Boolean
        get() = getPref(BOOT_SCREEN_RECOMMENDATIONS_ENABLED, false)
        set(value) {
            setPref(BOOT_SCREEN_RECOMMENDATIONS_ENABLED, value)
        }

    private val BOOT_SCREEN_ADS_ENABLED = booleanPreferencesKey("boot_screen_ads_enabled")
    var bootScreenAdsEnabled: Boolean
        get() = getPref(BOOT_SCREEN_ADS_ENABLED, true)
        set(value) {
            setPref(BOOT_SCREEN_ADS_ENABLED, value)
        }

    private val HIDE_AI_FEATURES = booleanPreferencesKey("hide_ai_features")
    var hideAiFeatures: Boolean
        get() = getPref(HIDE_AI_FEATURES, false)
        set(value) {
            setPref(HIDE_AI_FEATURES, value)
        }

    // Show game recommendations in library
    private val SHOW_RECOMMENDATIONS = booleanPreferencesKey("show_recommendations")
    var showRecommendations: Boolean
        get() = getPref(SHOW_RECOMMENDATIONS, true)
        set(value) {
            setPref(SHOW_RECOMMENDATIONS, value)
        }

    /**
     * Whether games marked hidden on Steam/GOG are shown in the library by default.
     * Defaults to true so previously visible games do not disappear after an update; users can
     * turn it off to hide them again.
     */
    private val SHOW_HIDDEN_GAMES_BY_DEFAULT = booleanPreferencesKey("show_hidden_games_by_default")
    var showHiddenGamesByDefault: Boolean
        get() = getPref(SHOW_HIDDEN_GAMES_BY_DEFAULT, true)
        set(value) {
            setPref(SHOW_HIDDEN_GAMES_BY_DEFAULT, value)
        }

    private val REC_DISCLOSURE_SHOWN = booleanPreferencesKey("rec_disclosure_shown")

    // Cached in memory because the DataStore write is async: consumers read this back
    // immediately after granting consent, before the write lands on disk.
    @Volatile private var recDisclosureShownCache: Boolean? = null
    var recDisclosureShown: Boolean
        get() = recDisclosureShownCache
            ?: getPref(REC_DISCLOSURE_SHOWN, false).also { recDisclosureShownCache = it }
        set(value) {
            recDisclosureShownCache = value
            setPref(REC_DISCLOSURE_SHOWN, value)
        }

    // Day seed when the user last dismissed the frosted rec teaser ("Not now")
    private val RECOMMENDED_TAB_SEEN_DAY = longPreferencesKey("recommended_tab_seen_day")
    var recommendedTabSeenDay: Long
        get() = getPref(RECOMMENDED_TAB_SEEN_DAY, 0L)
        set(value) {
            setPref(RECOMMENDED_TAB_SEEN_DAY, value)
        }

    // Recent campaign CTA clicks keyed by app id, attached to later install/launch events
    private val CAMPAIGN_CLICKS_JSON = stringPreferencesKey("campaign_clicks_json")
    var campaignClicksJson: String
        get() = getPref(CAMPAIGN_CLICKS_JSON, "")
        set(value) {
            setPref(CAMPAIGN_CLICKS_JSON, value)
        }

    private val REC_TEASER_DISMISSED_DAY = longPreferencesKey("rec_teaser_dismissed_day")
    var recTeaserDismissedDay: Long
        get() = getPref(REC_TEASER_DISMISSED_DAY, 0L)
        set(value) {
            setPref(REC_TEASER_DISMISSED_DAY, value)
        }

    // First-run "first game" screen: shown, skipped, or not needed (existing install).
    private val FIRST_GAME_DONE = booleanPreferencesKey("first_game_done")

    // Cached in memory because the DataStore write is async and the flag is read back right away.
    @Volatile private var firstGameDoneCache: Boolean? = null
    var firstGameDone: Boolean
        get() = firstGameDoneCache
            ?: getPref(FIRST_GAME_DONE, false).also { firstGameDoneCache = it }
        set(value) {
            firstGameDoneCache = value
            setPref(FIRST_GAME_DONE, value)
        }

    // Reasons already reported for the first-game screen not showing, comma-separated.
    private val FIRST_GAME_NOT_SHOWN_REASONS = stringPreferencesKey("first_game_not_shown_reasons")
    var firstGameNotShownReasons: String
        get() = getPref(FIRST_GAME_NOT_SHOWN_REASONS, "")
        set(value) {
            setPref(FIRST_GAME_NOT_SHOWN_REASONS, value)
        }

    // Set on the first start of a fresh install, so a later update does not count as an existing install.
    private val FIRST_GAME_FRESH_INSTALL = booleanPreferencesKey("first_game_fresh_install")
    var firstGameFreshInstall: Boolean
        get() = getPref(FIRST_GAME_FRESH_INSTALL, false)
        set(value) {
            setPref(FIRST_GAME_FRESH_INSTALL, value)
        }

    // Library app id ("STEAM_<id>") picked on the first-game screen, empty when none.
    private val FIRST_GAME_PICKED_APP_ID = stringPreferencesKey("first_game_picked_app_id")
    var firstGamePickedAppId: String
        get() = getPref(FIRST_GAME_PICKED_APP_ID, "")
        set(value) {
            setPref(FIRST_GAME_PICKED_APP_ID, value)
        }

    // Other owned games the server listed as running well here, saved when a first game is picked.
    private val FIRST_GAME_MORE_COUNT = intPreferencesKey("first_game_more_count")
    var firstGameMoreCount: Int
        get() = getPref(FIRST_GAME_MORE_COUNT, 0)
        set(value) {
            setPref(FIRST_GAME_MORE_COUNT, value)
        }

    // Set when the first session of the picked first game went well; cleared once the follow-up line is shown.
    private val FIRST_GAME_MORE_PENDING = booleanPreferencesKey("first_game_more_pending")
    var firstGameMorePending: Boolean
        get() = getPref(FIRST_GAME_MORE_PENDING, false)
        set(value) {
            setPref(FIRST_GAME_MORE_PENDING, value)
        }

    // The other games the first-game screen could offer, saved as JSON when a first game is picked.
    private val FIRST_GAME_ALTERNATES = stringPreferencesKey("first_game_alternates")
    var firstGameAlternates: String
        get() = getPref(FIRST_GAME_ALTERNATES, "")
        set(value) {
            setPref(FIRST_GAME_ALTERNATES, value)
        }

    // Library app id of the picked first game whose first session went badly; empty once the player picked, skipped or asked for help on the screen that offers the other games.
    private val FIRST_GAME_RETRY_APP_ID = stringPreferencesKey("first_game_retry_app_id")
    var firstGameRetryAppId: String
        get() = getPref(FIRST_GAME_RETRY_APP_ID, "")
        set(value) {
            setPref(FIRST_GAME_RETRY_APP_ID, value)
        }

    // Why that first session counted as bad ("low_rating", "no_window" or "short_session").
    private val FIRST_GAME_RETRY_TRIGGER = stringPreferencesKey("first_game_retry_trigger")
    var firstGameRetryTrigger: String
        get() = getPref(FIRST_GAME_RETRY_TRIGGER, "")
        set(value) {
            setPref(FIRST_GAME_RETRY_TRIGGER, value)
        }

    // Show dialog when adding custom game folder
    private val SHOW_ADD_CUSTOM_GAME_DIALOG = booleanPreferencesKey("show_add_custom_game_dialog")
    var showAddCustomGameDialog: Boolean
        get() = getPref(SHOW_ADD_CUSTOM_GAME_DIALOG, true)
        set(value) {
            setPref(SHOW_ADD_CUSTOM_GAME_DIALOG, value)
        }


    // Import the custom game as a Steam game
    private val IMPORT_CUSTOM_GAME_AS_STEAM_GAME = booleanPreferencesKey("import_custom_game_as_steam_game")
    var importCustomGameAsSteamGame: Boolean
        get() = getPref(IMPORT_CUSTOM_GAME_AS_STEAM_GAME, false)
        set(value) {
            setPref(IMPORT_CUSTOM_GAME_AS_STEAM_GAME, value)
        }

    // Whether to download games only over Wi-Fi.
    private val DOWNLOAD_ON_WIFI_ONLY = booleanPreferencesKey("download_on_wifi_only")
    var downloadOnWifiOnly: Boolean
        get() = getPref(DOWNLOAD_ON_WIFI_ONLY, true)
        set(value) {
            setPref(DOWNLOAD_ON_WIFI_ONLY, value)
        }

    // Maximum number of concurrent downloads (8=slow, 16=medium, 24=fast, 32=blazing)
    private val DOWNLOAD_SPEED = intPreferencesKey("download_speed")
    var downloadSpeed: Int
        get() = getPref(DOWNLOAD_SPEED, 24)
        set(value) {
            setPref(DOWNLOAD_SPEED, value)
        }

    private val SAVE_BACKUPS_TO_KEEP = intPreferencesKey("save_backups_to_keep")
    var saveBackupsToKeep: Int
        get() = getPref(SAVE_BACKUPS_TO_KEEP, 3)
        set(value) {
            setPref(SAVE_BACKUPS_TO_KEEP, value)
        }

    private val USE_EXTERNAL_STORAGE = booleanPreferencesKey("use_external_storage")
    var useExternalStorage: Boolean
        get() = getPref(USE_EXTERNAL_STORAGE, false)
        set(value) {
            setPref(USE_EXTERNAL_STORAGE, value)
            setPref(EXTERNAL_STORAGE_PATH, "")
        }

    private val FETCH_STEAMGRIDDB_IMAGES = booleanPreferencesKey("fetch_steamgriddb_images")
    var fetchSteamGridDBImages: Boolean
        get() = getPref(FETCH_STEAMGRIDDB_IMAGES, true)
        set(value) {
            setPref(FETCH_STEAMGRIDDB_IMAGES, value)
        }

    private val EXTERNAL_STORAGE_PATH = stringPreferencesKey("external_storage_path")
    var externalStoragePath: String
        get() = getPref(EXTERNAL_STORAGE_PATH, "")
        set(value) {
            setPref(EXTERNAL_STORAGE_PATH, value)
        }

    /**
     * "Default install volume" setting. Empty string = internal drive; otherwise
     * the root of an external install target (see StorageUtils.preferredInstallRoot).
     * useExternalStorage / externalStoragePath are kept in sync so the legacy
     * default-path helpers keep following this selection.
     */
    private val INSTALL_VOLUME_PATH = stringPreferencesKey("install_volume_path")
    var installVolumePath: String
        get() = getPref(INSTALL_VOLUME_PATH, "")
        set(value) {
            // Write the volume + the legacy "use external storage" / "storage volume"
            // pair in a SINGLE atomic DataStore edit so the legacy default-path helpers
            // never observe a partially-synced state. (Writing the keys directly here
            // also avoids the useExternalStorage setter's "clear the path" side effect.)
            scope.launch {
                editPrefs { pref ->
                    pref[INSTALL_VOLUME_PATH] = value
                    pref[USE_EXTERNAL_STORAGE] = value.isNotEmpty()
                    pref[EXTERNAL_STORAGE_PATH] = value
                }
            }
        }

    private val FRONTEND_SYNC_DIR_STEAM = stringPreferencesKey("frontend_sync_dir_steam")
    private val FRONTEND_SYNC_DIR_EPIC = stringPreferencesKey("frontend_sync_dir_epic")
    private val FRONTEND_SYNC_DIR_GOG = stringPreferencesKey("frontend_sync_dir_gog")
    private val FRONTEND_SYNC_DIR_AMAZON = stringPreferencesKey("frontend_sync_dir_amazon")
    private val FRONTEND_SYNC_DIR_CUSTOM = stringPreferencesKey("frontend_sync_dir_custom")

    var frontendSyncDirSteam: String
        get() = getPref(FRONTEND_SYNC_DIR_STEAM, "")
        set(value) { setPref(FRONTEND_SYNC_DIR_STEAM, value) }

    var frontendSyncDirEpic: String
        get() = getPref(FRONTEND_SYNC_DIR_EPIC, "")
        set(value) { setPref(FRONTEND_SYNC_DIR_EPIC, value) }

    var frontendSyncDirGog: String
        get() = getPref(FRONTEND_SYNC_DIR_GOG, "")
        set(value) { setPref(FRONTEND_SYNC_DIR_GOG, value) }

    var frontendSyncDirAmazon: String
        get() = getPref(FRONTEND_SYNC_DIR_AMAZON, "")
        set(value) { setPref(FRONTEND_SYNC_DIR_AMAZON, value) }

    var frontendSyncDirCustom: String
        get() = getPref(FRONTEND_SYNC_DIR_CUSTOM, "")
        set(value) { setPref(FRONTEND_SYNC_DIR_CUSTOM, value) }

    /** Returns the configured export directory for [source], or an empty string if not set. */
    fun getFrontendSyncDir(source: GameSource): String = when (source) {
        GameSource.STEAM -> frontendSyncDirSteam
        GameSource.EPIC -> frontendSyncDirEpic
        GameSource.GOG -> frontendSyncDirGog
        GameSource.AMAZON -> frontendSyncDirAmazon
        GameSource.CUSTOM_GAME -> frontendSyncDirCustom
        else -> getPref(storeFrontendSyncKey(source), "")
    }

    private fun storeFrontendSyncKey(source: GameSource) = stringPreferencesKey("frontend_sync_dir_${source.name.lowercase()}")

    /** Persists [path] as the export directory for [source]. Pass an empty string to clear. */
    fun setFrontendSyncDir(source: GameSource, path: String) {
        when (source) {
            GameSource.STEAM -> frontendSyncDirSteam = path
            GameSource.EPIC -> frontendSyncDirEpic = path
            GameSource.GOG -> frontendSyncDirGog = path
            GameSource.AMAZON -> frontendSyncDirAmazon = path
            GameSource.CUSTOM_GAME -> frontendSyncDirCustom = path
            else -> setPref(storeFrontendSyncKey(source), path)
        }
    }

    // Custom Games root (additional paths). Default path is provided by the app at runtime and isn't stored here.
    private val CUSTOM_GAME_PATHS = stringPreferencesKey("custom_game_paths")
    var customGamePaths: Set<String>
        get() {
            val value = getPref(CUSTOM_GAME_PATHS, "[]")
            return try {
                Json.decodeFromString<Set<String>>(value)
            } catch (e: Exception) {
                emptySet()
            }
        }
        set(value) {
            setPref(CUSTOM_GAME_PATHS, Json.encodeToString(value))
        }

    private val CUSTOM_GAME_MANUAL_FOLDERS = stringPreferencesKey("custom_game_manual_folders")
    var customGameManualFolders: Set<String>
        get() {
            val value = getPref(CUSTOM_GAME_MANUAL_FOLDERS, "[]")
            return try {
                Json.decodeFromString<Set<String>>(value)
            } catch (e: Exception) {
                emptySet()
            }
        }
        set(value) {
            setPref(CUSTOM_GAME_MANUAL_FOLDERS, Json.encodeToString(value))
        }

    // Steam Controller (2026 "Triton") BLE support. OFF by default: enabling it makes every game launch connect to
    // the controller over BLE, which is pure overhead (and a runtime BT-permission prompt) for anyone without the
    // hardware. The settings switch requests the Bluetooth permissions before it can be turned on.
    private val STEAM_CONTROLLER_ENABLED = booleanPreferencesKey("steam_controller_enabled")
    var steamControllerEnabled: Boolean
        get() = getPref(STEAM_CONTROLLER_ENABLED, false)
        set(value) = setPref(STEAM_CONTROLLER_ENABLED, value)

    // Detailed per-step reporting on the boot splash; off means the plain indeterminate bar
    private val VERBOSE_BOOT_PROGRESS = booleanPreferencesKey("verbose_boot_progress")
    var verboseBootProgress: Boolean
        get() = getPref(VERBOSE_BOOT_PROGRESS, false)
        set(value) = setPref(VERBOSE_BOOT_PROGRESS, value)

    private val FAVORITE_APP_IDS = stringPreferencesKey("favorite_app_ids")
    var favoriteAppIds: Set<String>
        get() {
            val value = getPref(FAVORITE_APP_IDS, "[]")
            return try {
                Json.decodeFromString<Set<String>>(value)
            } catch (e: Exception) {
                Timber.w(e, "Failed to decode favorite app ids; falling back to empty set")
                emptySet()
            }
        }
        set(value) {
            // Keep JSON encoding off the caller thread. The version check prevents an older
            // serialization from overwriting a newer favorite set if several toggles are queued.
            val version = synchronized(favoritePersistenceLock) {
                favoritePersistenceVersion += 1
                favoritePersistenceVersion
            }
            scope.launch {
                val serialized = Json.encodeToString(value)
                editPrefs { pref ->
                    val isLatest = synchronized(favoritePersistenceLock) {
                        version == favoritePersistenceVersion
                    }
                    if (isLatest) {
                        pref[FAVORITE_APP_IDS] = serialized
                    }
                }
            }
        }

    private val ACCEPTED_STEAM_EULAS = stringPreferencesKey("accepted_steam_eulas")
    val acceptedSteamEulas: Set<String>
        get() {
            val value = getPref(ACCEPTED_STEAM_EULAS, "[]")
            return try {
                Json.decodeFromString<Set<String>>(value)
            } catch (e: Exception) {
                emptySet()
            }
        }

    fun getPendingSteamEulas(app: SteamApp): List<EulaInfo> {
        if (app.eulas.isEmpty()) return emptyList()
        val accepted = acceptedSteamEulas
        return app.eulas
            .filterForCountry(steamIpCountryCode)
            .filter { it.acceptanceKey !in accepted }
    }

    fun markSteamEulasAccepted(eulas: List<EulaInfo>) {
        if (eulas.isEmpty()) return
        runBlocking {
            editPrefs { pref ->
                val current = try {
                    Json.decodeFromString<Set<String>>(pref[ACCEPTED_STEAM_EULAS] ?: "[]")
                } catch (e: Exception) {
                    emptySet()
                }
                pref[ACCEPTED_STEAM_EULAS] = Json.encodeToString(current + eulas.map { it.acceptanceKey })
            }
        }
    }

    // Effekseer WASM stub for the chromium-109 audio CHECK crash. "auto" = stub below
    // EffekseerWasmGate.AFFECTED_BELOW_MAJOR, "on" = always (no particle effects), "off" = never.
    private val HTML5_EFFEKSEER_WASM_STUB_MODE = stringPreferencesKey("html5_effekseer_wasm_stub_mode")
    var html5EffekseerWasmStubMode: String
        get() = getPref(HTML5_EFFEKSEER_WASM_STUB_MODE, "auto")
        set(value) = setPref(HTML5_EFFEKSEER_WASM_STUB_MODE, value)

    // Add new setting for Wine debug logging
    private val ENABLE_WINE_DEBUG = booleanPreferencesKey("enable_wine_debug")
    var enableWineDebug: Boolean
        get() = getPref(ENABLE_WINE_DEBUG, false)
        set(value) = setPref(ENABLE_WINE_DEBUG, value)

    // Add new setting for wine debug channels
    private val WINE_DEBUG_CHANNELS = stringPreferencesKey("wine_debug_channels")
    var wineDebugChannels: String
        get() = getPref(WINE_DEBUG_CHANNELS, Constants.XServer.DEFAULT_WINE_DEBUG_CHANNELS)
        set(value) = setPref(WINE_DEBUG_CHANNELS, value)

    // App and notification icon variants
    private val USE_ALT_LAUNCHER_ICON = booleanPreferencesKey("use_alt_launcher_icon")
    var useAltLauncherIcon: Boolean
        get() = getPref(USE_ALT_LAUNCHER_ICON, false)
        set(value) = setPref(USE_ALT_LAUNCHER_ICON, value)

    private val USE_ALT_NOTIFICATION_ICON = booleanPreferencesKey("use_alt_notification_icon")
    var useAltNotificationIcon: Boolean
        get() = getPref(USE_ALT_NOTIFICATION_ICON, false)
        set(value) = setPref(USE_ALT_NOTIFICATION_ICON, value)

    // App language preference (empty string means system default)
    private val APP_LANGUAGE = stringPreferencesKey("app_language")
    var appLanguage: String
        get() = getPref(APP_LANGUAGE, "")
        set(value) = setPref(APP_LANGUAGE, value)

    // auto-apply known config from BestConfigService on first container creation
    private val AUTO_APPLY_KNOWN_CONFIG = booleanPreferencesKey("auto_apply_known_config")
    var autoApplyKnownConfig: Boolean
        get() = getPref(AUTO_APPLY_KNOWN_CONFIG, true)
        set(value) = setPref(AUTO_APPLY_KNOWN_CONFIG, value)

    // Game compatibility cache (JSON string)
    private val GAME_COMPATIBILITY_CACHE = stringPreferencesKey("game_compatibility_cache")
    var gameCompatibilityCache: String
        get() = getPref(GAME_COMPATIBILITY_CACHE, "{}")
        set(value) {
            setPref(GAME_COMPATIBILITY_CACHE, value)
        }

    // HLTB cache (JSON string)
    private val HLTB_CACHE = stringPreferencesKey("hltb_cache")
    var hltbCache: String
        get() = getPref(HLTB_CACHE, "{}")
        set(value) {
            setPref(HLTB_CACHE, value)
        }

    // Device-wide game stats cache (JSON string)
    private val DEVICE_GAME_STATS_CACHE = stringPreferencesKey("device_game_stats_cache")
    var deviceGameStatsCache: String
        get() = getPref(DEVICE_GAME_STATS_CACHE, "{}")
        set(value) {
            setPref(DEVICE_GAME_STATS_CACHE, value)
        }

    // GPU-wide game stats cache (JSON string)
    private val GPU_GAME_STATS_CACHE = stringPreferencesKey("gpu_game_stats_cache")
    var gpuGameStatsCache: String
        get() = getPref(GPU_GAME_STATS_CACHE, "{}")
        set(value) {
            setPref(GPU_GAME_STATS_CACHE, value)
        }

    /* Security / Attestation */
    private val KEY_ATTESTATION_AVAILABLE = booleanPreferencesKey("key_attestation_available")
    var keyAttestationAvailable: Boolean
        get() = getPref(KEY_ATTESTATION_AVAILABLE, false)
        set(value) = setPref(KEY_ATTESTATION_AVAILABLE, value)

    private val PLAY_INTEGRITY_AVAILABLE = booleanPreferencesKey("play_integrity_available")
    var playIntegrityAvailable: Boolean
        get() = getPref(PLAY_INTEGRITY_AVAILABLE, false)
        set(value) = setPref(PLAY_INTEGRITY_AVAILABLE, value)

    private val GOG_AMAZON_PATH_MIGRATED = booleanPreferencesKey("gog_amazon_path_migrated")
    var gogAmazonPathMigrated: Boolean
        get() = getPref(GOG_AMAZON_PATH_MIGRATED, false)
        set(value) { setPref(GOG_AMAZON_PATH_MIGRATED, value) }

    private val ACHIEVEMENT_SHOW_NOTIFICATION = booleanPreferencesKey("achievement_show_notification")
    var achievementShowNotification: Boolean
        get() = getPref(ACHIEVEMENT_SHOW_NOTIFICATION, true)
        set(value) { setPref(ACHIEVEMENT_SHOW_NOTIFICATION, value) }

    private val ACHIEVEMENT_PLAY_SOUND = booleanPreferencesKey("achievement_play_sound")
    var achievementPlaySound: Boolean
        get() = getPref(ACHIEVEMENT_PLAY_SOUND, true)
        set(value) { setPref(ACHIEVEMENT_PLAY_SOUND, value) }

    private val ACHIEVEMENT_NOTIFICATION_POSITION = stringPreferencesKey("achievement_notification_position")
    var achievementNotificationPosition: String
        get() = getPref(ACHIEVEMENT_NOTIFICATION_POSITION, "bottom_right")
        set(value) { setPref(ACHIEVEMENT_NOTIFICATION_POSITION, value) }

    private val WARN_BEFORE_EXIT = booleanPreferencesKey("warn_before_exit")
    var warnBeforeExit: Boolean
        get() = getPref(WARN_BEFORE_EXIT, false)
        set(value) { setPref(WARN_BEFORE_EXIT, value) }

    private val USAGE_ANALYTICS_ENABLED = booleanPreferencesKey("usage_analytics_enabled")
    var usageAnalyticsEnabled: Boolean
        get() = getPref(USAGE_ANALYTICS_ENABLED, true)
        set(value) { setPref(USAGE_ANALYTICS_ENABLED, value) }

    // FEX code maps: record which code FEX translated and upload it (FexCodeMaps). The key is the one of the
    // earlier single FEX code cache switch, so a player who turned that off stays off.
    private val FEX_CODE_MAP_UPLOAD_ENABLED = booleanPreferencesKey("fex_code_cache_enabled")
    var fexCodeMapUploadEnabled: Boolean
        get() = getPref(FEX_CODE_MAP_UPLOAD_ENABLED, true)
        set(value) {
            setPref(FEX_CODE_MAP_UPLOAD_ENABLED, value)
            if (!value) setPref(FEX_CODE_CACHE_USE_ENABLED, false)
        }

    // Set once the code map server has answered an upload with its indirect branch count: from then on FEX
    // records indirect branch targets (FexCodeMaps). A server that predates them refuses such maps.
    private val FEX_CODE_MAP_INDIRECT_ACCEPTED = booleanPreferencesKey("fex_code_map_indirect_accepted")
    var fexCodeMapIndirectAccepted: Boolean
        get() = getPref(FEX_CODE_MAP_INDIRECT_ACCEPTED, false)
        set(value) { setPref(FEX_CODE_MAP_INDIRECT_ACCEPTED, value) }

    // The extension record kinds the code map server answered an upload with, as a mask (bit kind - 1):
    // FEX writes those kinds the app also reads (FexCodeMaps). 0 until a server lists any.
    private val FEX_CODE_MAP_EXTENSIONS = intPreferencesKey("fex_code_map_extensions")
    var fexCodeMapExtensions: Int
        get() = getPref(FEX_CODE_MAP_EXTENSIONS, 0)
        set(value) { setPref(FEX_CODE_MAP_EXTENSIONS, value) }

    // Extra FEX code map options from the code map server's last upload reply, as a JSON object of
    // FEX environment variable name -> value (FexCodeMaps filters them). Empty until a server sends any.
    private val FEX_CODE_MAP_CAPTURE_OPTIONS = stringPreferencesKey("fex_code_map_capture_options")
    var fexCodeMapCaptureOptions: String
        get() = getPref(FEX_CODE_MAP_CAPTURE_OPTIONS, "")
        set(value) { setPref(FEX_CODE_MAP_CAPTURE_OPTIONS, value) }

    // FEX code caches: compile the recorded maps into caches on the device and load them (FexCodeCaches).
    // Needs the maps, so it is off whenever the upload is.
    private val FEX_CODE_CACHE_USE_ENABLED = booleanPreferencesKey("fex_code_cache_use_enabled")
    var fexCodeCacheUseEnabled: Boolean
        get() = fexCodeMapUploadEnabled && getPref(FEX_CODE_CACHE_USE_ENABLED, false)
        set(value) { setPref(FEX_CODE_CACHE_USE_ENABLED, value && fexCodeMapUploadEnabled) }

    private val NEXUS_LAST_PLACEMENT_JSON = stringPreferencesKey("nexus_last_placement_json")
    var nexusLastPlacementJson: String
        get() = getPref(NEXUS_LAST_PLACEMENT_JSON, "{}")
        set(value) {
            if (value.isBlank() || value == "{}") {
                removePref(NEXUS_LAST_PLACEMENT_JSON)
            } else {
                setPref(NEXUS_LAST_PLACEMENT_JSON, value)
            }
        }

    /**
     * Preferred Steam Families lender per appId (appId string → lender steamId64).
     * Empty / missing entry means use the account's own copy when available.
     */
    private val PREFERRED_FAMILY_LENDERS_JSON = stringPreferencesKey("preferred_family_lenders_json")

    private fun decodePreferredFamilyLenders(value: String): Map<Int, Long> =
        runCatching {
            Json.decodeFromString<Map<String, Long>>(value)
                .mapNotNull { (key, lenderSteamId) ->
                    key.toIntOrNull()?.let { appId -> appId to lenderSteamId }
                }
                .toMap()
        }.getOrDefault(emptyMap())

    var preferredFamilyLenders: Map<Int, Long>
        get() = decodePreferredFamilyLenders(getPref(PREFERRED_FAMILY_LENDERS_JSON, "{}"))
        set(value) {
            if (value.isEmpty()) {
                removePref(PREFERRED_FAMILY_LENDERS_JSON)
            } else {
                setPref(
                    PREFERRED_FAMILY_LENDERS_JSON,
                    Json.encodeToString(value.mapKeys { it.key.toString() }),
                )
            }
        }

    /**
     * The [app.gamenative.service.download.SteamDownloadMode] an interrupted download of [appId]
     * was started with, so a resume keeps its intent (a verify stays a verify instead of becoming
     * an update). Deliberately NOT a database column: a new column means a schema version bump, and
     * a version bump makes every build on an older version fail to open the database ("migration
     * from N to N-1 was required") — which is exactly the state a developer switching between
     * branches must not be trapped in. This is transient per-app state, so DataStore is its home.
     */
    fun steamDownloadMode(appId: Int): String? =
        getPref(stringPreferencesKey("steam_dl_mode_$appId"), "").ifEmpty { null }

    /**
     * Records the mode and SUSPENDS until it is applied. The fire-and-forget [setPref] would return
     * before the edit lands, and the run reads the value back on resume: a lost write silently
     * turns an interrupted VERIFY (or INSTALL) into an UPDATE, which is the bug the mode split
     * exists to prevent, so callers must not race it.
     */
    suspend fun setSteamDownloadMode(appId: Int, mode: String) {
        dataStore.edit { pref -> pref[stringPreferencesKey("steam_dl_mode_$appId")] = mode }
    }

    /** Clears the recorded mode, suspending until it is applied (see above). */
    suspend fun clearSteamDownloadMode(appId: Int) {
        dataStore.edit { pref -> pref.remove(stringPreferencesKey("steam_dl_mode_$appId")) }
    }

    fun setPreferredFamilyLender(appId: Int, lenderSteamId: Long?) {
        scope.launch {
            editPrefs { pref ->
                val current = decodePreferredFamilyLenders(pref[PREFERRED_FAMILY_LENDERS_JSON] ?: "{}")
                val updated = current.toMutableMap()
                if (lenderSteamId == null || lenderSteamId == 0L) {
                    updated.remove(appId)
                } else {
                    updated[appId] = lenderSteamId
                }
                if (updated.isEmpty()) {
                    pref.remove(PREFERRED_FAMILY_LENDERS_JSON)
                } else {
                    pref[PREFERRED_FAMILY_LENDERS_JSON] =
                        Json.encodeToString(updated.mapKeys { it.key.toString() })
                }
            }
        }
    }
    private val POWER_CONTROL_DEFAULT_ENABLED = booleanPreferencesKey("power_control_default_enabled")
    var powerControlDefaultEnabled: Boolean
        get() = getPref(POWER_CONTROL_DEFAULT_ENABLED, DeviceGate.isDeviceSupported())
        set(value) { setPref(POWER_CONTROL_DEFAULT_ENABLED, value) }

    // Setting that Toggles internal banner for Launcher that bypasses Connectivity notifications.
    private val ENABLE_NETWORK_LAUNCHER_CONNECTIVITY_NOTIFICATION = booleanPreferencesKey("enable_network_launcher_connectivity_notification")
    var enable_network_launcher_connectivity_notification: Boolean
        get() = getPref(ENABLE_NETWORK_LAUNCHER_CONNECTIVITY_NOTIFICATION, true)
        set(value) { setPref(ENABLE_NETWORK_LAUNCHER_CONNECTIVITY_NOTIFICATION, value) }
    private val SHARED_SHADER_CACHE = booleanPreferencesKey("shared_shader_cache")
    var sharedShaderCache: Boolean
        get() = getPref(SHARED_SHADER_CACHE, true)
        set(value) { setPref(SHARED_SHADER_CACHE, value) }
}
