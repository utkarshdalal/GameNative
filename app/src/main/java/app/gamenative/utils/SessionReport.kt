package app.gamenative.utils

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.view.Display
import androidx.annotation.RequiresApi
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.filedetect.GameFileDetection
import app.gamenative.powercontrol.metrics.PowerTelemetry
import app.gamenative.powercontrol.metrics.SessionPerfSampler
import app.gamenative.powercontrol.metrics.SessionProcessTelemetry
import app.gamenative.powercontrol.metrics.ThermalHeadroom
import com.winlator.container.Container
import java.io.File
import org.json.JSONObject
import com.posthog.PostHog
import com.winlator.core.DXVKHelper
import com.winlator.core.GPUHelper
import com.winlator.core.GPUInformation
import com.winlator.core.KeyValueSet
import com.winlator.widget.FrameRating
import com.winlator.xserver.Window
import kotlin.math.roundToInt
import timber.log.Timber

object DeviceInfo {

    fun registerSuperProperties(context: Context) {
        try {
            registerAll(deviceProperties(context))
        } catch (e: Exception) {
            Timber.w(e, "DeviceInfo: device properties failed")
        }
    }

    fun registerGpuSuperProperties(context: Context) {
        try {
            registerAll(gpuProperties(context))
        } catch (e: Exception) {
            Timber.w(e, "DeviceInfo: gpu properties failed")
        }
    }

    fun registerPowerSuperProperties() {
        try {
            registerAll(PowerTelemetry.capabilityProperties())
        } catch (e: Exception) {
            Timber.w(e, "DeviceInfo: power properties failed")
        }
    }

    /** The device a run was recorded on, for a reader that has only the exported file. */
    fun exportProperties(context: Context): Map<String, Any> = buildMap {
        put("manufacturer", Build.MANUFACTURER)
        put("model", Build.MODEL)
        put("android_version", Build.VERSION.RELEASE)
        put("app_version", BuildConfig.VERSION_NAME)
        runCatching { putAll(deviceProperties(context).filterKeys { it in EXPORT_DEVICE_KEYS }) }
        runCatching { putAll(gpuProperties(context)) }
    }

    private val EXPORT_DEVICE_KEYS = setOf(
        "soc_model", "soc_manufacturer", "cpu_cores", "ram_total_mb", "screen_width_px", "screen_height_px", "screen_refresh_hz",
    )

    private fun registerAll(props: Map<String, Any>) {
        props.forEach { (key, value) -> PostHog.register(key, value) }
    }

    private fun systemProperty(name: String): String? = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        cls.getMethod("get", String::class.java).invoke(null, name) as? String
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun deviceProperties(context: Context): Map<String, Any> = buildMap {
        put("modern_build", BuildConfig.MODERN_ANDROID)
        put("device_codename", Build.DEVICE)
        put("board", Build.BOARD)
        put("hardware", Build.HARDWARE)
        put("build_fingerprint", Build.FINGERPRINT)
        put("build_id", Build.ID)
        put("build_incremental", Build.VERSION.INCREMENTAL)
        put("security_patch", Build.VERSION.SECURITY_PATCH)
        put("firmware_build_time", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(Build.TIME)))
        systemProperty("ro.product.first_api_level")?.toIntOrNull()?.let { put("first_api_level", it) }
        put("kernel_version", System.getProperty("os.version") ?: "")
        put("cpu_abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "")
        put("cpu_cores", Runtime.getRuntime().availableProcessors())
        HardwareUtils.getSOCName()?.let { put("soc_model", it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER?.takeIf { it.isNotBlank() }?.let { put("soc_manufacturer", it) }
        }

        val memInfo = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memInfo)
        if (memInfo.totalMem > 0) put("ram_total_mb", memInfo.totalMem / (1024L * 1024L))

        runCatching { StatFs(context.dataDir.path).totalBytes }
            .getOrNull()?.let { put("storage_total_gb", it / (1024L * 1024L * 1024L)) }

        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        display?.let { d ->
            val mode = d.mode
            put("screen_width_px", mode.physicalWidth)
            put("screen_height_px", mode.physicalHeight)
            put("screen_refresh_hz", d.supportedModes.maxOfOrNull { it.refreshRate }?.toInt() ?: mode.refreshRate.toInt())
        }
        put("screen_density_dpi", context.resources.displayMetrics.densityDpi)
    }

