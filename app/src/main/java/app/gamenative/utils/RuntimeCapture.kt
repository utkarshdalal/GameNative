package app.gamenative.utils

import android.content.Context
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.api.AccountApi
import app.gamenative.api.ApiResult
import app.gamenative.api.GameNativeApi
import app.gamenative.data.GameSource
import com.winlator.container.Container
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.GZIPOutputStream

/**
 * Runtime capture: improves precompiled code coverage for games that generate code at run time.
 * At a game launch with code map capture on, a game with a Mono or .NET runtime is run with that
 * runtime's own switches for writing the list of methods it compiles to one fixed file in the prefix.
 * After the session the file is uploaded and deleted. No game code or assets are read or sent.
 *
 * Mono needs a recorder library built for the exact runtime file. It is downloaded from
 * [RECORDER_BASE_URL]/<runtime sha256>/[MONO_RECORDER] (with a sibling .sha256 file) in the
 * background and used from the next launch on; a 404 means that runtime build has none.
 */
object RuntimeCapture {

    private const val TAG = "RuntimeCapture"

    internal const val RECORDER_BASE_URL = "https://downloads.gamenative.app/runtime-recorders"
    internal const val MONO_RECORDER = "mono-profiler-aot.dll"
    internal const val MONO_RUNTIME = "mono-2.0-bdwgc.dll"
    internal const val DOTNET_RUNTIME = "coreclr.dll"

    private const val OUTPUT_DIR_WINDOWS = "C:\\users\\xuser\\AppData\\Local\\gamenative\\runtime-capture"
    internal const val OUTPUT_DIR = ".wine/drive_c/users/xuser/AppData/Local/gamenative/runtime-capture"
    internal const val MONO_OUTPUT = "mono.aotprofile"
    internal const val DOTNET_OUTPUT = "dotnet.nettrace"

    // Runtime switches for each kind. Not yet proven on a device; tune here.
    internal val MONO_ENV = mapOf(
        "MONO_PROFILE" to "aot:output=$OUTPUT_DIR_WINDOWS\\$MONO_OUTPUT",
    )
    internal val DOTNET_ENV = listOf("DOTNET_", "COMPlus_").flatMap { prefix ->
        listOf(
            "${prefix}EnableEventPipe" to "1",
            "${prefix}EventPipeOutputPath" to "$OUTPUT_DIR_WINDOWS\\$DOTNET_OUTPUT",
            // Runtime provider, Loader (0x8) | JIT (0x10) | TieredCompilation (0x400000000), verbose.
            "${prefix}EventPipeConfig" to "Microsoft-Windows-DotNETRuntime:0x400000018:5",
            "${prefix}EventPipeCircularMB" to "64",
            "${prefix}EventPipeOutputStreaming" to "1",
        )
    }.toMap()

    private const val SESSION_FILE = ".gamenative/runtime-capture-session.json"
    private const val MAX_SEARCH_DEPTH = 4
    private const val MISS_CACHE_MS = 24L * 60 * 60 * 1000
    private const val MAX_RECORDER_BYTES = 16L * 1024 * 1024
    internal const val MAX_UPLOAD_BYTES = 8L * 1024 * 1024

    private val fetching = Collections.synchronizedSet(HashSet<String>())

    internal fun recorderUrl(runtimeSha256: String) = "$RECORDER_BASE_URL/$runtimeSha256/$MONO_RECORDER"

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

    /** Where the recorder goes in [dir], or null when a file of that name is already there. */
    internal fun recorderTarget(dir: File): File? =
        File(dir, MONO_RECORDER).takeIf { target -> dir.listFiles()?.none { it.name.equals(MONO_RECORDER, true) } ?: !target.exists() }

    /** The hash in a .sha256 file ("<hex>" or "<hex>  <name>"), or null. */
    internal fun parseSha256File(text: String): String? =
        text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase()?.takeIf { Regex("^[0-9a-f]{64}$").matches(it) }

