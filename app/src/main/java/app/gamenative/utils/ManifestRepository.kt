package app.gamenative.utils

import android.content.Context
import app.gamenative.BuildConfig
import app.gamenative.NetworkMonitor
import app.gamenative.PrefManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Request
import timber.log.Timber

object ManifestRepository {
    private const val ONE_DAY_MS = 24 * 60 * 60 * 1000L
    private const val ONE_HOUR_MS = 60 * 60 * 1000L
    private const val MANIFEST_URL = "https://raw.githubusercontent.com/utkarshdalal/GameNative/refs/heads/master/manifest.json"
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun loadManifest(context: Context): ManifestData {
        if (BuildConfig.DEBUG) {
            readLocalManifest(context)?.let {
                Timber.i("ManifestRepository: using local debug manifest")
                return it
            }
        }

        val cachedJson = PrefManager.componentManifestJson
        val cachedManifest = parseManifest(cachedJson) ?: ManifestData.empty()
        val lastFetchedAt = PrefManager.componentManifestFetchedAt
        val isStale = System.currentTimeMillis() - lastFetchedAt >= ONE_DAY_MS

        if (cachedJson.isNotEmpty() && !isStale) {
            return cachedManifest
        }
        if (!NetworkMonitor.hasInternet.value) {
            return cachedManifest
        }

        val fetched = fetchManifestJson()
        if (fetched != null) {
            val parsed = parseManifest(fetched)
            if (parsed != null) {
                val now = System.currentTimeMillis()
                PrefManager.componentManifestJson = fetched
                PrefManager.componentManifestFetchedAt = now
                return parsed
            }
        }

        return cachedManifest
    }

    @Volatile
    internal var lastForcedFetchAt = 0L

    /** The manifest copy, fetched again (at most once an hour) when [lists] finds a needed build missing from it. */
    suspend fun loadManifestListing(context: Context, lists: (ManifestData) -> Boolean): ManifestData {
        val cached = loadManifest(context)
        if (BuildConfig.DEBUG && readLocalManifest(context) != null) return cached
        return refreshIfMissing(
            cached, lists, System.currentTimeMillis(), PrefManager.componentManifestFetchedAt, NetworkMonitor.hasInternet.value,
            fetch = { fetchManifestJson() },
            store = { json, at ->
                PrefManager.componentManifestJson = json
                PrefManager.componentManifestFetchedAt = at
            },
        )
    }

    internal suspend fun refreshIfMissing(
        cached: ManifestData,
        lists: (ManifestData) -> Boolean,
        now: Long,
        fetchedAt: Long,
        online: Boolean,
        fetch: suspend () -> String?,
        store: (String, Long) -> Unit,
    ): ManifestData {
        if (!online || lists(cached)) return cached
        if (now - maxOf(fetchedAt, lastForcedFetchAt) in 0 until ONE_HOUR_MS) return cached
        lastForcedFetchAt = now
        val json = fetch() ?: return cached
        val parsed = parseManifest(json) ?: return cached
        store(json, now)
        return parsed
    }

    private suspend fun fetchManifestJson(): String? = withContext(Dispatchers.IO) {
    try {
        val request = Request.Builder().url(MANIFEST_URL).build()
        Net.http.newCall(request).execute().use { response ->
            response.takeIf { it.isSuccessful }?.body?.string()
        }
    } catch (e: Exception) {
        Timber.e(e, "ManifestRepository: fetch failed")
        null
    }
}

    private fun readLocalManifest(context: Context): ManifestData? = try {
        context.assets.open("manifest.json").bufferedReader().use { parseManifest(it.readText()) }
    } catch (e: Exception) {
        null
    }

    fun parseManifest(jsonString: String?): ManifestData? {
        if (jsonString.isNullOrBlank()) return null
        return try {
            json.decodeFromString<ManifestData>(jsonString)
        } catch (e: Exception) {
            Timber.e(e, "ManifestRepository: parse failed")
            null
        }
    }
}
