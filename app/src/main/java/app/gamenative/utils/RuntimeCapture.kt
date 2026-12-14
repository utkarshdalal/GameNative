package app.gamenative.utils

import android.content.Context
import app.gamenative.api.GameNativeApi
import app.gamenative.data.GameSource
import com.winlator.container.Container
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Starts a managed runtime's recorder for a game launch and removes it afterwards. Recorders are
 * downloaded at launch, checked against a sibling .sha256 file, and cached.
 *
 * Unity Mono games ship mono-2.0-bdwgc.dll and .NET games coreclr.dll. A 32-bit .NET Framework game ships
 * neither: its executable has a CLR header and runs on Wine Mono (libmono-2.0-x86.dll in the prefix), which
 * loads the same Mono profiler, built for x86, from the executable's folder when MONO_PROFILE is set.
 */
object RuntimeCapture {

    private const val TAG = "RuntimeCapture"

    internal const val RECORDER_BASE_URL = "https://downloads.gamenative.app/runtime-recorders"
    internal const val MONO_RUNTIME = "mono-2.0-bdwgc.dll"
    internal const val DOTNET_RUNTIME = "coreclr.dll"
    internal const val MONO_RECORDER = "mono-profiler-gnmethods.dll"
    internal const val DOTNET_RECORDER = "gn-clr-recorder.dll"
    // The x86 build of the Mono profiler (Wine Mono); placed under MONO_RECORDER's name, the one Mono looks for.
    internal const val MONO_X86_RECORDER = "mono-profiler-gnmethods-x86.dll"
    internal const val DOTNET_PROFILER_CLSID = "{6E1D5A9C-3B7F-4C2E-9A41-7D0B8F52C3E6}"

    // Windows paths passed to the game use forward slashes.
    internal const val OUTPUT_DIR_WINDOWS = "C:/users/xuser/AppData/Local/fex-emu/codemap/new"
    private const val DOTNET_RECORDER_DIR = ".wine/drive_c/users/xuser/AppData/Local/gamenative/runtime-capture"
    internal const val DOTNET_RECORDER_WINDOWS = "C:/users/xuser/AppData/Local/gamenative/runtime-capture/$DOTNET_RECORDER"

    internal val MONO_ENV = mapOf("MONO_PROFILE" to "gnmethods:$OUTPUT_DIR_WINDOWS")
    internal val DOTNET_ENV = listOf("CORECLR_", "DOTNET_").flatMap { prefix ->
        listOf(
            "${prefix}ENABLE_PROFILING" to "1",
            "${prefix}PROFILER" to DOTNET_PROFILER_CLSID,
            "${prefix}PROFILER_PATH_64" to DOTNET_RECORDER_WINDOWS,
        )
    }.toMap() + ("GN_RUNTIME_CAPTURE_OUTPUT" to OUTPUT_DIR_WINDOWS)

    private const val PLACED_FILE = ".gamenative/runtime-capture-placed.json"
    private const val MAX_SEARCH_DEPTH = 4
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val MAX_RECORDER_BYTES = 16L * 1024 * 1024
    private const val FETCH_TIMEOUT_MS = 5_000L

    internal enum class Kind(val cacheKey: String, val url: String) {
        MONO("mono", "$RECORDER_BASE_URL/mono/$MONO_RECORDER"),
        WINE_MONO_X86("mono-x86", "$RECORDER_BASE_URL/mono/$MONO_X86_RECORDER"),
        DOTNET("dotnet", "$RECORDER_BASE_URL/dotnet/$DOTNET_RECORDER"),
    }

    internal fun recorderUrl(mono: Boolean): String = (if (mono) Kind.MONO else Kind.DOTNET).url

    private const val PE32_MAGIC = 0x10b
    private const val MACHINE_I386 = 0x14c
    private const val COMIMAGE_FLAGS_ILONLY = 0x1
    private const val COMIMAGE_FLAGS_32BITREQUIRED = 0x2
    private const val COMIMAGE_FLAGS_32BITPREFERRED = 0x20000

