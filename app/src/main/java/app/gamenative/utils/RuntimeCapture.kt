package app.gamenative.utils

import android.content.Context
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.api.AccountApi
import app.gamenative.api.ApiResult
import app.gamenative.api.GameNativeApi
import app.gamenative.data.GameSource
import com.winlator.container.Container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * Runtime capture recipes: improves precompiled code coverage for games that generate code at run
 * time. When code map capture is on for a launch, the app looks for a known managed runtime file in
 * the game's install directory and asks the server for a recipe for its SHA-256. Without a recipe
 * nothing happens. A recipe is applied to that launch only and undone after it; its outputs (lists
 * of the methods the runtime compiled) are uploaded after the session.
 *
 * Recipe (GET /api/runtime-capture/recipe?sha256=<hex>, 200 with JSON; any other reply = none):
 * {
 *   "id": string,
 *   "files": [{"name": bare file name, "url": https URL, "sha256": hex, "placeNextTo": "exe" | "runtime"}],
 *   "env": {NAME: VALUE},
 *   "outputs": [{"path": Windows path inside the prefix, may contain %GAMEID%, "kind": string}]
 * }
 * Env names must match [ENV_NAME]; values (which may also contain %GAMEID%) are short printable ASCII.
 * Output paths must lie under C:\users\ in the prefix.
 */
object RuntimeCapture {

    private const val TAG = "RuntimeCapture"
    private const val SESSION_FILE = ".gamenative/runtime-capture-session.json"
    private const val RECIPE_CACHE_FILE = "runtime-capture/recipes.json"
    private const val FILE_CACHE_DIR = "runtime-capture/files"
    private const val RECIPE_CACHE_MS = 24L * 60 * 60 * 1000
    private const val GAME_ID = "%GAMEID%"

    internal val RUNTIME_NAMES = listOf("mono-2.0-bdwgc.dll", "coreclr.dll")
    private const val MAX_SEARCH_DEPTH = 4
    private const val MAX_RUNTIMES = 4

    internal val ENV_NAME = Regex("^(MONO_|DOTNET_|COMPlus_)[A-Z0-9_]+$")
    private const val MAX_ENV = 16
    private const val MAX_ENV_NAME = 64
    private const val MAX_ENV_VALUE = 260
    private const val MAX_FILES = 8
    private const val MAX_OUTPUTS = 8
    private const val MAX_DOWNLOAD_BYTES = 32L * 1024 * 1024
    internal const val MAX_UPLOAD_BYTES = 8L * 1024 * 1024
    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val ID = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val KIND = Regex("^[A-Za-z0-9._-]{1,32}$")
    private val FILE_NAME = Regex("^[A-Za-z0-9._-]{1,64}$")

    private val client by lazy {
        GameNativeApi.httpClient.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
    }

    data class RecipeFile(val name: String, val url: String, val sha256: String, val placeNextTo: String)
    data class Output(val path: String, val kind: String)
    data class Recipe(val id: String, val files: List<RecipeFile>, val env: Map<String, String>, val outputs: List<Output>)

    internal fun isEnvAllowed(name: String, value: String): Boolean =
        name.length <= MAX_ENV_NAME && ENV_NAME.matches(name) &&
            value.length in 1..MAX_ENV_VALUE && value.all { it.code in 0x20..0x7e }

    internal fun filterEnv(env: Map<String, String>): Map<String, String> =
        env.filter { (name, value) -> isEnvAllowed(name, value) }.entries.take(MAX_ENV).associate { it.key to it.value }