    private fun gpuProperties(context: Context): Map<String, Any> = buildMap {
        GPUInformation.getRenderer(context)?.takeIf { it.isNotBlank() }?.let { put("gpu_name", it) }
        GPUInformation.getVendor(context)?.takeIf { it.isNotBlank() }?.let { put("gpu_vendor", it) }
        GPUInformation.getVersion(context)?.takeIf { it.isNotBlank() }?.let { put("gpu_driver_version", it) }
        runCatching { GPUHelper.vkGetApiVersion() }.getOrNull()?.let { api ->
            put("vulkan_api_version", "${GPUHelper.vkVersionMajor(api)}.${GPUHelper.vkVersionMinor(api)}.${api and 0xFFF}")
        }
    }
}

object SessionReport {

    private val CONFIG_DIFF_IGNORED = setOf(
        "id", "name", "sessionMetadata", "drives", "configSource", "needsUnpacking", "desktopTheme", "language", "showFPS",
        "installPath", "rcfileId",
    )

    private val CONFIG_DIFF_IGNORED_EXTRA = setOf(
        "configMatchedDeviceId", "configMatchedGpu",
        "appliedWineVersion", "appliedContainerVariant", "lastInstalledMainWrapper", "box64Version", "fexcoreVersion",
        "appVersion", "imgVersion", "openal_dlls", "xaudioDllsExtracted", "config_changed", "wineprefixNeedsUpdate",
        "dxwrapper", "wincomponents", "audioDriver", "graphicsDriver", "graphicsDriverAdreno", "desktopTheme",
        "startupSelection", "language", "profileId", "selected_menu_item_id", "discord_support_prompt_shown",
        "ai_debug_offer_last_shown", "app_id", "game_source", "workshopModPath",
        "sharpnessLevel", "sharpnessEffect", "sharpnessDenoise", "configAppliedTs", "configAppliedAppVersion",
    )

    private fun isIgnoredExtra(key: String) =
        key in CONFIG_DIFF_IGNORED_EXTRA || key.startsWith("screenEffects") || key.startsWith(ComponentUpdates.EXTRA_PREFIX)

    fun markConfigApplied(container: Container, source: String, match: BestConfigService.BestConfigMatch? = null) {
        try {
            container.putExtra("configMatchedDeviceId", match?.deviceId)
            container.putExtra("configMatchedGpu", match?.gpu)
            val snapshot = JSONObject(container.containerJson)
            CONFIG_DIFF_IGNORED.forEach { snapshot.remove(it) }
            container.setConfigSource(source)
            container.putExtra("configAppliedTs", System.currentTimeMillis())
            container.putExtra("configAppliedAppVersion", BuildConfig.VERSION_CODE)
            container.saveData()
            appliedConfigFile(container).writeText(snapshot.toString())
            val matchFile = appliedMatchFile(container)
            if (match != null) matchFile.writeText(match.toJson()) else matchFile.delete()
        } catch (e: Exception) {
            Timber.w(e, "SessionReport: mark config failed")
        }
    }

    private fun appliedConfigFile(container: Container) = File(container.rootDir, "applied_config.json")

    private fun appliedMatchFile(container: Container) = File(container.rootDir, "applied_match_type")

