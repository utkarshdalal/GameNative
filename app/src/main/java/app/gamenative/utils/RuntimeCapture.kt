package app.gamenative.utils

import android.content.Context
import app.gamenative.api.GameNativeApi
import app.gamenative.data.GameSource
import com.winlator.container.Container
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections

/**
 * Managed method capture: improves precompiled code coverage for games that generate code at run
 * time. On a game start with code map capture on, and when the code map server takes managed method
 * counts (extension kind 8), a Mono or .NET game runs with a recorder that writes the methods its
 * runtime compiled, each with a hotness score, as a code map in [FexCodeMaps.codeMapDir]. That map is uploaded
 * with the other code maps, so only records this device has not sent go up.
 *
 * Recorders are downloaded from [RECORDER_BASE_URL] and checked against a sibling .sha256 file. A
 * recorder that is not cached yet is fetched in the background and used from the next launch.
 */
object RuntimeCapture {

    private const val TAG = "RuntimeCapture"

    internal const val RECORDER_BASE_URL = "https://downloads.gamenative.app/runtime-recorders"
    internal const val MONO_RUNTIME = "mono-2.0-bdwgc.dll"
    internal const val DOTNET_RUNTIME = "coreclr.dll"
    internal const val MONO_RECORDER = "mono-profiler-gnmethods.dll"
    internal const val DOTNET_RECORDER = "gn-clr-recorder.dll"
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

    private val fetching = Collections.synchronizedSet(HashSet<String>())

    /** Download path of a recorder: per runtime build for Mono, one library for every CoreCLR. */
    internal fun recorderUrl(monoRuntimeSha256: String?): String =
        if (monoRuntimeSha256 != null) "$RECORDER_BASE_URL/$monoRuntimeSha256/$MONO_RECORDER" else "$RECORDER_BASE_URL/dotnet/$DOTNET_RECORDER"

    /** The first known runtime file under [installDir], case-insensitive, at most [MAX_SEARCH_DEPTH] levels down. */
    internal fun findRuntime(installDir: File): File? =
        installDir.walkTopDown().maxDepth(MAX_SEARCH_DEPTH).firstOrNull { f ->
            f.isFile && (f.name.equals(MONO_RUNTIME, true) || f.name.equals(DOTNET_RUNTIME, true))
        }

    /** Whether the game uses anti-cheat: from the game file scan, or from the usual marker files when it has not run. */
    internal fun usesAnticheat(container: Container, installDir: File): Boolean =
        app.gamenative.optimize.OptimizeFiles.anticheat(container)?.isNotEmpty() ?: hasAnticheatMarkers(installDir)

    internal fun hasAnticheatMarkers(installDir: File): Boolean =
        installDir.walkTopDown().maxDepth(2).any { f ->
            val name = f.name.lowercase()
            (f.isDirectory && (name == "easyanticheat" || name == "battleye")) ||
                (f.isFile && (name.endsWith("_be.exe") || name == "start_protected_game.exe"))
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
     * then returns the environment that turns a recorder on for this launch (empty when there is
     * nothing to record). Never waits on the network and never throws.
     */
    @JvmStatic
    fun prepareLaunch(context: Context, container: Container): Map<String, String> {
        return runCatching {
            removePlaced(container)
            if (!FexCodeMaps.managedMethodCountsEnabled()) return emptyMap()
            if (ContainerUtils.extractGameSourceFromContainerId(container.id) == GameSource.CUSTOM_GAME) return emptyMap()
            val installDir = container.drives?.let { ContainerUtils.getADrivePath(it) }?.let { File(it) }?.takeIf { it.isDirectory }
                ?: return emptyMap()
            if (usesAnticheat(container, installDir)) return emptyMap()
            val runtime = findRuntime(installDir) ?: return emptyMap()
            val mono = runtime.name.equals(MONO_RUNTIME, true)
            val target: File
            val sha256: String?
            if (mono) {
                val hashes = FexFileHashes(File(container.rootDir, ".gamenative/runtime-capture-file-hashes.json"))
                sha256 = hashes.sha256(runtime).also { hashes.save() } ?: return emptyMap()
                target = recorderTarget(exeDir(installDir, container.executablePath, runtime) ?: runtime.parentFile) ?: return emptyMap()
            } else {
                sha256 = null
                target = File(container.rootDir, "$DOTNET_RECORDER_DIR/$DOTNET_RECORDER")
            }
            val recorder = cachedRecorder(context, sha256) ?: return emptyMap()
            // Recorded before the copy, so an interrupted launch is still undone next time.
            File(container.rootDir, PLACED_FILE).apply { parentFile?.mkdirs() }
                .writeText(JSONObject().put("placed", JSONArray().put(target.absolutePath)).toString())
            target.parentFile?.mkdirs()
            if (!mono) target.delete()
            Files.copy(recorder.toPath(), target.toPath())
            Timber.tag(TAG).i("Recording managed methods this launch (${if (mono) "Mono" else ".NET"})")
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

    /**
     * The cached recorder (null [monoRuntimeSha256] = the .NET one), or null after starting a
     * background fetch. A 404 is remembered for a day; the .NET recorder is checked for updates daily.
     */
    private fun cachedRecorder(context: Context, monoRuntimeSha256: String?): File? {
        val key = monoRuntimeSha256 ?: "dotnet"
        val dir = File(context.cacheDir, "runtime-recorders").apply { mkdirs() }
        val dll = File(dir, "$key.dll")
        val miss = File(dir, "$key.miss")
        val fresh = { f: File -> System.currentTimeMillis() - f.lastModified() in 0 until DAY_MS }
        val usable = dll.takeIf { it.isFile }
        if ((usable != null && (monoRuntimeSha256 != null || fresh(usable))) || (miss.isFile && fresh(miss))) return usable
        if (fetching.add(key)) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    fetchRecorder(recorderUrl(monoRuntimeSha256), dll, miss)
                } finally {
                    fetching.remove(key)
                }
            }
        }
        return usable
    }

    private fun fetchRecorder(url: String, dll: File, miss: File) {
        val tmp = File(dll.parentFile, "${dll.name}.tmp")
        try {
            val client = GameNativeApi.httpClient
            val expected = client.newCall(Request.Builder().url("$url.sha256").build()).execute().use { r ->
                if (r.code == 404) miss.writeText("")
                if (!r.isSuccessful) return
                parseSha256File(r.body?.string().orEmpty())
            } ?: return
            miss.delete()
            if (dll.isFile && sha256Of(dll) == expected) {
                dll.setLastModified(System.currentTimeMillis())
                return
            }
            client.newCall(Request.Builder().url(url).build()).execute().use { r ->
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