    /** The recipe in [json], or null when any part of it is malformed. Env entries outside the allowlist are dropped. */
    internal fun parseRecipe(json: String): Recipe? {
        return runCatching {
            val o = JSONObject(json)
            val id = o.getString("id").takeIf { ID.matches(it) } ?: return null
            val files = o.optJSONArray("files") ?: JSONArray()
            val outputs = o.optJSONArray("outputs") ?: JSONArray()
            if (files.length() > MAX_FILES || outputs.length() > MAX_OUTPUTS) return null
            val recipeFiles = (0 until files.length()).map { i ->
                val f = files.getJSONObject(i)
                val name = f.getString("name")
                val url = f.getString("url")
                val sha256 = f.getString("sha256").lowercase()
                val place = f.getString("placeNextTo")
                if (!FILE_NAME.matches(name) || name.all { it == '.' }) return null
                if (url.toHttpUrlOrNull()?.isHttps != true || !SHA256.matches(sha256)) return null
                if (place != "exe" && place != "runtime") return null
                RecipeFile(name, url, sha256, place)
            }
            if (recipeFiles.map { it.name.lowercase() to it.placeNextTo }.toSet().size != recipeFiles.size) return null
            val envJson = o.optJSONObject("env") ?: JSONObject()
            val env = filterEnv(envJson.keys().asSequence().associateWith { envJson.optString(it) })
            val recipeOutputs = (0 until outputs.length()).map { i ->
                val out = outputs.getJSONObject(i)
                val kind = out.getString("kind").takeIf { KIND.matches(it) } ?: return null
                Output(out.getString("path"), kind)
            }
            if (recipeOutputs.isEmpty()) return null
            Recipe(id, recipeFiles, env, recipeOutputs)
        }.getOrNull()
    }

