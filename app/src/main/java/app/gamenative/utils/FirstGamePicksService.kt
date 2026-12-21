package app.gamenative.utils

import app.gamenative.api.ApiResult
import app.gamenative.api.GameNativeApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/** Fetches the games the server reports as working well on this device, for the first-run screen. */
object FirstGamePicksService {

    data class Game(val name: String, val tier: String?)

    data class FreeGame(
        val appId: Int,
        val name: String,
        val kind: String,
        val sizeBytes: Long?,
        val tier: String?,
    )

    data class Picks(
        val source: String,
        val maxSizeBytes: Long?,
        val games: List<Game>,
        val free: List<FreeGame>,
    )

    /** Returns null on any network or parse failure. */
    suspend fun fetch(gpuName: String, deviceModel: String, modernBuild: Boolean): Picks? = withContext(Dispatchers.IO) {
        val url = "${GameNativeApi.BASE_URL}/api/first-game-picks".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("gpuName", gpuName)
            ?.addQueryParameter("deviceModel", deviceModel)
            ?.addQueryParameter("modernBuild", modernBuild.toString())
            ?.build()
            ?.toString()
            ?: return@withContext null

        val result = try {
            GameNativeApi.executeRequest(GameNativeApi.buildGetRequest(url)) { body -> parse(JSONObject(body)) }
        } catch (e: Exception) {
            Timber.tag("FirstGamePicks").w(e, "Request failed")
            return@withContext null
        }
        when (result) {
            is ApiResult.Success -> result.data
            is ApiResult.HttpError -> {
                Timber.tag("FirstGamePicks").w("HTTP ${result.code}: ${result.message}")
                null
            }
            is ApiResult.NetworkError -> {
                Timber.tag("FirstGamePicks").w(result.exception, "Network error")
                null
            }
        }
    }

    internal fun parse(json: JSONObject): Picks {
        val games = json.optJSONArray("games").objects().mapNotNull { o ->
            val name = o.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Game(name = name, tier = o.optStringOrNull("tier"))
        }
        val free = json.optJSONArray("free").objects().mapNotNull { o ->
            val appId = o.optInt("appId", 0).takeIf { it > 0 } ?: return@mapNotNull null
            FreeGame(
                appId = appId,
                name = o.optString("name"),
                kind = o.optStringOrNull("kind") ?: "free",
                sizeBytes = if (o.isNull("sizeBytes")) null else o.optLong("sizeBytes", 0L).takeIf { it > 0L },
                tier = o.optStringOrNull("tier"),
            )
        }
        return Picks(
            source = json.optStringOrNull("source") ?: "none",
            maxSizeBytes = if (json.isNull("maxSizeBytes")) null else json.optLong("maxSizeBytes", 0L).takeIf { it > 0L },
            games = games,
            free = free,
        )
    }

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optJSONObject(it) }
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
}
