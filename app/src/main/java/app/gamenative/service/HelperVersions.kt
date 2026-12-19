package app.gamenative.service

import app.gamenative.utils.SteamUtils
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import timber.log.Timber

/**
 * The helper builds the download server offers. A launcher update on the publisher's side needs a
 * new helper the same day; the server names it, so installed apps get it without an app update.
 * Read only when a game that needs the helper starts. The build compiled into the app is the floor.
 */
object HelperVersions {
    const val FILE = "helper-versions.json"
    private val hosts = listOf(
        "https://downloads.gamenative.app",
        "https://pub-9fcd5294bd0d4b85a9d73615bf98f3b5.r2.dev",
    )
    private val versionForm = Regex("""(\d{8})(?:\.(\d+))?""")
    private val hashForm = Regex("[0-9a-f]{64}")

    data class Release(val version: String, val sha256: String?)

    /** [release] is null when the server offers nothing newer than the compiled build that this app may run. */
    data class Entry(val release: Release?, val settings: Map<String, String>)

    private val nothing = Entry(null, emptyMap())

    /** Versions are a date with an optional same-day build number: 20261122 < 20261122.1 < 20261122.10. */
    fun order(version: String): Pair<Long, Long>? =
        versionForm.matchEntire(version)?.let { it.groupValues[1].toLong() to (it.groupValues[2].toLongOrNull() ?: 0L) }

    fun compare(a: Pair<Long, Long>, b: Pair<Long, Long>): Int = compareValuesBy(a, b, { it.first }, { it.second })

    /** The newest offered build that this app version may run and that is newer than [compiled]. */
    internal fun parse(json: String, helper: String, appVersionCode: Int, compiled: String): Entry = runCatching {
        val entry = Json.parseToJsonElement(json).jsonObject[helper] as? JsonObject ?: return nothing
        val floor = checkNotNull(order(compiled))
        val release = entry["releases"]?.jsonArray.orEmpty().mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val version = item["version"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val sha256 = item["sha256"]?.jsonPrimitive?.content?.lowercase() ?: return@mapNotNull null
            val minApp = item["minApp"]?.let { it.jsonPrimitive.intOrNull?.takeIf { code -> code >= 0 } ?: return@mapNotNull null } ?: 0
            val rank = order(version) ?: return@mapNotNull null
            if (!hashForm.matches(sha256) || minApp > appVersionCode || compare(rank, floor) <= 0) return@mapNotNull null
            Release(version, sha256) to rank
        }.maxWithOrNull { a, b -> compare(a.second, b.second) }?.first
        val settings = entry.filterValues { it is JsonPrimitive && it !is JsonNull }
            .mapValues { it.value.jsonPrimitive.content }
        Entry(release, settings)
    }.getOrElse {
        Timber.w(it, "Helper versions: unreadable entry for %s", helper)
        nothing
    }

    /** The last answer the server gave, kept for starts without a connection. */
    fun read(filesDir: File, helper: String, appVersionCode: Int, compiled: String): Entry {
        val file = File(filesDir, FILE)
        return if (file.isFile) parse(runCatching { file.readText() }.getOrDefault(""), helper, appVersionCode, compiled) else nothing
    }

    @Volatile private var asked: Pair<File, Long>? = null

    /** Asks the server briefly. An answer is kept for ten minutes, a failure for two; a failure keeps the last answer. */
    suspend fun refresh(filesDir: File) = withContext(Dispatchers.IO) {
        if (asked?.let { it.first == filesDir && System.nanoTime() < it.second } == true) return@withContext
        val http = SteamUtils.http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
        for (host in hosts) {
            try {
                val text = http.newCall(Request.Builder().url("$host/$FILE").build()).execute().use { response ->
                    check(response.isSuccessful) { "HTTP ${response.code}" }
                    response.body?.string().orEmpty()
                }
                check(text.length < 65536 && Json.parseToJsonElement(text) is JsonObject) { "not a version list" }
                val part = File(filesDir, "$FILE.part")
                part.writeText(text)
                if (!part.renameTo(File(filesDir, FILE))) part.delete()
                asked = filesDir to System.nanoTime() + TimeUnit.MINUTES.toNanos(10)
                return@withContext
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w("Helper versions: no answer from %s (%s)", host, e.toString())
            }
        }
        asked = filesDir to System.nanoTime() + TimeUnit.MINUTES.toNanos(2)
    }

    /** [archive] when it matches [sha256]; a file that does not match is deleted. */
    fun checked(archive: File, sha256: String?): File {
        if (sha256 != null && sha256(archive) != sha256) {
            archive.delete()
            error("${archive.name} does not match its published hash")
        }
        return archive
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