    /** Writes the run file and returns it, or null when it could not be written. */
    fun recordRun(container: Container, properties: Map<String, Any>): File? = try {
        val dir = File(container.rootDir, ".gamenative/runs").also { it.mkdirs() }
        val file = File(dir, "${System.currentTimeMillis()}.json")
        writeRun(file, properties)
        dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }?.dropLast(MAX_RUN_FILES)?.forEach { it.delete() }
        file.takeIf { it.isFile }
    } catch (e: Exception) {
        Timber.w(e, "SessionReport: record run failed")
        null
    }

    /** Replaces a run file written by [recordRun], for properties settled after it was written. */
    fun rewriteRun(file: File, properties: Map<String, Any>) {
        try {
            writeRun(file, properties)
        } catch (e: Exception) {
            Timber.w(e, "SessionReport: rewrite run failed")
        }
    }

    private fun writeRun(file: File, properties: Map<String, Any>) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(JSONObject(properties).toString())
        if (!tmp.renameTo(file)) tmp.delete()
    }

    private const val MAX_RUN_FILES = 30

    private fun lastRunFile(context: Context, appId: String): File? {
        val home = File(com.winlator.xenvironment.ImageFs.find(context).rootDir, "home/${com.winlator.xenvironment.ImageFs.USER}-$appId")
        return File(home, ".gamenative/runs").listFiles { f -> f.name.endsWith(".json") }?.maxByOrNull { it.name }
    }

    fun hasRun(context: Context, appId: String): Boolean = try {
        lastRunFile(context, appId) != null
    } catch (e: Exception) {
        false
    }

    /** Writes the game's most recent run as a readable JSON file in the cache and returns it, or null when there is none. */
    fun exportLastRun(context: Context, appId: String, gameName: String): File? = try {
        lastRunFile(context, appId)?.let { run ->
            val json = JSONObject(run.readText())
            json.optJSONObject("optimize_state")?.remove("template_id")
            runCatching { JSONObject(json.optString("container_config")) }.getOrNull()?.let { json.put("container_config", it) }
            run.name.removeSuffix(".json").toLongOrNull()?.let { json.put("recorded_at_ms", it) }
            json.put("device", JSONObject(DeviceInfo.exportProperties(context)))
            val dir = File(context.cacheDir, "run_metrics").also { it.mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val name = gameName.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').ifEmpty { "game" }
            File(dir, "${name}_last_run.json").also { it.writeText(json.toString(2)) }
        }
    } catch (e: Exception) {
        Timber.w(e, "SessionReport: export run failed")
        null
    }

    fun crashFingerprintProperties(container: Container, reason: String): Map<String, Any> = try {
        val versions = linkedMapOf(
            "wine" to container.getWineVersion().orEmpty(),
            "emulator" to container.getEmulator().orEmpty(),
            "fexcore" to container.getFEXCoreVersion().orEmpty(),
            "box64" to container.getBox64Version().orEmpty(),
            "graphics_driver" to container.getGraphicsDriver().orEmpty(),
            "graphics_driver_version" to KeyValueSet(container.getGraphicsDriverConfig()).get("version")
                .ifEmpty { container.getGraphicsDriverVersion().orEmpty() },
            "dxwrapper" to container.getDXWrapper().orEmpty(),
            "dxwrapper_version" to DXVKHelper.parseConfig(container.getDXWrapperConfig()).get("version"),
        ).filterValues { it.isNotEmpty() }
        CrashFingerprint.extract(GuestOutputTail.snapshot(), reason, versions)
            ?.let { mapOf("crash_fingerprint" to it.toMap(), "crash_fingerprint_hash" to it.hash) }
            .orEmpty()
    } catch (t: Throwable) {
        Timber.w(t, "SessionReport: crash fingerprint failed")
        emptyMap()
    }

    private fun configSourceValue(raw: String?): String =
        raw.orEmpty().ifEmpty { if (PrefManager.autoApplyKnownConfig) "none" else "disabled" }

    /** config_source for game_launched; reads only this container's config file, "new_container" if none exists yet. */
    fun launchConfigSource(context: Context, appId: String): String = try {
        val file = File(com.winlator.xenvironment.ImageFs.find(context).rootDir, "home/${com.winlator.xenvironment.ImageFs.USER}-$appId/.container")
        if (!file.exists()) "new_container" else configSourceValue(JSONObject(file.readText()).optString("configSource"))
    } catch (e: Exception) {
        Timber.w(e, "SessionReport: launch config source failed")
        "unknown"
    }

    fun configProperties(container: Container): Map<String, Any> = buildMap {
        try {
            put("config_source", configSourceValue(container.configSource))
            put("component_updates", ComponentUpdates.appliedOn(container).joinToString(",") { it.id })
            val applied = appliedConfigFile(container).takeIf { it.exists() }?.readText().orEmpty()
            if (applied.isEmpty()) {
                markConfigApplied(container, container.configSource.ifEmpty { "existing" })
                return@buildMap
            }
            val before = JSONObject(applied)
            val after = JSONObject(container.containerJson)
            val changed = ArrayList<String>()
            for (key in after.keys()) {
                if (key in CONFIG_DIFF_IGNORED) continue
                if (key == "extraData") {
                    val b = before.optJSONObject(key) ?: JSONObject()
                    val a = after.optJSONObject(key) ?: JSONObject()
                    for (sub in a.keys()) {
                        if (isIgnoredExtra(sub)) continue
                        if (b.optString(sub) != a.optString(sub)) changed.add("extraData.$sub")
                    }
                } else if (before.has(key) && before.optString(key) != after.optString(key)) {
                    changed.add(key)
                }
            }
            put("config_edited_fields", changed.take(20))
            appliedMatchFile(container).takeIf { it.exists() }?.readText()?.let(BestConfigService.BestConfigMatch::parse)?.let { m ->
                put("config_match_type", m.matchType)
                m.deviceId?.let { put("config_matched_device_id", it) }
                m.gpu?.let { put("config_matched_gpu", it) }
            }
        } catch (e: Exception) {
            Timber.w(e, "SessionReport: config diff failed")
        }
    }

    private const val DESIGN_CAP_LOAD_PCT = 70

    fun designCapDetected(fpsBuckets: List<Int>, loads: List<Pair<Int?, Int?>>): Boolean {
        if (fpsBuckets.isEmpty()) return false
        val capped = fpsBuckets.withIndex().count { (i, fps) ->
            val (coreMax, gpu) = loads.getOrNull(i) ?: return@count false
            (kotlin.math.abs(fps - 30) <= 1 || kotlin.math.abs(fps - 60) <= 1) &&
                coreMax != null && coreMax < DESIGN_CAP_LOAD_PCT &&
                (gpu == null || gpu < DESIGN_CAP_LOAD_PCT)
        }
        return capped * 2 > fpsBuckets.size
    }

    fun exitProperties(
        context: Context?,
        frameRating: FrameRating?,
        windowActivity: WindowActivity,
        container: Container,
        reason: String,
    ): Map<String, Any> = buildMap {
        put("exit_reason", reason)
        GameSessionId.active()?.let { put("session_uuid", it) }
        try {
            putAll(configProperties(container))
            putAll(GameFileDetection.properties(container))
            putAll(windowActivity.snapshot(context, frameRating?.totalFrames ?: 0L, frameRating?.activeMs ?: 0L))
            runCatching { putAll(PowerTelemetry.sessionProperties()) }
                .onFailure { Timber.w(it, "SessionReport: power properties failed") }
            runCatching { putAll(SessionProcessTelemetry.properties()) }
                .onFailure { Timber.w(it, "SessionReport: process properties failed") }
            put("fps_cap_configured", app.gamenative.powercontrol.PowerManager.targetFps.coerceAtLeast(0))
            put("optimize_state", OptimizeState.properties())
            runCatching {
                val designCap = frameRating?.fpsBy5Min?.takeIf { it.isNotEmpty() }
                    ?.let { designCapDetected(it, PowerTelemetry.bucketLoads()) } ?: false
                val legacyShare = (get("bottleneck_share") as? Map<*, *>)?.entries
                    ?.mapNotNull { (k, v) -> (k as? String)?.let { key -> (v as? Number)?.let { key to it.toDouble() } } }
                    ?.toMap()
                putAll(SessionPerfSampler.properties(designCap, frameRating?.fpsBy5Min.orEmpty(), legacyShare))
            }.onFailure { Timber.w(it, "SessionReport: perf verdict failed") }
            if (frameRating != null) {
                put("total_frames", frameRating.totalFrames)
                frameRating.displayFrames.takeIf { it >= 0 }?.let { put("display_frames", it) }
                frameRating.fpsBy5Min.takeIf { it.isNotEmpty() }?.let { fps ->
                    put("fps_by_5min", fps)
                    runCatching { put("design_cap_detected", designCapDetected(fps, PowerTelemetry.bucketLoads())) }
                }
                if (frameRating.totalFrames >= 60) {
                    val p99 = frameRating.getFramePercentileMs(0.99)
                    put("frame_p50_ms", frameRating.getFramePercentileMs(0.50))
                    put("frame_p99_ms", p99)
                    put("frame_p99_clamped", p99 >= FrameRating.FRAME_HIST_CAP_MS)
                }
            }

            if (context == null) return@buildMap
            putAll(AppExitRecorder.takePendingExit(context))
            // Headroom first: a finite reading marks the platform as reporting, so the status comes from it;
            // where it reports nothing the status comes from the kernel's cooling devices.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ThermalHeadroom.read(context)?.let { put("thermal_headroom", (it * 100).roundToInt() / 100.0) }
            }
            ThermalHeadroom.status(context, publish = false)?.let { put("thermal_status", it) }
            ThermalHeadroom.latestSource?.let { put("thermal_source", it) }
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { intent ->
                intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0).takeIf { it > 0 }
                    ?.let { put("battery_temp_c", (it / 10f).roundToInt()) }
                put("charging", intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
            }
            (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.let { dm ->
                dm.getDisplay(Display.DEFAULT_DISPLAY)?.let { put("display_refresh_hz", it.refreshRate.roundToInt()) }
                put("external_display", dm.displays.any { it.displayId != Display.DEFAULT_DISPLAY })
            }
        } catch (e: Exception) {
            Timber.w(e, "SessionReport: exit properties failed")
        }
    }
}