    /**
     * Called at a game launch with code map capture on. Removes what an earlier launch placed, then
     * returns the runtime switches for this launch (empty when there is nothing to capture). Never
     * waits on the network and never throws.
     */
    @JvmStatic
    fun prepareLaunch(context: Context, container: Container): Map<String, String> {
        return runCatching {
            val pending = cleanUpSession(container)
            val outputDir = File(container.rootDir, OUTPUT_DIR)
            // An output that could not be uploaded yet is kept for the next upload, not overwritten.
            if (pending != null && File(outputDir, pending.optString("output")).isFile) return emptyMap()
            if (!PrefManager.fexCodeMapUploadEnabled) return emptyMap()
            if (ContainerUtils.extractGameSourceFromContainerId(container.id) == GameSource.CUSTOM_GAME) return emptyMap()
            val installDir = container.drives?.let { ContainerUtils.getADrivePath(it) }?.let { File(it) }?.takeIf { it.isDirectory }
                ?: return emptyMap()
            val runtime = findRuntime(installDir) ?: return emptyMap()
            val hashes = FexFileHashes(File(container.rootDir, ".gamenative/runtime-capture-file-hashes.json"))
            val sha256 = hashes.sha256(runtime).also { hashes.save() } ?: return emptyMap()
            val mono = runtime.name.equals(MONO_RUNTIME, true)
            val session = JSONObject().put("kind", if (mono) "mono" else "dotnet").put("sha256", sha256)
                .put("output", if (mono) MONO_OUTPUT else DOTNET_OUTPUT)
            val sessionFile = File(container.rootDir, SESSION_FILE).apply { parentFile?.mkdirs() }
            if (mono) {
                val recorder = cachedRecorder(context, sha256) ?: return emptyMap()
                val target = recorderTarget(exeDir(installDir, container.executablePath, runtime) ?: runtime.parentFile)
                    ?: return emptyMap()
                // Recorded before the copy, so an interrupted launch is still undone next time.
                sessionFile.writeText(session.put("placed", target.absolutePath).toString())
                Files.copy(recorder.toPath(), target.toPath())
            } else {
                sessionFile.writeText(session.toString())
            }
            outputDir.mkdirs()
            File(outputDir, session.getString("output")).delete()
            Timber.tag(TAG).i("Capturing ${session.getString("kind")} runtime methods this launch")
            if (mono) MONO_ENV else DOTNET_ENV
        }.onFailure { Timber.tag(TAG).w(it, "Runtime capture not applied") }.getOrDefault(emptyMap())
    }

    /** Removes the file a launch placed; returns that launch's session, or null when there is none. */
    private fun cleanUpSession(container: Container): JSONObject? {
        val file = File(container.rootDir, SESSION_FILE)
        if (!file.isFile) return null
        val session = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return null.also { file.delete() }
        session.optString("placed").takeIf { it.isNotEmpty() }?.let { File(it).delete() }
        session.remove("placed")
        file.writeText(session.toString())
        return session
    }

