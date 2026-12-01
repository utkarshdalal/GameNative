package app.gamenative.neuralscale

import android.util.Log
import com.winlator.container.Container
import com.winlator.core.KeyValueSet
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

    const val BACKEND_OFF = "off"
    const val BACKEND_GPU = "gpu"
    const val BACKEND_NPU = "npu"

    const val SYNC_ASYNC = "async"
    const val SYNC_SYNC = "sync"

    const val SPOOF_OFF = "off"
    const val SPOOF_DLSS = "rtx"
    const val SPOOF_RDNA4 = "rdna4"

    const val POWER_TURBO = "turbo"
    const val POWER_BALANCED = "balanced"
    const val POWER_LOW = "low"

    const val BACKEND_DEFAULT = BACKEND_OFF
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

    private val FASTRPC_NODES = listOf(
        "/dev/fastrpc-cdsp",
        "/dev/fastrpc-adsp",
        "/dev/fastrpc-cdsp-secure",
        "/dev/fastrpc-adsp-secure",
    )

    private val BRIDGES = listOf(
        "nvngx", "_nvngx", "nvngx_dlss", "nvapi64",
        "amd_fidelityfx_vk", "amd_fidelityfx_dx12",
        "amd_fidelityfx_upscaler_dx12", "amd_fidelityfx_upscaler_vk",
        "amd_fidelityfx_loader_dx12",
        "ffx_fsr3upscaler_x64", "ffx_fsr2_api_x64", "libxess",
    )

    @JvmStatic
    fun backend(container: Container?): String =
        container?.getExtra(EXTRA_BACKEND, "").orEmpty()
            .takeIf { it == BACKEND_GPU || it == BACKEND_NPU } ?: BACKEND_DEFAULT

    @JvmStatic
    fun enabled(container: Container?): Boolean = backend(container) != BACKEND_OFF

    @JvmStatic
    fun sync(container: Container?): Boolean =
        container?.getExtra(EXTRA_SYNC, "").orEmpty() == SYNC_SYNC

    @JvmStatic
    fun sharpness(container: Container?): Int =
        container?.getExtra(EXTRA_SHARPNESS, "").orEmpty().toIntOrNull()
            ?.coerceIn(0, 100) ?: SHARPNESS_DEFAULT

    @JvmStatic
    fun spoof(container: Container?): String =
        container?.getExtra(EXTRA_SPOOF, "").orEmpty()
            .takeIf { it == SPOOF_DLSS || it == SPOOF_RDNA4 } ?: SPOOF_DEFAULT

    @JvmStatic
    fun power(container: Container?): String = when (container?.getExtra(EXTRA_POWER, "").orEmpty()) {
        POWER_BALANCED -> POWER_BALANCED
        POWER_LOW -> POWER_LOW
        else -> POWER_DEFAULT
    }

    @JvmStatic
    fun ultraPerf(container: Container?): Boolean =
        container?.getExtra(EXTRA_ULTRAPERF, "").orEmpty() == "1"

    @JvmStatic
    fun backendId(container: Container?): String = backendIdFor(backend(container))

    private fun backendIdFor(backend: String): String = when (backend) {
        BACKEND_NPU -> "fsr4_1_lite_npu"
        BACKEND_GPU -> "fsr4_1_full_gpu"
        else -> ""
    }

    @JvmStatic
    fun layer(filesDir: File): File? =
        File(File(filesDir, DIR), "layer/$LAYER_SONAME").takeIf { it.isFile }

    @JvmStatic
    fun fastrpcAvailable(): Boolean = FASTRPC_NODES.any { path ->
        runCatching { java.io.RandomAccessFile(path, "rw").use { true } }.getOrDefault(false)
    }

    @JvmStatic
    fun npuReady(filesDir: File): Boolean {
        val dir = File(filesDir, DIR)
        if (!File(dir, QNN_RUNTIME).isFile) return false
        val adsp = File(dir, "adsp")
        if (!File(adsp, QNN_SKEL_V79).isFile && !File(adsp, QNN_SKEL_V81).isFile) return false
        return fastrpcAvailable()
    }

    @JvmStatic
    fun effectiveBackend(container: Container?, filesDir: File): String =
        if (backend(container) == BACKEND_NPU && !npuReady(filesDir)) BACKEND_GPU else backend(container)

    @JvmStatic
    fun vramMb(container: Container?): Int {
        if (container == null) return 0
        val driver = runCatching {
            KeyValueSet(container.graphicsDriverConfig).getInt("maxDeviceMemory", 0)
        }.getOrDefault(0)
        if (driver > 0) return driver
        val extra = runCatching {
            KeyValueSet(container.dxWrapperConfig).getInt("videoMemorySize", 0)
        }.getOrDefault(0)
        if (extra > 0 && extra != 2048) return extra
        return 0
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
    fun stageAssets(context: android.content.Context, filesDir: File): Boolean =
        NeuralScalePayload.installBlocking(context)

    @JvmStatic
    fun apply(container: Container?, filesDir: File, envVars: EnvVars, nativeLibDir: String?) {
        if (container == null || !enabled(container)) return
        val dir = File(filesDir, DIR)
        val backend = effectiveBackend(container, filesDir)

        val manifest = writeManifest(filesDir)
        if (manifest == null) {
            Log.w("NeuralscaleSettings", "layer missing from the payload; NeuralScale stays off")
            return
        }
        manifest.parent?.let { appendEnv(envVars, "VK_LAYER_PATH", it, ':') }
        envVars.put("VK_INSTANCE_LAYERS", LAYER_NAME)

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
        envVars.put("GN_FSR4_CTRL_FILE", File(dir, "ctrl").path)
        envVars.put("GN_FSR4_STATUS_FILE", File(dir, "status").path)
        if (npuReady(filesDir)) {
            val adsp = File(dir, "adsp").path + ";" + ADSP_VENDOR +
                (if (!nativeLibDir.isNullOrEmpty()) ";" + nativeLibDir else "")
            envVars.put("ADSP_LIBRARY_PATH", adsp)
        }

        applyVram(container, envVars)
        applySpoof(container, envVars)
        writeControl(container, filesDir)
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
    fun writeControl(container: Container?, filesDir: File): Boolean {
        if (container == null) return false
        val file = File(File(filesDir, DIR), "ctrl")
        val text = "enabled=${if (enabled(container)) 1 else 0}\n" +
            "backend=${backendIdFor(effectiveBackend(container, filesDir))}\n" +
            "npu_sync=${if (sync(container)) 1 else 0}\n" +
            "sharpness=${sharpness(container) / 100f}\n"
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(text)
            true
        }.getOrDefault(false)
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
    fun applyLive(container: Container?, filesDir: File): Boolean = writeControl(container, filesDir)

    private fun appendEnv(envVars: EnvVars, key: String, value: String, separator: Char) {
        val current = envVars.get(key)
        envVars.put(key, if (current.isEmpty()) value else value + separator + current)
    }

    private fun mergeOverrides(current: String, names: List<String>, spoof: String): String {
        val want = if (spoof == SPOOF_DLSS) names else names - "nvapi64"
        val managed = want.toSet()
        val kept = ArrayList<String>()
        for (raw in current.split(';')) {
            val entry = raw.trim()
            if (entry.isEmpty()) continue
            val name = entry.substringBefore('=')
                .replace('\\', '/').lowercase().removeSuffix(".dll").substringAfterLast('/')
            if (name !in managed) kept.add(entry)
        }
        return (kept + want.map { "$it=b,n" }).joinToString(";")
    }
}