class WindowActivity {

    private class Entry(val className: String, val firstMs: Long) {
        var lastMs: Long = firstMs
        var frames: Long = 0
        var activeMs: Long = 0
        var mapped: Boolean = false
    }

    private var trackedClass: String? = null
    /** "x11_map" when entries came from X11 window maps, "gamescope_frames" when from the daemon's published frames. */
    private var windowSource: String? = null
    private var trackedStartFrames = 0L
    private var trackedStartActiveMs = 0L

    private val lock = Any()
    private var startMs = 0L
    private val windows = LinkedHashMap<String, Entry>()
    private val classByWindowId = HashMap<Int, String>()
    private var batteryStartPct = -1
    private var batteryStartUah: Long? = null
    private var batteryStartTempC = 0
    private var chargingStart: Boolean? = null
    private val thermalTransitions = ArrayList<Pair<Long, Int>>()
    private var powerManager: PowerManager? = null
    // Stored as Any: constructing WindowActivity on API < 29 must not load a class that implements
    // PowerManager.OnThermalStatusChangedListener (added in API 29).
    private var thermalListener: Any? = null
    // True only between a successful addThermalStatusListener and a successful removal.
    private var thermalListenerRegistered = false

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createThermalListener(): PowerManager.OnThermalStatusChangedListener =
        PowerManager.OnThermalStatusChangedListener { status -> noteThermalStatus(status) }