    /** The recorder for [sha256] when it is cached; otherwise starts a background fetch and returns null. */
    private fun cachedRecorder(context: Context, sha256: String): File? {
        val dir = File(context.cacheDir, "runtime-recorders").apply { mkdirs() }
        val dll = File(dir, "$sha256.dll")
        if (dll.isFile) return dll
        val miss = File(dir, "$sha256.miss")
        if (miss.isFile && System.currentTimeMillis() - miss.lastModified() in 0 until MISS_CACHE_MS) return null
        if (fetching.add(sha256)) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    fetchRecorder(sha256, dll, miss)
                } finally {
                    fetching.remove(sha256)
                }
            }
        }
        return null
    }

    private fun fetchRecorder(sha256: String, dll: File, miss: File) {
        val tmp = File(dll.parentFile, "${dll.name}.tmp")
        try {
            val client = GameNativeApi.httpClient
            val expected = client.newCall(Request.Builder().url("${recorderUrl(sha256)}.sha256").build()).execute().use { r ->
                if (r.code == 404) miss.writeText("")
                if (!r.isSuccessful) return
                parseSha256File(r.body?.string().orEmpty())
            } ?: return
            client.newCall(Request.Builder().url(recorderUrl(sha256)).build()).execute().use { r ->
                if (r.code == 404) miss.writeText("")
                val body = r.body
                if (!r.isSuccessful || body == null || body.contentLength() > MAX_RECORDER_BYTES) return
                body.byteStream().use { input -> FileOutputStream(tmp).use { input.copyTo(it) } }
            }
            if (tmp.length() <= MAX_RECORDER_BYTES && sha256Of(tmp) == expected && tmp.renameTo(dll)) {
                Timber.tag(TAG).i("Recorder for runtime $sha256 cached")
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w("Recorder for runtime $sha256 not fetched: ${e.message}")
        } finally {
            tmp.delete()
        }
    }

    /**
     * Called after the session, once the environment is down: removes the placed recorder, then
     * uploads the session's output gzipped. The output is deleted once uploaded or when over
     * [MAX_UPLOAD_BYTES]; after another failure it waits for the next session.
     */
    fun afterSession(context: Context, container: Container, containerId: String, sessionLengthSec: Int?) {
        val session = cleanUpSession(container) ?: return
        val sessionFile = File(container.rootDir, SESSION_FILE)
        val output = File(File(container.rootDir, OUTPUT_DIR), session.optString("output"))
        val source = ContainerUtils.extractGameSourceFromContainerId(containerId)
        if (!output.isFile || output.length() == 0L || source == GameSource.CUSTOM_GAME || !PrefManager.fexCodeMapUploadEnabled) {
            output.delete()
            sessionFile.delete()
            return
        }
        val gz = File.createTempFile("runtime-capture-", ".gz", context.cacheDir)
        try {
            FileInputStream(output).use { input -> GZIPOutputStream(FileOutputStream(gz)).use { input.copyTo(it) } }
            if (gz.length() > MAX_UPLOAD_BYTES) {
                Timber.tag(TAG).w("Runtime capture dropped: ${gz.length()} B after gzip")
            } else {
                val meta = JSONObject()
                    .put("store", source.name)
                    .put("gameId", runCatching { ContainerUtils.extractGameIdFromContainerId(containerId) }.getOrDefault(0))
                    .put("runtimeKind", session.optString("kind"))
                    .put("runtimeSha256", session.optString("sha256"))
                    .put("size", output.length())
                    .put("sessionLengthSec", sessionLengthSec ?: JSONObject.NULL)
                    .put("appVersion", BuildConfig.VERSION_NAME)
                val result = upload(meta, gz)
                if (result !is ApiResult.Success) {
                    Timber.tag(TAG).w("Runtime capture not uploaded: $result")
                    return
                }
                Timber.tag(TAG).i("Uploaded runtime capture (${gz.length()} B)")
            }
            output.delete()
            sessionFile.delete()
        } finally {
            gz.delete()
        }
    }

    /** POST /api/runtime-capture: multipart "meta" (JSON) and "output" (gzip). */
    private fun upload(meta: JSONObject, gz: File): ApiResult<Unit> {
        val metaString = meta.toString()
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("meta", null, metaString.toRequestBody("application/json".toMediaType()))
            .addFormDataPart("output", "output.gz", gz.asRequestBody("application/gzip".toMediaType()))
            .build()
        val integrityToken = runBlocking(Dispatchers.IO) { PlayIntegrity.requestToken(metaString.toByteArray()) }
        val builder = Request.Builder().url("${GameNativeApi.BASE_URL}/api/runtime-capture").post(body)
        if (integrityToken != null) builder.header("X-Integrity-Token", integrityToken)
        runBlocking(Dispatchers.IO) { AccountApi.currentAccessTokenOrNull() }?.let { builder.header("Authorization", "Bearer $it") }
        return GameNativeApi.executeRequest(builder.build()) { }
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