    /**
     * Whether [exe] is a .NET Framework executable that runs as a 32-bit process: a PE32 i386 image with a CLR
     * header that is not IL-only, or asks for 32 bits (32BITREQUIRED or 32BITPREFERRED). An AnyCPU IL-only
     * image runs as a 64-bit process (Wine Mono's x86_64 runtime) and is not recorded.
     */
    internal fun isNetFramework32(exe: File): Boolean = runCatching {
        java.io.RandomAccessFile(exe, "r").use { f ->
            fun u16(at: Long): Int { f.seek(at); return f.read() or (f.read() shl 8) }
            fun u32(at: Long): Long { f.seek(at); return (f.read().toLong() or (f.read().toLong() shl 8) or (f.read().toLong() shl 16) or (f.read().toLong() shl 24)) }
            if (f.length() < 0x40 || u16(0) != 0x5a4d) return false
            val pe = u32(0x3c)
            if (pe <= 0 || pe + 0x18 + 0x60 + 15 * 8 > f.length() || u32(pe) != 0x00004550L) return false
            if (u16(pe + 4) != MACHINE_I386) return false
            val sections = u16(pe + 6)
            val optSize = u16(pe + 20)
            val opt = pe + 24
            if (u16(opt) != PE32_MAGIC || optSize < 0x60 + 15 * 8) return false
            val clrRva = u32(opt + 0x60 + 14 * 8)
            if (clrRva == 0L || u32(opt + 0x60 + 14 * 8 + 4) < 0x48) return false
            var sec = opt + optSize
            for (i in 0 until sections) {
                val vsize = u32(sec + 8); val va = u32(sec + 12); val rawSize = u32(sec + 16); val raw = u32(sec + 20)
                if (clrRva >= va && clrRva < va + maxOf(vsize, rawSize)) {
                    val at = clrRva - va + raw
                    if (at + 20 > f.length()) return false
                    val flags = u32(at + 16)
                    return (flags and COMIMAGE_FLAGS_ILONLY.toLong()) == 0L ||
                        (flags and (COMIMAGE_FLAGS_32BITREQUIRED or COMIMAGE_FLAGS_32BITPREFERRED).toLong()) != 0L
                }
                sec += 40
            }
            false
        }
    }.getOrDefault(false)

    /** The game's executable in [installDir] when it is a 32-bit .NET Framework program, else null. */
    internal fun wineMonoExe(installDir: File, executablePath: String?): File? {
        val path = executablePath?.takeIf { it.isNotBlank() } ?: return null
        // installDir is the A: drive; an A:\ path is relative to it, another drive is not the game's folder
        val rel = when {
            Regex("^[Aa]:[\\\\/]").containsMatchIn(path) -> path.substring(3)
            Regex("^[A-Za-z]:").containsMatchIn(path) -> return null
            else -> path
        }
        val exe = FileUtils.resolveCaseInsensitive(installDir, rel.replace('\\', '/')).takeIf { it.isFile } ?: return null
        return exe.takeIf { isNetFramework32(it) }
    }

    /** The first known runtime file under [installDir], case-insensitive, at most [MAX_SEARCH_DEPTH] levels down. */
    internal fun findRuntime(installDir: File): File? =
        installDir.walkTopDown().maxDepth(MAX_SEARCH_DEPTH).firstOrNull { f ->
            f.isFile && (f.name.equals(MONO_RUNTIME, true) || f.name.equals(DOTNET_RUNTIME, true))
        }

    /** The directory of the game's executable, or for a Unity runtime the folder that holds MonoBleedingEdge. */
    internal fun exeDir(installDir: File, executablePath: String?, runtime: File): File? {
        executablePath?.takeIf { it.isNotBlank() }?.let { rel ->
            FileUtils.resolveCaseInsensitive(installDir, rel.replace('\\', '/')).takeIf { it.isFile }?.parentFile?.let { return it }
        }
        val embed = runtime.parentFile
        if (embed?.name.equals("EmbedRuntime", true) && embed?.parentFile?.name.equals("MonoBleedingEdge", true)) {
            return embed?.parentFile?.parentFile
        }
        return null
    }

    /** Where the Mono recorder goes in [dir], or null when a file of that name is already there. */
    internal fun recorderTarget(dir: File): File? =
        File(dir, MONO_RECORDER).takeIf { target -> dir.listFiles()?.none { it.name.equals(MONO_RECORDER, true) } ?: !target.exists() }

    /** The hash in a .sha256 file ("<hex>" or "<hex>  <name>"), or null. */
    internal fun parseSha256File(text: String): String? =
        text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase()?.takeIf { Regex("^[0-9a-f]{64}$").matches(it) }