    /**
     * Statuses derived from the kernel's cooling devices, for devices whose platform thermal service
     * reports nothing and so never calls [thermalListener] (see [ThermalHeadroom.status]).
     */
    private val kernelThermalListener: (Int) -> Unit = { status -> noteThermalStatus(status) }

    private fun noteThermalStatus(status: Int) {
        try {
            synchronized(lock) {
                if (thermalTransitions.lastOrNull()?.second != status) {
                    thermalTransitions.add((SystemClock.elapsedRealtime() - startMs) / 1000 to status)
                }
            }
        } catch (e: Exception) {
            Timber.w(e, "WindowActivity: thermal sample failed")
        }
    }

    fun start(context: Context) {
        try {
            begin(context)
        } catch (e: Exception) {
            Timber.w(e, "WindowActivity: start failed")
        }
    }

    private fun begin(context: Context) {
        stop()
        synchronized(lock) {
            startMs = SystemClock.elapsedRealtime()
            windows.clear()
            windowSource = null
            classByWindowId.clear()
            thermalTransitions.clear()
            trackedClass = null
            trackedStartFrames = 0L
            trackedStartActiveMs = 0L
            batteryStartPct = readBatteryPct(context)
            batteryStartUah = readChargeCounter(context)
            batteryStartTempC = 0
            chargingStart = null
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { intent ->
                batteryStartTempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                chargingStart = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                if (thermalListenerRegistered) {
                    // Removing the previous session's listener failed. It is still registered,
                    // so keep using it for this session rather than losing the only reference.
                    val manager = powerManager ?: pm
                    runCatching { synchronized(lock) { thermalTransitions.add(0L to manager.currentThermalStatus) } }
                } else {
                    val listener = createThermalListener()
                    try {
                        synchronized(lock) { thermalTransitions.add(0L to pm.currentThermalStatus) }
                        pm.addThermalStatusListener(listener)
                        powerManager = pm
                        thermalListener = listener
                        thermalListenerRegistered = true
                    } catch (e: Exception) {
                        // Registration did not complete, so there is nothing to unregister. Do not
                        // keep references that would make stop() try to remove an absent listener.
                        Timber.w(e, "WindowActivity: thermal listener registration failed")
                    }
                }
            }
        }
        ThermalHeadroom.addKernelStatusListener(kernelThermalListener)
    }

