package app.gamenative.neuralscale

import android.util.Log
import com.winlator.container.Container
import com.winlator.core.AppUtils
import com.winlator.core.WineRegistryEditor
import com.winlator.core.envvars.EnvVars
import java.io.File
import java.util.Locale

object NeuralscaleSettings {
    const val EXTRA_BACKEND = "neuralscaleBackend"
    const val EXTRA_SYNC = "neuralscaleSync"
    const val EXTRA_SHARPNESS = "neuralscaleSharpness"
    const val EXTRA_SPOOF = "neuralscaleSpoof"
    const val EXTRA_POWER = "neuralscalePower"
    const val EXTRA_ULTRAPERF = "neuralscaleUltraPerf"
    const val EXTRA_ANTI_THROTTLE = "neuralscaleAntiThrottle"

    private const val FPS_LIMITER_ENABLED = "fpsLimiterEnabled"
    private const val FPS_LIMITER_TARGET = "fpsLimiterTarget"

    const val BACKEND_OFF = "off"
    const val BACKEND_AUTO = "auto"
    const val BACKEND_FSR3_GPU = "fsr3_gpu"
    const val BACKEND_FSR4_0_NPU = "fsr4_0_npu"
    const val BACKEND_NPU_LITE = "fsr4_1_lite_npu"
    const val BACKEND_NPU_FULL = "fsr4_1_full_npu"
    const val BACKEND_GPU_LITE = "fsr4_1_lite_gpu"
    const val BACKEND_GPU_FULL = "fsr4_1_full_gpu"
    const val BACKEND_SGSR2_GPU = "sgsr2_gpu"

    private val LEGACY = mapOf(
        "gpu" to BACKEND_GPU_FULL,
        "gpu_lite" to BACKEND_GPU_LITE,
        "gpu_full" to BACKEND_GPU_FULL,
        "npu" to BACKEND_NPU_LITE,
        "xess3_gpu" to BACKEND_GPU_LITE,
    )

    private val NPU_BACKENDS = setOf(BACKEND_FSR4_0_NPU, BACKEND_NPU_LITE, BACKEND_NPU_FULL)

    private val API_FAMILIES = listOf(
        "DLSS" to setOf("NVIDIA_DLSS", "NVIDIA_DLSS_FrameGen"),
        "XeSS" to setOf("Intel_XeSS"),
        "FSR" to setOf(
            "AMD_FSR_SDK", "AMD_FSR_Upscaling", "AMD_FidelityFX_SDK",
            "AMD_FidelityFX_FSR2", "AMD_FSR_FrameGen", "AMD_FSR_RayRegen",
        ),
    )

    private val ALL_BACKENDS = setOf(
        BACKEND_OFF, BACKEND_AUTO, BACKEND_FSR3_GPU, BACKEND_FSR4_0_NPU,
        BACKEND_NPU_LITE, BACKEND_NPU_FULL, BACKEND_GPU_LITE, BACKEND_GPU_FULL,
        BACKEND_SGSR2_GPU,
    )

    private val FSR4_BACKENDS = setOf(
        BACKEND_FSR4_0_NPU, BACKEND_NPU_LITE, BACKEND_NPU_FULL,
        BACKEND_GPU_LITE, BACKEND_GPU_FULL,
    )

    const val SYNC_ASYNC = "async"
    const val SYNC_SYNC = "sync"

    const val SPOOF_OFF = "off"
    const val SPOOF_DLSS = "rtx"
    const val SPOOF_RDNA4 = "rdna4"

    const val SPOOF_ENABLED = true

    const val POWER_TURBO = "turbo"
    const val POWER_BALANCED = "balanced"
    const val POWER_LOW = "low"
    const val POWER_BURST = "burst"

    const val OUT_W = 1920
    const val OUT_H = 1080

    const val BACKEND_DEFAULT = BACKEND_OFF
    const val GAME_APIS_NONE = "-"
    const val SYNC_DEFAULT = SYNC_ASYNC
    const val SHARPNESS_DEFAULT = 55
    const val SPOOF_DEFAULT = SPOOF_OFF
    const val POWER_DEFAULT = POWER_TURBO