    /**
     * Called on a game start with code map capture on. Removes the recorder an earlier launch placed,
     * then returns the environment for this launch's recorder, or an empty map. Never waits on the
     * network and never throws.
     */
    @JvmStatic
    fun prepareLaunch(context: Context, container: Container): Map<String, String> {
        return runCatching {
            removePlaced(container)
            if (!FexCodeMaps.managedMethodsEnabled() || container.isAnticheatEnabled) return emptyMap()
            if (ContainerUtils.extractGameSourceFromContainerId(container.id) == GameSource.CUSTOM_GAME) return emptyMap()
            val installDir = container.drives?.let { ContainerUtils.getADrivePath(it) }?.let { File(it) }?.takeIf { it.isDirectory }
                ?: return emptyMap()
            val runtime = findRuntime(installDir)
            val wineMonoExe = if (runtime == null) wineMonoExe(installDir, container.executablePath) ?: return emptyMap() else null
            val kind = when {
                wineMonoExe != null -> Kind.WINE_MONO_X86
                runtime!!.name.equals(MONO_RUNTIME, true) -> Kind.MONO
                else -> Kind.DOTNET
            }
            val mono = kind != Kind.DOTNET
            val target = when (kind) {
                Kind.WINE_MONO_X86 -> recorderTarget(wineMonoExe!!.parentFile) ?: return emptyMap()
                Kind.MONO -> recorderTarget(exeDir(installDir, container.executablePath, runtime!!) ?: runtime.parentFile) ?: return emptyMap()
                Kind.DOTNET -> File(container.rootDir, "$DOTNET_RECORDER_DIR/$DOTNET_RECORDER")
            }
            val recorder = cachedRecorder(context, kind) ?: return emptyMap()
            // Recorded before the copy, so an interrupted launch is still undone next time.
            File(container.rootDir, PLACED_FILE).apply { parentFile?.mkdirs() }
                .writeText(JSONObject().put("placed", JSONArray().put(target.absolutePath)).toString())
            target.parentFile?.mkdirs()
            if (!mono) target.delete()
            Files.copy(recorder.toPath(), target.toPath())
            Timber.tag(TAG).i("Recording managed methods this launch (${when (kind) { Kind.MONO -> "Mono"; Kind.WINE_MONO_X86 -> "Wine Mono x86"; Kind.DOTNET -> ".NET" }})")
            if (mono) MONO_ENV else DOTNET_ENV
        }.onFailure { Timber.tag(TAG).w(it, "Managed method capture not applied") }.getOrDefault(emptyMap())
    }

    /** Removes the recorder a launch placed. Called after the session and at the next launch. */
    @JvmStatic
    fun removePlaced(container: Container) {
        val file = File(container.rootDir, PLACED_FILE)
        if (!file.isFile) return
        runCatching {
            val placed = JSONObject(file.readText()).getJSONArray("placed")
            for (i in 0 until placed.length()) File(placed.getString(i)).delete()
        }
        file.delete()
    }

    /** Whether [path] names one of the recorder libraries. */
    internal fun isRecorder(path: String): Boolean {
        val name = path.substringAfterLast('\\').substringAfterLast('/')
        return name.equals(MONO_RECORDER, true) || name.equals(DOTNET_RECORDER, true)
    }

    /**
     * The recorder, downloaded now when it is not cached or its daily check is due; null when there is
     * none. A 404 is remembered for a day; on any other failure a cached copy is used as it is.
     */
    private fun cachedRecorder(context: Context, kind: Kind): File? {
        val key = kind.cacheKey
        val dir = File(context.cacheDir, "runtime-recorders").apply { mkdirs() }
        val dll = File(dir, "$key.dll")
        val miss = File(dir, "$key.miss")
        val fresh = { f: File -> System.currentTimeMillis() - f.lastModified() in 0 until DAY_MS }
        if ((dll.isFile && fresh(dll)) || (miss.isFile && fresh(miss))) return dll.takeIf { it.isFile }
        fetchRecorder(kind.url, dll, miss)
        return dll.takeIf { it.isFile }
    }

    private fun fetchRecorder(url: String, dll: File, miss: File) {
        val tmp = File(dll.parentFile, "${dll.name}.tmp")
        try {
            val deadline = System.currentTimeMillis() + FETCH_TIMEOUT_MS
            fun client() = GameNativeApi.httpClient.newBuilder()
                .callTimeout((deadline - System.currentTimeMillis()).coerceAtLeast(1), TimeUnit.MILLISECONDS).build()
            val expected = client().newCall(Request.Builder().url("$url.sha256").build()).execute().use { r ->
                if (r.code == 404) miss.writeText("")
                if (!r.isSuccessful) return
                parseSha256File(r.body?.string().orEmpty())
            } ?: return
            miss.delete()
            if (dll.isFile && sha256Of(dll) == expected) {
                dll.setLastModified(System.currentTimeMillis())
                return
            }
            client().newCall(Request.Builder().url(url).build()).execute().use { r ->
                val body = r.body
                if (!r.isSuccessful || body == null || body.contentLength() > MAX_RECORDER_BYTES) return
                body.byteStream().use { input -> FileOutputStream(tmp).use { input.copyTo(it) } }
            }
            if (tmp.length() <= MAX_RECORDER_BYTES && sha256Of(tmp) == expected && tmp.renameTo(dll)) {
                Timber.tag(TAG).i("Recorder cached from $url")
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w("Recorder not fetched from $url: ${e.message}")
        } finally {
            tmp.delete()
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
