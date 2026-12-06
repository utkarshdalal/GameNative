package app.gamenative.api

import app.gamenative.utils.PlayIntegrity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

/**
 * Code page lookup (POST /api/code-pages/lookup, JSON) and upload (POST /api/code-pages, multipart
 * `meta` + gzip `pages`). Errors are returned, not logged, so the caller logs each one once.
 */
object CodePageApi {

    fun lookup(body: JSONObject): ApiResult<JSONObject> {
        val request = runBlocking(Dispatchers.IO) {
            GameNativeApi.buildPostRequest("${GameNativeApi.BASE_URL}/api/code-pages/lookup", body)
        }
        return execute(request) { JSONObject(it) }
    }

    fun upload(meta: JSONObject, gzPages: File): ApiResult<JSONObject> {
        val metaString = meta.toString()
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("meta", null, metaString.toRequestBody("application/json".toMediaType()))
            .addFormDataPart("pages", "pages.bin.gz", gzPages.asRequestBody("application/gzip".toMediaType()))
            .build()

        val integrityToken = runBlocking(Dispatchers.IO) { PlayIntegrity.requestToken(metaString.toByteArray()) }

        val builder = Request.Builder()
            .url("${GameNativeApi.BASE_URL}/api/code-pages")
            .post(body)
        if (integrityToken != null) {
            builder.header("X-Integrity-Token", integrityToken)
        }
        runBlocking(Dispatchers.IO) { AccountApi.currentAccessTokenOrNull() }?.let {
            builder.header("Authorization", "Bearer $it")
        }
        return execute(builder.build()) { JSONObject(it) }
    }

    private inline fun <T> execute(request: Request, parse: (String) -> T): ApiResult<T> = try {
        GameNativeApi.httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val result: ApiResult<T> = if (response.isSuccessful) {
                ApiResult.Success(parse(text))
            } else {
                ApiResult.HttpError(response.code, text.take(200))
            }
            result
        }
    } catch (e: Exception) {
        ApiResult.NetworkError(e)
    }
}