    private const val DIR = "neuralscale"
    private const val LAYER_NAME = "VK_LAYER_GAMESCOPE_npu"
    private const val LAYER_SONAME = "libVkLayer_gamescope_npu.so"
    private const val LAYER_MANIFEST = "layer/$LAYER_NAME.json"
    private const val QNN_RUNTIME = "libQnnHtp.so"
    private const val QNN_SKEL_V79 = "libQnnHtpV79Skel.so"
    private const val QNN_SKEL_V81 = "libQnnHtpV81Skel.so"
    private const val ADSP_VENDOR = "/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp"

    private val SGSR2_SHADERS = listOf(
        "sgsr2_convert.spv", "sgsr2_activate.spv", "sgsr2_upscale.spv",
    )

    private val NGX_SIG_OVERRIDE = "{41FCC608-8496-4DEF-B43E-7D9BD675A6FF}"
    private val NGX_SIG_ON = byteArrayOf(0x01)
    private val NGX_KEY_BASES = listOf(
        "Software\\NVIDIA Corporation\\Global",
        "System\\ControlSet001\\Services\\nvlddmkm",
    )
    private val NGX_LINK_PATH = "System\\CurrentControlSet\\Services\\nvlddmkm"
    private const val NGX_SERVICE_DISABLED = 4

    private val apisCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<String>>>()

    private val XESS_FSR_BRIDGES = listOf(
        "amd_fidelityfx_vk", "amd_fidelityfx_dx12",
        "amd_fidelityfx_upscaler_dx12", "amd_fidelityfx_upscaler_vk",
        "amd_fidelityfx_loader_dx12",
        "ffx_fsr3upscaler_x64", "ffx_fsr2_api_x64", "libxess",
    )

    private val NGX_CORE_BRIDGES = listOf("nvngx", "_nvngx")

    private val NGX_PLUGIN_ALIASES = listOf("nvngx_dlss")

    private val NVIDIA_SPOOF_DLLS = listOf("nvapi64")

    private val BRIDGES = XESS_FSR_BRIDGES + NGX_CORE_BRIDGES + NVIDIA_SPOOF_DLLS

    private val BRIDGES_ONLY_UNDER_SPOOF = NVIDIA_SPOOF_DLLS.toSet()

    private val NATIVE_FIRST = setOf("nvngx", "_nvngx", "nvapi64")

    private val NEVER_OVERRIDDEN = (NGX_PLUGIN_ALIASES + listOf("nvngx_dlssg", "nvngx_dlssd")).toSet()

    private val SPOOF_DLL_FILES = NVIDIA_SPOOF_DLLS.map { "$it.dll" }.toSet()

    private const val BACKUP_SUFFIX = ".wl_fsr4_orig"

    @JvmStatic
    fun backend(container: Container?): String {
        val raw = container?.getExtra(EXTRA_BACKEND, "").orEmpty()
        LEGACY[raw]?.let { return it }
        return raw.takeIf { it in ALL_BACKENDS } ?: BACKEND_DEFAULT
    }

    @JvmStatic
    fun enabled(container: Container?): Boolean =
        container != null &&
            enabledFor(
                isBionic = container.containerVariant.equals(Container.BIONIC, ignoreCase = true),
                backend = backend(container),
                gameApisCsv = gameApisCsv(container),
                screenSize = container.screenSize,
            )

    @JvmStatic
    fun enabledFor(
        isBionic: Boolean,
        backend: String,
        gameApisCsv: String,
        screenSize: String?,
    ): Boolean =
        isBionic &&
            backend != BACKEND_OFF &&
            gameCanUpscale(gameApisCsv) != false &&
            serveBackendFor(backend, screenSize) != BACKEND_OFF