    fun stop() {
        if (thermalListenerRegistered) {
            try {
                val pm = powerManager
                val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener
                if (pm != null && listener != null) {
                    pm.removeThermalStatusListener(listener)
                }
                thermalListener = null
                powerManager = null
                thermalListenerRegistered = false
            } catch (e: IllegalArgumentException) {
                // PowerManager throws this when the listener is not registered. There is nothing
                // left to remove, so allow a later session to register a fresh listener.
                Timber.w(e, "WindowActivity: thermal listener was not registered")
                thermalListener = null
                powerManager = null
                thermalListenerRegistered = false
            } catch (e: Exception) {
                // Keep both references so a later stop() can retry the removal.
                Timber.w(e, "WindowActivity: stop failed")
            }
        } else {
            thermalListener = null
            powerManager = null
        }
        ThermalHeadroom.removeKernelStatusListener(kernelThermalListener)
    }

    private fun readChargeCounter(context: Context): Long? =
        (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
            ?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            ?.let(PowerTelemetry::validChargeCounter)

    private fun readBatteryPct(context: Context): Int =
        (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1

    fun onWindowContent(window: Window) {
        try {
            entryFor(window)
        } catch (e: Exception) {
            Timber.w(e, "WindowActivity: sample failed")
        }
    }

    fun onTrackedWindow(window: Window?, totalFrames: Long, activeMs: Long) {
        try {
            val next = window?.let { entryFor(it) }
            synchronized(lock) {
                closeTrackedSegment(totalFrames, activeMs)
                trackedClass = next?.className
                trackedStartFrames = totalFrames
                trackedStartActiveMs = activeMs
            }
        } catch (e: Exception) {
            Timber.w(e, "WindowActivity: tracked window failed")
        }
    }

    private fun closeTrackedSegment(totalFrames: Long, activeMs: Long) {
        val cls = trackedClass ?: return
        val delta = totalFrames - trackedStartFrames
        if (delta > 0) windows[cls]?.let { it.frames += delta }
        val activeDelta = activeMs - trackedStartActiveMs
        if (activeDelta > 0) windows[cls]?.let { it.activeMs += activeDelta }
        trackedStartFrames = totalFrames
        trackedStartActiveMs = activeMs
    }

    /**
     * Gamescope sessions have no X11 window maps for the game (it maps on Xwayland). Called once,
     * when the daemon has published enough frames to count as game content, with the launched
     * executable's name as the window class, so game_exited carries the same window fields on both
     * display servers. Frames from this point on are attributed to that entry.
     */
    fun onGamescopeContent(className: String, totalFrames: Long, activeMs: Long) {
        try {
            synchronized(lock) {
                val now = SystemClock.elapsedRealtime()
                if (startMs == 0L) startMs = now
                val cls = className.ifBlank { "gamescope" }
                val entry = windows.getOrPut(cls) { Entry(cls, now) }
                entry.mapped = true
                windowSource = "gamescope_frames"
                closeTrackedSegment(totalFrames, activeMs)
                trackedClass = cls
                trackedStartFrames = totalFrames
                trackedStartActiveMs = activeMs
            }
        } catch (e: Exception) {
            Timber.w(e, "WindowActivity: gamescope content failed")
        }
    }

    fun onWindowMapped(window: Window) {
        try {
            entryFor(window).mapped = true
        } catch (e: Exception) {
            Timber.w(e, "WindowActivity: map failed")
        }
    }

    fun onWindowUnmapped(window: Window) {
        try {
            val entry = synchronized(lock) { classByWindowId[window.id]?.let { windows[it] } } ?: return
            entry.mapped = false
            entry.lastMs = SystemClock.elapsedRealtime()
        } catch (e: Exception) {
            Timber.w(e, "WindowActivity: unmap failed")
        }
    }

    private fun entryFor(window: Window): Entry = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        if (startMs == 0L) startMs = now
        val className = classByWindowId.getOrPut(window.id) { window.className.ifBlank { "unknown" } }
        if (windowSource == null) windowSource = "x11_map"
        windows.getOrPut(className) { Entry(className, now) }
    }

    fun snapshot(context: Context?, totalFrames: Long, activeMs: Long): Map<String, Any> = try {
        buildSnapshot(context, totalFrames, activeMs)
    } catch (e: Exception) {
        Timber.w(e, "WindowActivity: snapshot failed")
        emptyMap()
    }

    private fun buildSnapshot(context: Context?, totalFrames: Long, activeMs: Long): Map<String, Any> = synchronized(lock) {
        closeTrackedSegment(totalFrames, activeMs)
        buildMap {
            val batteryEnd = context?.let { readBatteryPct(it) } ?: -1
            if (batteryStartPct >= 0 && batteryEnd >= 0) {
                put("battery_start_pct", batteryStartPct)
                put("battery_end_pct", batteryEnd)
            }
            val battStartUah = batteryStartUah
            val battEndUah = context?.let { readChargeCounter(it) }
            if (battStartUah != null && battEndUah != null) {
                put("batt_uah_start", battStartUah)
                put("batt_uah_end", battEndUah)
            }
            if (batteryStartTempC > 0) put("battery_temp_start_c", (batteryStartTempC / 10f).roundToInt())
            chargingStart?.let { put("charging_start", it) }
            if (thermalTransitions.isNotEmpty()) {
                put("thermal_peak", thermalTransitions.maxOf { it.second })
                thermalTransitions.firstOrNull { it.second >= PowerManager.THERMAL_STATUS_MODERATE }
                    ?.let { put("time_to_throttle_s", it.first) }
                put("thermal_transitions", thermalTransitions.map { mapOf("t" to it.first, "status" to it.second) })
            }
            if (windows.isNotEmpty()) {
                val now = SystemClock.elapsedRealtime()
                fun endMs(e: Entry) = if (e.mapped) now else e.lastMs
                put("window_classes", windows.keys.joinToString(","))
                windowSource?.let { put("window_source", it) }
                windows.values.maxByOrNull { endMs(it) }?.let { put("last_window_class", it.className) }
                windows.values.maxByOrNull { it.frames }?.takeIf { it.frames > 0 }?.let { main ->
                    put("main_window_class", main.className)
                    put("main_window_seconds", (endMs(main) - main.firstMs) / 1000)
                    put("main_window_active_seconds", main.activeMs / 1000)
                    put("main_window_frames", main.frames)
                    put("main_window_mapped", main.mapped)
                }
                put(
                    "window_timeline",
                    windows.values.map { e ->
                        mapOf(
                            "class" to e.className,
                            "first_s" to ((e.firstMs - startMs) / 1000),
                            "last_s" to ((endMs(e) - startMs) / 1000),
                            "frames" to e.frames,
                            "active_s" to (e.activeMs / 1000),
                        )
                    },
                )
            }
        }
    }
}