    /**
     * Host file for a recipe output: [path] with %GAMEID% replaced, an absolute Windows path under
     * C:\users\ in the prefix. Null for anything else, including a path with "." or ".." segments,
     * so an output never names a game or system file.
     */
    internal fun outputFile(containerRoot: File, path: String, gameId: String): File? {
        val p = path.replace(GAME_ID, gameId).replace('/', '\\')
        if (!p.startsWith("C:\\users\\", ignoreCase = true)) return null
        val parts = p.substring(3).split('\\')
        if (parts.size < 3 || parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return FileUtils.resolveCaseInsensitive(File(containerRoot, ".wine/drive_c"), parts.joinToString("/"))
    }

    /**
     * Where each recipe file goes: next to the game's executable or next to the runtime file. Null
     * when any target already exists, so a game file is never overwritten.
     */
    internal fun placements(recipe: Recipe, exeDir: File?, runtimeDir: File): List<Pair<RecipeFile, File>>? {
        val out = recipe.files.map { f ->
            val dir = if (f.placeNextTo == "exe") exeDir ?: return null else runtimeDir
            f to File(dir, f.name)
        }
        if (out.any { (_, target) -> target.exists() || target.parentFile?.listFiles()?.any { it.name.equals(target.name, true) } == true }) return null
        return out
    }

    /** Known runtime files under [installDir], case-insensitive, at most [MAX_SEARCH_DEPTH] levels down. */
    internal fun findRuntimes(installDir: File): List<File> =
        installDir.walkTopDown().maxDepth(MAX_SEARCH_DEPTH)
            .filter { f -> f.isFile && RUNTIME_NAMES.any { it.equals(f.name, ignoreCase = true) } }
            .take(MAX_RUNTIMES).toList()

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

    private fun gameIdOf(container: Container): String =
        runCatching { ContainerUtils.extractGameIdFromContainerId(container.id).toString() }.getOrDefault("0")

    /**
     * Called at a game launch with code map capture on. Undoes a previous session that did not finish,
     * then applies the first recipe the server has for a runtime file of the game. Returns the
     * environment variables to add (empty when there is no recipe); never throws.
     */
    @JvmStatic
    fun prepareLaunch(context: Context, container: Container): Map<String, String> {
        return runCatching {
            cleanUpSession(container)
            if (!PrefManager.fexCodeMapUploadEnabled) return emptyMap()
            if (ContainerUtils.extractGameSourceFromContainerId(container.id) == GameSource.CUSTOM_GAME) return emptyMap()
            val installDir = container.drives?.let { ContainerUtils.getADrivePath(it) }?.let { File(it) }?.takeIf { it.isDirectory }
                ?: return emptyMap()
            val hashes = FexFileHashes(File(container.rootDir, ".gamenative/runtime-capture-file-hashes.json"))
            val gameId = gameIdOf(container)
            try {
                for (runtime in findRuntimes(installDir)) {
                    val sha256 = hashes.sha256(runtime) ?: continue
                    val recipe = recipeFor(context, sha256) ?: continue
                    return applyRecipe(context, container, recipe, sha256, installDir, runtime, gameId) ?: continue
                }
            } finally {
                hashes.save()
            }
            emptyMap<String, String>()
        }.onFailure { Timber.tag(TAG).w(it, "Runtime capture not applied") }.getOrDefault(emptyMap())
    }

    private fun applyRecipe(
        context: Context, container: Container, recipe: Recipe, runtimeSha256: String, installDir: File, runtime: File, gameId: String,
    ): Map<String, String>? {
        val runtimeDir = runtime.parentFile ?: return null
        val targets = placements(recipe, exeDir(installDir, container.executablePath, runtime), runtimeDir)
        if (targets == null) {
            Timber.tag(TAG).i("Recipe ${recipe.id} skipped: a file it places already exists")
            return null
        }
        val outputs = recipe.outputs.map { it to (outputFile(container.rootDir, it.path, gameId) ?: return null) }
        val sources = targets.map { (f, _) -> download(context, f) ?: return null }
        val placed = JSONArray()
        val session = JSONObject().put("recipeId", recipe.id).put("runtimeSha256", runtimeSha256).put("placed", placed)
            .put("outputs", JSONArray().apply { outputs.forEach { (o, _) -> put(JSONObject().put("path", o.path).put("kind", o.kind)) } })
        val sessionFile = File(container.rootDir, SESSION_FILE).apply { parentFile?.mkdirs() }
        for ((i, target) in targets.withIndex()) {
            val dest = target.second
            // Recorded before the copy, so an interrupted launch is still undone next time.
            placed.put(dest.absolutePath)
            sessionFile.writeText(session.toString())
            try {
                Files.copy(sources[i].toPath(), dest.toPath())
            } catch (e: Exception) {
                placed.remove(placed.length() - 1)
                sessionFile.writeText(session.toString())
                Timber.tag(TAG).w(e, "Recipe ${recipe.id}: could not place ${dest.name}")
                cleanUpSession(container)
                return null
            }
        }
        sessionFile.writeText(session.toString())
        outputs.forEach { (_, file) -> if (file.isFile) file.delete() }
        Timber.tag(TAG).i("Recipe ${recipe.id} applied: ${targets.size} files, ${recipe.env.size} variables")
        return recipe.env.mapValues { it.value.replace(GAME_ID, gameId) }
    }

    /** Removes the files a launch placed; returns the session it read, or null when there was none. */
    private fun cleanUpSession(container: Container): JSONObject? {
        val file = File(container.rootDir, SESSION_FILE)
        if (!file.isFile) return null
        val session = runCatching { JSONObject(file.readText()) }.getOrNull()
        val placed = session?.optJSONArray("placed") ?: JSONArray()
        for (i in 0 until placed.length()) {
            runCatching { File(placed.getString(i)).delete() }
        }
        file.delete()
        return session
    }

    private fun recipeCache(context: Context) = File(context.cacheDir, RECIPE_CACHE_FILE)

    /** The recipe for a runtime file; a reply (recipe or none) is kept for a day, a network error is not. */
    private fun recipeFor(context: Context, sha256: String): Recipe? {
        val cacheFile = recipeCache(context)
        val cache = runCatching { JSONObject(cacheFile.readText()) }.getOrElse { JSONObject() }
        val now = System.currentTimeMillis()
        cache.optJSONObject(sha256)?.takeIf { now - it.optLong("at") in 0 until RECIPE_CACHE_MS }?.let { entry ->
            return entry.optString("recipe").takeIf { it.isNotEmpty() }?.let(::parseRecipe)
        }
        val request = Request.Builder().url("${GameNativeApi.BASE_URL}/api/runtime-capture/recipe?sha256=$sha256").get()
        runBlocking(Dispatchers.IO) { AccountApi.currentAccessTokenOrNull() }?.let { request.header("Authorization", "Bearer $it") }
        val body: String? = try {
            client.newCall(request.build()).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else ""
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w("Recipe lookup failed: ${e.message}")
            return null
        }
        val recipe = body?.takeIf { it.isNotEmpty() }?.let(::parseRecipe)
        runCatching {
            cache.keys().asSequence().toList().forEach { key ->
                if (now - (cache.optJSONObject(key)?.optLong("at") ?: 0L) !in 0 until RECIPE_CACHE_MS) cache.remove(key)
            }
            cache.put(sha256, JSONObject().put("at", now).put("recipe", if (recipe != null) body else ""))
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(cache.toString())
        }
        return recipe
    }

    /** The recipe file from the app cache, downloaded and checked against its SHA-256 when missing. */
    private fun download(context: Context, file: RecipeFile): File? {
        val dir = File(context.cacheDir, FILE_CACHE_DIR).apply { mkdirs() }
        val cached = File(dir, file.sha256)
        if (cached.isFile && sha256Of(cached) == file.sha256) return cached
        val tmp = File(dir, "${file.sha256}.tmp")
        try {
            client.newCall(Request.Builder().url(file.url).get().build()).execute().use { response ->
                val body = response.body ?: return null
                if (!response.isSuccessful || body.contentLength() > MAX_DOWNLOAD_BYTES) return null
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_DOWNLOAD_BYTES) return null
                            output.write(buffer, 0, n)
                        }
                    }
                }
            }
            if (sha256Of(tmp) != file.sha256 || !tmp.renameTo(cached)) return null
            return cached
        } catch (e: Exception) {
            Timber.tag(TAG).w("Recipe file ${file.name} not downloaded: ${e.message}")
            return null
        } finally {
            tmp.delete()
        }
    }

    /**
     * Called after the session, once the environment is down: removes the files the launch placed,
     * then uploads each non-empty output gzipped (at most [MAX_UPLOAD_BYTES]) and deletes it.
     */
    fun afterSession(context: Context, container: Container, containerId: String, sessionLengthSec: Int?) {
        val session = cleanUpSession(container) ?: return
        val outputs = session.optJSONArray("outputs") ?: return
        val gameId = runCatching { ContainerUtils.extractGameIdFromContainerId(containerId).toString() }.getOrDefault("0")
        val source = ContainerUtils.extractGameSourceFromContainerId(containerId)
        for (i in 0 until outputs.length()) {
            val output = outputs.optJSONObject(i) ?: continue
            val file = outputFile(container.rootDir, output.optString("path"), gameId) ?: continue
            if (!file.isFile) continue
            var gz: File? = null
            try {
                if (file.length() == 0L || !PrefManager.fexCodeMapUploadEnabled || source == GameSource.CUSTOM_GAME) continue
                gz = File.createTempFile("runtime-capture-", ".gz", context.cacheDir)
                gzip(file, gz)
                if (gz.length() > MAX_UPLOAD_BYTES) {
                    Timber.tag(TAG).w("Output ${output.optString("kind")} dropped: ${gz.length()} B after gzip")
                    continue
                }
                val meta = JSONObject()
                    .put("store", source.name)
                    .put("gameId", gameId)
                    .put("runtimeSha256", session.optString("runtimeSha256"))
                    .put("recipeId", session.optString("recipeId"))
                    .put("kind", output.optString("kind"))
                    .put("size", file.length())
                    .put("sessionLengthSec", sessionLengthSec ?: JSONObject.NULL)
                    .put("appVersion", BuildConfig.VERSION_NAME)
                when (val result = upload(meta, gz)) {
                    is ApiResult.Success -> Timber.tag(TAG).i("Uploaded output ${output.optString("kind")} (${gz.length()} B)")
                    is ApiResult.HttpError -> Timber.tag(TAG).w("Output rejected: HTTP ${result.code}")
                    is ApiResult.NetworkError -> Timber.tag(TAG).w("Output not uploaded: ${result.exception.message}")
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Output ${output.optString("kind")} failed")
            } finally {
                gz?.delete()
                file.delete()
            }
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

    private fun gzip(source: File, target: File) {
        FileInputStream(source).use { input -> GZIPOutputStream(FileOutputStream(target)).use { input.copyTo(it, 64 * 1024) } }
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