    @JvmStatic
    fun serveBackendFor(backend: String, screenSize: String?): String = when {
        backend == BACKEND_OFF -> BACKEND_OFF
        backendFits(backend, screenSize) -> backend
        else -> BACKEND_SGSR2_GPU
    }

    @JvmStatic
    fun backendFits(backend: String, screenSize: String?): Boolean =
        backend !in FSR4_BACKENDS || resolutionOk(screenSize)

    @JvmStatic
    fun resolutionOk(container: Container?): Boolean = resolutionOk(container?.screenSize)

    @JvmStatic
    fun resolutionOk(screenSize: String?): Boolean {
        val size = AppUtils.parseScreenSize(screenSize) ?: return false
        return size[0] == OUT_W && size[1] == OUT_H
    }

    @JvmStatic
    fun isNpu(backend: String): Boolean = backend in NPU_BACKENDS

    @JvmStatic
    fun gameApis(container: Container?): List<String>? {
        val root = container?.rootDir ?: return null
        val file = File(root, "file_detection.json")
        if (!file.isFile) return null
        val stamp = file.lastModified()
        val key = root.absolutePath
        apisCache[key]?.let { (cachedStamp, cached) -> if (cachedStamp == stamp) return cached }
        val sdks = runCatching {
            val arr = org.json.JSONObject(file.readText()).optJSONArray("sdks") ?: return@runCatching emptySet<String>()
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }.toSet()
        }.getOrNull() ?: return null
        val apis = API_FAMILIES.filter { family -> family.second.any { it in sdks } }.map { it.first }
        apisCache[key] = stamp to apis
        return apis
    }

    @JvmStatic
    fun gameApisCsv(container: Container?): String {
        val apis = gameApis(container) ?: return ""
        return if (apis.isEmpty()) GAME_APIS_NONE else apis.joinToString(",")
    }

    @JvmStatic
    fun gameCanUpscale(csv: String): Boolean? = when (csv) {
        "" -> null
        GAME_APIS_NONE -> false
        else -> true
    }

    @JvmStatic
    fun sync(container: Container?): Boolean =
        container?.getExtra(EXTRA_SYNC, "").orEmpty() == SYNC_SYNC

    @JvmStatic
    fun sharpness(container: Container?): Int =
        container?.getExtra(EXTRA_SHARPNESS, "").orEmpty().toIntOrNull()
            ?.coerceIn(0, 100) ?: SHARPNESS_DEFAULT

    @JvmStatic
    fun spoof(container: Container?): String {
        if (!SPOOF_ENABLED) return SPOOF_DEFAULT
        return container?.getExtra(EXTRA_SPOOF, "").orEmpty()
            .takeIf { it == SPOOF_DLSS || it == SPOOF_RDNA4 } ?: SPOOF_DEFAULT
    }

    @JvmStatic
    fun power(container: Container?): String = when (container?.getExtra(EXTRA_POWER, "").orEmpty()) {
        POWER_BALANCED -> POWER_BALANCED
        POWER_LOW -> POWER_LOW
        POWER_BURST -> POWER_BURST
        else -> POWER_DEFAULT
    }

    @JvmStatic
    fun ultraPerf(container: Container?): Boolean =
        container?.getExtra(EXTRA_ULTRAPERF, "").orEmpty() == "1"

    @JvmStatic
    fun antiThrottle(container: Container?): Boolean =
        container?.getExtra(EXTRA_ANTI_THROTTLE, "").orEmpty() == "1"

    @JvmStatic
    fun fpsLimit(container: Container?): Int {
        if (container == null) return 0
        if (container.getExtra(FPS_LIMITER_ENABLED, "").orEmpty().let { it == "0" || it.equals("false", ignoreCase = true) }) return 0
        return container.getExtra(FPS_LIMITER_TARGET, "").trim().toIntOrNull()?.takeIf { it > 0 } ?: 0
    }

    @JvmStatic
    fun backendId(container: Container?): String = backendIdFor(backend(container))

    private fun backendIdFor(backend: String): String =
        if (backend == BACKEND_OFF) "" else backend

    @JvmStatic
    fun layer(filesDir: File): File? =
        File(File(filesDir, DIR), "layer/$LAYER_SONAME").takeIf { it.isFile }

    @JvmStatic
    fun npuReady(filesDir: File): Boolean {
        val dir = File(filesDir, DIR)
        if (!File(dir, QNN_RUNTIME).isFile) return false
        val adsp = File(dir, "adsp")
        return File(adsp, QNN_SKEL_V79).isFile || File(adsp, QNN_SKEL_V81).isFile
    }

    @JvmStatic
    fun fullNpuPackReady(filesDir: File): Boolean =
        File(File(File(filesDir, DIR), "1080"), "performance/pass-01-npu.spv").isFile

    @JvmStatic
    fun usable(backend: String, filesDir: File): Boolean = when (backend) {
        BACKEND_AUTO -> true
        BACKEND_GPU_FULL -> false
        BACKEND_SGSR2_GPU -> sgsr2Ready(filesDir)
        BACKEND_FSR4_0_NPU, BACKEND_NPU_LITE -> npuReady(filesDir)
        BACKEND_NPU_FULL -> npuReady(filesDir) && fullNpuPackReady(filesDir)
        else -> true
    }

    private fun sgsr2Ready(filesDir: File): Boolean {
        val dir = File(filesDir, DIR)
        return SGSR2_SHADERS.all { File(dir, it).isFile }
    }

    @JvmStatic
    fun offered(backend: String, filesDir: File, gameApisCsv: String, screenSize: String?): Boolean {
        if (backend == BACKEND_OFF) return true
        if (gameCanUpscale(gameApisCsv) == false) return false
        if (!backendFits(backend, screenSize)) return false
        return when (backend) {
            BACKEND_AUTO -> true
            BACKEND_GPU_FULL -> false
            BACKEND_FSR4_0_NPU -> false
            BACKEND_FSR3_GPU, BACKEND_GPU_LITE, BACKEND_SGSR2_GPU -> true
            BACKEND_NPU_FULL -> fullNpuPackReady(filesDir)
            else -> npuReady(filesDir)
        }
    }

    @JvmStatic
    fun effectiveBackend(container: Container?, filesDir: File): String {
        val chosen = backend(container)
        if (chosen != BACKEND_OFF && gameCanUpscale(gameApisCsv(container)) == false) return BACKEND_OFF
        if (chosen == BACKEND_OFF || chosen == BACKEND_AUTO) return chosen
        val served = serveBackendFor(chosen, container?.screenSize)
        return if (usable(served, filesDir)) served else BACKEND_GPU_LITE
    }

    @JvmStatic
    fun vramMb(container: Container?): Int {
        if (container == null) return 0
        val userReg = File(container.rootDir, ".wine/user.reg")
        if (!userReg.isFile) return 0
        val saved = runCatching {
            WineRegistryEditor(userReg).use {
                it.getStringValue("Software\\Wine\\Direct3D", "VideoMemorySize", "")
            }
        }.getOrDefault("")
        return saved.trim().toIntOrNull()?.takeIf { it > 0 } ?: 0
    }

    @JvmStatic
    fun writeManifest(filesDir: File): File? {
        val so = layer(filesDir) ?: return null
        val file = File(File(filesDir, DIR), LAYER_MANIFEST)
        val json = """
            {
              "file_format_version": "1.0.0",
              "layer": {
                "name": "$LAYER_NAME",
                "type": "GLOBAL",
                "library_path": "${so.absolutePath}",
                "api_version": "1.3.275",
                "implementation_version": "1",
                "description": "GameNative FSR 4 upscaler layer",
                "disable_environment": {
                  "GN_FSR4_DISABLE_LAYER": "1"
                }
              }
            }
        """.trimIndent()
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(json)
            file
        }.getOrNull()
    }

    @JvmStatic
    fun apply(container: Container?, filesDir: File, envVars: EnvVars, nativeLibDir: String?,
              context: android.content.Context? = null) {
        if (container == null) return
        reconcileNgx(container, filesDir)
        if (!enabled(container)) return
        val dir = File(filesDir, DIR)
        val backend = effectiveBackend(container, filesDir)
        if (backend == BACKEND_OFF) {
            Log.i("NeuralscaleSettings", "no upscaler call in this game; NeuralScale stays off")
            return
        }

        val manifest = writeManifest(filesDir)
        if (manifest == null) {
            Log.w("NeuralscaleSettings", "layer missing from the payload; NeuralScale stays off")
            return
        }
        manifest.parent?.let { appendEnv(envVars, "VK_LAYER_PATH", it, ':') }
        val layers = envVars.get("VK_INSTANCE_LAYERS")
        envVars.put(
            "VK_INSTANCE_LAYERS",
            when {
                layers.split(':').any { it == LAYER_NAME } -> layers
                layers.isEmpty() -> LAYER_NAME
                else -> "$LAYER_NAME:$layers"
            },
        )

        val dllDir = File(dir, "dll")
        if (dllDir.isDirectory) appendEnv(envVars, "WINEDLLPATH", dllDir.path, ':')
        envVars.put("WINEDLLOVERRIDES", mergeOverrides(envVars.get("WINEDLLOVERRIDES"), BRIDGES, spoof(container)))

        if (!nativeLibDir.isNullOrEmpty()) {
            appendEnv(envVars, "LD_LIBRARY_PATH", nativeLibDir, ':')
            envVars.put("GN_FSR4_NATIVELIB_DIR", nativeLibDir)
        }

        envVars.put("GN_FSR4_DIR", dir.path)
        envVars.put("DM_FSR4_DIR", dir.path)
        envVars.put("GN_FSR4_ENGINE", backendIdFor(backend))
        envVars.put("GN_FSR4_BACKEND", backendIdFor(backend))
        envVars.put("GN_FSR4_NPU_SYNC", if (sync(container)) "1" else "0")
        envVars.put("GN_FSR4_SHARPNESS", String.format(Locale.ENGLISH, "%.2f", sharpness(container) / 100f))
        envVars.put("GN_FSR4_POWER", power(container))
        envVars.put("GN_FSR4_PRESET", if (ultraPerf(container)) "ultraperf" else "auto")
        envVars.put("GN_FSR4_FPS_LIMIT", fpsLimit(container).toString())
        envVars.put("GN_FSR4_ANTI_THROTTLE", if (antiThrottle(container)) "1" else "0")
        envVars.put("GN_FSR4_CTRL_FILE", File(dir, "ctrl").path)
        envVars.put("GN_FSR4_STATUS_FILE", File(dir, "status").path)
        if (npuReady(filesDir)) {
            val adsp = File(dir, "adsp").path + ";" + ADSP_VENDOR +
                (if (!nativeLibDir.isNullOrEmpty()) ";" + nativeLibDir else "")
            envVars.put("ADSP_LIBRARY_PATH", adsp)
        }

        applyVram(container, envVars)
        applySpoof(container, envVars)
        writeControl(container, filesDir, context)
    }

    private fun reconcileNgx(container: Container, filesDir: File) {
        if (enabled(container)) {
            applyNgxRegistry(container)
            stageBridges(container, filesDir, spoof(container) == SPOOF_DLSS)
        } else if (hasNgxLeftovers(container, filesDir)) {
            removeNgxRegistry(container)
            unstageBridges(container, filesDir)
        }
    }

    private fun hasNgxLeftovers(container: Container, filesDir: File): Boolean {
        val from = File(File(filesDir, DIR), "dll")
        val to = File(container.rootDir, ".wine/drive_c/windows/system32")
        if (!from.isDirectory || !to.isDirectory) return false
        return from.list().orEmpty().any { name ->
            val src = File(from, name)
            val dst = File(to, name)
            src.isFile && dst.isFile && dst.length() == src.length()
        }
    }

    @JvmStatic
    fun applyNgxRegistry(container: Container?): Boolean {
        val wineDir = File(container?.rootDir ?: return false, ".wine")
        val systemReg = File(wineDir, "system.reg")
        if (!systemReg.isFile) return false
        File(wineDir, "drive_c/ProgramData/NVIDIA/NGX/models").mkdirs()
        return runCatching {
            WineRegistryEditor(systemReg).use { reg ->
                reg.setCreateKeyIfNotExist(true)
                healControlSetLink(reg)
                for (base in NGX_KEY_BASES) {
                    reg.setHexValue(base, NGX_SIG_OVERRIDE, NGX_SIG_ON)
                    reg.setStringValue("$base\\NGXCore", "FullPath", "C:\\windows\\system32")
                    reg.setStringValue("$base\\NGXCore", "NGXPath", "C:\\windows\\system32")
                    reg.setDwordValue("$base\\NGXCore", "Enable", 1)
                }
                reg.setDwordValue(
                    "System\\ControlSet001\\Services\\nvlddmkm",
                    "Start",
                    NGX_SERVICE_DISABLED,
                )
            }
            true
        }.getOrDefault(false)
    }

    private fun healControlSetLink(reg: WineRegistryEditor) {
        reg.removeKey(NGX_LINK_PATH, true)
    }

    @JvmStatic
    fun stageBridges(container: Container?, filesDir: File, includeSpoof: Boolean): Int {
        val root = container?.rootDir ?: return 0
        val from = File(File(filesDir, DIR), "dll")
        val to = File(root, ".wine/drive_c/windows/system32")
        if (!from.isDirectory || !to.isDirectory) return 0
        var staged = 0
        for (name in from.list().orEmpty()) {
            val src = File(from, name)
            if (!src.isFile) continue
            val dst = File(to, name)
            if (name in SPOOF_DLL_FILES && !includeSpoof) {
                if (dst.isFile && sameBytes(dst, src)) {
                    val backup = File(to, name + BACKUP_SUFFIX)
                    if (backup.isFile) {
                        if (runCatching { backup.copyTo(dst, overwrite = true) }.isSuccess) backup.delete()
                    } else {
                        dst.delete()
                    }
                }
                continue
            }
            if (dst.isFile && !sameBytes(dst, src) && !File(to, name + BACKUP_SUFFIX).exists()) {
                runCatching { dst.copyTo(File(to, name + BACKUP_SUFFIX), overwrite = false) }
            }
            if (runCatching { src.copyTo(dst, overwrite = true) }.isSuccess) staged++
        }
        return staged
    }

    private fun sameBytes(a: File, b: File): Boolean =
        a.isFile && b.isFile && a.length() == b.length() &&
            runCatching { a.readBytes().contentEquals(b.readBytes()) }.getOrDefault(false)

    @JvmStatic
    fun removeNgxRegistry(container: Container?): Boolean {
        val wineDir = File(container?.rootDir ?: return false, ".wine")
        val systemReg = File(wineDir, "system.reg")
        if (!systemReg.isFile) return false
        val ours = runCatching {
            val t = systemReg.readText()
            t.contains(NGX_SIG_OVERRIDE) || t.contains("\\\\CurrentControlSet\\\\Services\\\\nvlddmkm")
        }.getOrDefault(false)
        if (!ours) return false
        return runCatching {
            WineRegistryEditor(systemReg).use { reg ->
                healControlSetLink(reg)
                for (base in NGX_KEY_BASES) {
                    reg.removeValue(base, NGX_SIG_OVERRIDE)
                    reg.removeValue("$base\\NGXCore", "NGXPath")
                    reg.removeValue("$base\\NGXCore", "Enable")
                }
                reg.removeValue("System\\ControlSet001\\Services\\nvlddmkm", "Start")
            }
            true
        }.getOrDefault(false)
    }

    @JvmStatic
    fun unstageBridges(container: Container?, filesDir: File): Int {
        val root = container?.rootDir ?: return 0
        val from = File(File(filesDir, DIR), "dll")
        val to = File(root, ".wine/drive_c/windows/system32")
        if (!from.isDirectory || !to.isDirectory) return 0
        var removed = 0
        for (name in from.list().orEmpty()) {
            val src = File(from, name)
            val dst = File(to, name)
            if (!src.isFile || !dst.isFile || !sameBytes(dst, src)) continue
            val backup = File(to, name + BACKUP_SUFFIX)
            val restored = backup.isFile && runCatching { backup.copyTo(dst, overwrite = true) }.isSuccess
            if (restored) {
                backup.delete()
                removed++
            } else if (dst.delete()) {
                removed++
            }
        }
        return removed
    }

    private fun applyVram(container: Container?, envVars: EnvVars) {
        val mb = vramMb(container)
        if (mb > 0) {
            envVars.put("GN_FSR4_VRAM_MB", mb.toString())
            envVars.put("GN_FSR4_VRAM_OVERRIDE", "1")
            envVars.put("WRAPPER_VMEM_MAX_SIZE", mb.toString())
        } else {
            envVars.put("GN_FSR4_VRAM_OVERRIDE", "0")
        }
    }

    private fun applySpoof(container: Container?, envVars: EnvVars) {
        val mode = spoof(container)
        val vram = vramMb(container)
        val vramArg = if (vram > 0) "; dxgi.maxDeviceMemory = $vram" else ""
        when (mode) {
            SPOOF_RDNA4 -> {
                envVars.put("GN_FSR4_GPU_SPOOF", "rdna4")
                envVars.put("GN_FSR4_SPOOF_DLSS", "0")
                envVars.put("WRAPPER_DEVICE_NAME", "AMD Radeon RX 9070 XT")
                envVars.put("WRAPPER_VENDOR_ID", "4098")
                envVars.put("WRAPPER_DEVICE_ID", "30032")
                envVars.put("VKD3D_SHADER_MODEL", "6_8")
                appendDxvkConfig(
                    envVars,
                    "dxgi.customVendorId = 1002; dxgi.customDeviceId = 7550; " +
                        "dxgi.customDeviceDesc = \"AMD Radeon RX 9070 XT\"$vramArg",
                )
            }
            SPOOF_DLSS -> {
                envVars.put("GN_FSR4_GPU_SPOOF", "rtx")
                envVars.put("GN_FSR4_SPOOF_DLSS", "1")
                envVars.put("PROTON_ENABLE_NVAPI", "1")
                envVars.put("PROTON_FORCE_NVAPI", "1")
                envVars.put("DXVK_ENABLE_NVAPI", "1")
                envVars.put("WINE_HIDE_NVIDIA_GPU", "0")
                envVars.put("WRAPPER_DEVICE_NAME", "NVIDIA GeForce RTX 2060")
                envVars.put("WRAPPER_VENDOR_ID", "4318")
                envVars.put("WRAPPER_DEVICE_ID", "7944")
                appendDxvkConfig(
                    envVars,
                    "dxgi.hideNvidiaGpu = False; dxgi.customVendorId = 10de; " +
                        "dxgi.customDeviceId = 1f08; " +
                        "dxgi.customDeviceDesc = \"NVIDIA GeForce RTX 2060\"$vramArg",
                )
            }
            else -> {
                envVars.put("GN_FSR4_GPU_SPOOF", "off")
                envVars.put("GN_FSR4_SPOOF_DLSS", "0")
                if (vram > 0) appendDxvkConfig(envVars, "dxgi.maxDeviceMemory = $vram")
            }
        }
    }

    private fun appendDxvkConfig(envVars: EnvVars, extra: String) {
        val current = envVars.get("DXVK_CONFIG")
        envVars.put("DXVK_CONFIG", if (current.isEmpty()) extra else "$current; $extra")
    }

    @JvmStatic
    fun writeControl(container: Container?, filesDir: File, context: android.content.Context? = null): Boolean {
        if (container == null) return false
        val file = File(File(filesDir, DIR), "ctrl")
        val text = "enabled=${if (enabled(container)) 1 else 0}\n" +
            "backend=${backendIdFor(effectiveBackend(container, filesDir))}\n" +
            "npu_sync=${if (sync(container)) 1 else 0}\n" +
            "sharpness=${sharpness(container) / 100f}\n" +
            "fps_limit=${fpsLimit(container)}\n" +
            "anti_throttle=${if (antiThrottle(container)) 1 else 0}\n" +
            thermalLines(context)
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(text)
            true
        }.getOrDefault(false)
    }

    private fun thermalLines(context: android.content.Context?): String {
        if (context == null) return "thermal_headroom=-1.0\nbatt_temp_c=0.0\n"
        val headroom = runCatching { app.gamenative.powercontrol.metrics.ThermalHeadroom.read(context) }
            .getOrNull() ?: Float.NaN
        val head = if (headroom.isFinite() && headroom > 0f) headroom else -1f
        val batt = runCatching {
            context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0)
                ?.takeIf { it > 0 }
                ?.let { it / 10f }
        }.getOrNull() ?: 0f
        return "thermal_headroom=$head\nbatt_temp_c=$batt\n"
    }

    data class Status(
        val backendTag: String,
        val active: Boolean,
        val npu: Boolean,
        val quality: String,
        val render: String,
        val output: String,
        val preset: String,
        val gpuUs: Int,
        val htpUs: Int,
        val dispatches: Long,
        val reason: String,
        val driver: String,
        val ahb: String,
        val npuState: String,
    )

    @JvmStatic
    fun readStatus(filesDir: File): Status? {
        val file = File(File(filesDir, DIR), "status")
        val text = runCatching { if (file.isFile) file.readText() else null }.getOrNull() ?: return null
        val map = text.lineSequence()
            .mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at).trim() to line.substring(at + 1).trim()
            }
            .toMap()
        if (map.isEmpty()) return null
        return Status(
            backendTag = map["backend_tag"].orEmpty(),
            active = map["active"] == "1",
            npu = map["npu"] == "1",
            quality = map["quality"].orEmpty(),
            render = map["render"].orEmpty(),
            output = map["output"].orEmpty(),
            preset = map["preset"].orEmpty(),
            gpuUs = map["gpu_us"]?.toIntOrNull() ?: 0,
            htpUs = map["htp_us"]?.toIntOrNull() ?: 0,
            dispatches = map["dispatches"]?.toLongOrNull() ?: 0L,
            reason = map["reason"].orEmpty(),
            driver = map["driver"].orEmpty(),
            ahb = map["ahb"].orEmpty(),
            npuState = map["npu_state"].orEmpty(),
        )
    }

    @JvmStatic
    fun applyLive(container: Container?, filesDir: File, context: android.content.Context? = null): Boolean =
        writeControl(container, filesDir, context)

    private fun appendEnv(envVars: EnvVars, key: String, value: String, separator: Char) {
        val current = envVars.get(key)
        envVars.put(key, if (current.isEmpty()) value else value + separator + current)
    }

    @JvmStatic
    fun mergeOverrides(current: String, names: List<String>, spoof: String): String {
        val want = if (spoof == SPOOF_DLSS) names else names.filter { it !in BRIDGES_ONLY_UNDER_SPOOF }
        val managed = (want + BRIDGES_ONLY_UNDER_SPOOF + NEVER_OVERRIDDEN).toSet()
        val kept = ArrayList<String>()
        for (raw in current.split(';')) {
            val entry = raw.trim()
            if (entry.isEmpty()) continue
            val name = entry.substringBefore('=')
                .replace('\\', '/').lowercase().removeSuffix(".dll").substringAfterLast('/')
            if (name !in managed) kept.add(entry)
        }
        return (kept + want.filter { it !in NEVER_OVERRIDDEN }
            .map { if (it in NATIVE_FIRST) "$it=n,b" else "$it=b,n" }).joinToString(";")
    }
}
