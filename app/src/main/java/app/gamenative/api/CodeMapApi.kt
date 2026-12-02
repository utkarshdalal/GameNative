package app.gamenative.api

import app.gamenative.utils.PlayIntegrity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Uploads one gzipped FEX code map with its metadata to POST /api/code-maps. */
object CodeMapApi {

    // indirectBranches is only sent by a server that accepts indirect branch records. extensions is only
    // sent by a server that accepts extension records: the kinds it takes as a mask (bit kind - 1).
    // captureOptions: extra FEX options (name -> value) for the next captures; null when not sent.
    // fullCapture: the server asks for one session of this game without code caches, so all its code is recorded.
    data class CodeMapResponse(
        val id: Long?,
        val key: String,
        val indirectBranches: Int? = null,
        val extensions: Int? = null,
        val captureOptions: Map<String, String>? = null,
        val fullCapture: Boolean = false,
    )

    fun upload(meta: JSONObject, gzMap: File): ApiResult<CodeMapResponse> {
        val metaString = meta.toString()
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("meta", null, metaString.toRequestBody("application/json".toMediaType()))
            .addFormDataPart("map", "map.bin.gz", gzMap.asRequestBody("application/gzip".toMediaType()))
            .build()

        val integrityToken = runBlocking(Dispatchers.IO) { PlayIntegrity.requestToken(metaString.toByteArray()) }

        val builder = Request.Builder()
            .url("${GameNativeApi.BASE_URL}/api/code-maps")
            .post(body)
        if (integrityToken != null) {
            builder.header("X-Integrity-Token", integrityToken)
        }
        runBlocking(Dispatchers.IO) { AccountApi.currentAccessTokenOrNull() }?.let {
            builder.header("Authorization", "Bearer $it")
        }

        return GameNativeApi.executeRequest(builder.build()) { responseBody ->
            val json = JSONObject(responseBody)
            CodeMapResponse(
                id = if (json.isNull("id")) null else json.optLong("id"),
                key = json.optString("key"),
                indirectBranches = if (json.has("indirectBranches") && !json.isNull("indirectBranches")) json.optInt("indirectBranches") else null,
                extensions = extensionsOf(json),
                captureOptions = captureOptionsOf(json),
                fullCapture = fullCaptureOf(json),
            )
        }
    }

    /** Whether the reply asks for one session without code caches: only a boolean true does. */
    internal fun fullCaptureOf(json: JSONObject): Boolean = json.opt("fullCapture") == true

    /** The reply's captureOptions object as name -> value strings; null when not sent or not an object. */
    internal fun captureOptionsOf(json: JSONObject): Map<String, String>? {
        val value = json.optJSONObject("captureOptions") ?: return null
        val options = LinkedHashMap<String, String>()
        for (name in value.keys()) {
            when (val v = value.opt(name)) {
                is String -> options[name] = v
                is Number, is Boolean -> options[name] = v.toString()
            }
        }
        return options
    }

    /** The accepted extension kinds as a mask; a list of kind numbers is also read. Null when not sent. */
    internal fun extensionsOf(json: JSONObject): Int? {
        if (!json.has("extensions") || json.isNull("extensions")) return null
        val value = json.opt("extensions")
        if (value is JSONArray) {
            var mask = 0
            for (i in 0 until value.length()) {
                val kind = value.optInt(i, 0)
                if (kind in 1..31) mask = mask or (1 shl (kind - 1))
            }
            return mask
        }
        return (value as? Number)?.toInt()?.takeIf { it >= 0 }
    }
}
