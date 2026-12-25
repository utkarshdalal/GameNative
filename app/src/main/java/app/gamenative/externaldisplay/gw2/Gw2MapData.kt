package app.gamenative.externaldisplay.gw2

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** A map as the official GW2 API describes it, plus its points of interest. */
data class Gw2MapInfo(
    val id: Int,
    val name: String,
    val continentId: Int,
    val floor: Int,
    val maxZoom: Int,
    val minZoom: Int,
    /** Continent-coordinate rectangle the map covers: left, top, right, bottom. */
    val rect: FloatArray,
    /** The same area in the map's own coordinates (inches): x0, y0, x1, y1, with y pointing up. */
    val mapRect: FloatArray?,
    val points: List<Gw2MapPoint>,
)

enum class Gw2PointType { WAYPOINT, LANDMARK, VISTA, HEART, HERO_POINT, SECTOR }

/** A point on the map. Sectors (named areas) also carry their outline as x,y pairs. */
data class Gw2MapPoint(
    val x: Float,
    val y: Float,
    val type: Gw2PointType,
    val name: String,
    val bounds: FloatArray? = null,
)

/**
 * Loads map info from api.guildwars2.com and map tiles from tiles.guildwars2.com,
 * keeping both in memory and tiles on disk. Everything network-bound runs on a
 * background pool; results arrive on the main thread.
 */
class Gw2MapData(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "gw2pad-map").apply { isDaemon = true } }
    private val diskDir = File(context.cacheDir, "gw2pad_tiles").apply { mkdirs() }

    private val maps = ConcurrentHashMap<Int, Gw2MapInfo>()
    private val mapsLoading = ConcurrentHashMap.newKeySet<Int>()
    private val continentZoom = ConcurrentHashMap<Int, Pair<Int, Int>>()

    private val tiles = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val tilesLoading = ConcurrentHashMap.newKeySet<String>()
    private val tileFailedAt = ConcurrentHashMap<String, Long>()

    /** Called on the main thread whenever a map or a tile finishes loading. */
    var onChanged: (() -> Unit)? = null

    fun shutdown() {
        pool.shutdownNow()
        tiles.evictAll()
    }

    fun mapInfo(id: Int): Gw2MapInfo? {
        maps[id]?.let { return it }
        if (pool.isShutdown) return null
        if (mapsLoading.add(id)) {
            pool.execute {
                try {
                    maps[id] = fetchMap(id)
                } catch (e: Exception) {
                    Timber.w(e, "GW2 pad: map %d info failed", id)
                } finally {
                    mapsLoading.remove(id)
                }
                main.post { onChanged?.invoke() }
            }
        }
        return null
    }

    private fun fetchMap(id: Int): Gw2MapInfo {
        val map = JSONObject(get("https://api.guildwars2.com/v2/maps/$id"))
        val continentId = map.getInt("continent_id")
        val floor = map.optInt("default_floor", 1)
        val regionId = map.getInt("region_id")
        val rect = map.getJSONArray("continent_rect")
        val mapRect = map.optJSONArray("map_rect")?.let { r ->
            floatArrayOf(
                r.getJSONArray(0).getDouble(0).toFloat(),
                r.getJSONArray(0).getDouble(1).toFloat(),
                r.getJSONArray(1).getDouble(0).toFloat(),
                r.getJSONArray(1).getDouble(1).toFloat(),
            )
        }
        val (minZoom, _) = continentZoom[continentId] ?: run {
            val c = JSONObject(get("https://api.guildwars2.com/v2/continents/$continentId"))
            (c.optInt("min_zoom", 0) to c.optInt("max_zoom", 7)).also { continentZoom[continentId] = it }
        }
        // The tile server's scale (1 tile pixel = 1 continent unit) is zoom 7 for Tyria and 6 for
        // the Mists. The API's max_zoom says 8 for Tyria, but zoom 8 tiles don't exist, and using it
        // places every tile at half its real position.
        val maxZoom = if (continentId == 1) 7 else 6
        val points = try {
            parsePoints(
                JSONObject(
                    get("https://api.guildwars2.com/v2/continents/$continentId/floors/$floor/regions/$regionId/maps/$id"),
                ),
            )
        } catch (e: Exception) {
            Timber.w(e, "GW2 pad: points for map %d failed", id)
            emptyList()
        }
        return Gw2MapInfo(
            id = id,
            name = map.optString("name", "Map $id"),
            continentId = continentId,
            floor = floor,
            maxZoom = maxZoom,
            minZoom = minZoom,
            rect = floatArrayOf(
                rect.getJSONArray(0).getDouble(0).toFloat(),
                rect.getJSONArray(0).getDouble(1).toFloat(),
                rect.getJSONArray(1).getDouble(0).toFloat(),
                rect.getJSONArray(1).getDouble(1).toFloat(),
            ),
            mapRect = mapRect,
            points = points,
        )
    }

    companion object {
        private const val RETRY_MS = 30_000L
        private const val INCHES_PER_METER = 39.3701f

        /**
         * Player position in continent coordinates. Converts MumbleLink's avatar position (meters,
         * inside the current map) using the map's map_rect and continent_rect from the API, the
         * standard method for GW2 map overlays. Falls back to the context's playerX/playerY.
         */
        fun continentPosition(state: Gw2MumbleState, map: Gw2MapInfo?): Pair<Float, Float> {
            val mr = map?.mapRect
            if (map == null || mr == null || mr[2] == mr[0] || mr[3] == mr[1] || (state.avatarX == 0f && state.avatarZ == 0f)) {
                return state.playerX to state.playerY
            }
            val mx = state.avatarX * INCHES_PER_METER
            val my = state.avatarZ * INCHES_PER_METER
            val cr = map.rect
            val x = cr[0] + (mx - mr[0]) / (mr[2] - mr[0]) * (cr[2] - cr[0])
            val y = cr[1] + (mr[3] - my) / (mr[3] - mr[1]) * (cr[3] - cr[1])
            return x to y
        }
    }

    private fun parsePoints(json: JSONObject): List<Gw2MapPoint> {
        val out = mutableListOf<Gw2MapPoint>()
        // The API returns these either as an object keyed by id or as an array, depending on the field.
        fun each(value: Any?, block: (JSONObject) -> Unit) {
            when (value) {
                is JSONObject -> value.keys().forEach { k -> value.optJSONObject(k)?.let(block) }
                is JSONArray -> for (i in 0 until value.length()) value.optJSONObject(i)?.let(block)
            }
        }
        fun coord(o: JSONObject): Pair<Float, Float>? {
            val c = o.optJSONArray("coord") ?: return null
            return c.getDouble(0).toFloat() to c.getDouble(1).toFloat()
        }
        each(json.opt("points_of_interest")) { p ->
            val (x, y) = coord(p) ?: return@each
            val type = when (p.optString("type")) {
                "waypoint" -> Gw2PointType.WAYPOINT
                "vista" -> Gw2PointType.VISTA
                "landmark" -> Gw2PointType.LANDMARK
                else -> return@each
            }
            out += Gw2MapPoint(x, y, type, p.optString("name"))
        }
        each(json.opt("tasks")) { t ->
            val (x, y) = coord(t) ?: return@each
            out += Gw2MapPoint(x, y, Gw2PointType.HEART, t.optString("objective"))
        }
        each(json.opt("sectors")) { sec ->
            val (x, y) = coord(sec) ?: return@each
            val name = sec.optString("name").replace(Regex("<[^>]*>"), "").trim()
            if (name.isEmpty()) return@each
            val b = sec.optJSONArray("bounds")
            val bounds = b?.let { arr ->
                FloatArray(arr.length() * 2).also { out ->
                    for (i in 0 until arr.length()) {
                        val pt = arr.getJSONArray(i)
                        out[i * 2] = pt.getDouble(0).toFloat()
                        out[i * 2 + 1] = pt.getDouble(1).toFloat()
                    }
                }
            }
            out += Gw2MapPoint(x, y, Gw2PointType.SECTOR, name, bounds)
        }
        each(json.opt("skill_challenges")) { s ->
            val (x, y) = coord(s) ?: return@each
            out += Gw2MapPoint(x, y, Gw2PointType.HERO_POINT, "")
        }
        return out
    }

    /** Returns the tile if it's ready, otherwise starts loading it and returns null. */
    fun tile(continentId: Int, floor: Int, zoom: Int, x: Int, y: Int): Bitmap? {
        val key = "${continentId}_${floor}_${zoom}_${x}_$y"
        tiles.get(key)?.let { return it }
        val failed = tileFailedAt[key]
        if (failed != null && System.currentTimeMillis() - failed < RETRY_MS) return null
        if (pool.isShutdown) return null
        if (tilesLoading.add(key)) {
            pool.execute {
                try {
                    val file = File(diskDir, "$key.jpg")
                    if (!file.isFile || file.length() == 0L) {
                        val bytes = getBytes("https://tiles.guildwars2.com/$continentId/$floor/$zoom/$x/$y.jpg")
                        file.writeBytes(bytes)
                    }
                    // RGB_565: map tiles have no transparency, and this halves memory and drawing cost.
                    val bmp = BitmapFactory.decodeFile(
                        file.absolutePath,
                        BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 },
                    )
                    if (bmp != null) {
                        tiles.put(key, bmp)
                    } else {
                        file.delete()
                        tileFailedAt[key] = System.currentTimeMillis()
                    }
                } catch (e: Exception) {
                    tileFailedAt[key] = System.currentTimeMillis()
                } finally {
                    tilesLoading.remove(key)
                }
                main.post { onChanged?.invoke() }
            }
        }
        return null
    }

    private fun get(url: String): String = String(getBytes(url), Charsets.UTF_8)

    private fun getBytes(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 12_000
        conn.setRequestProperty("User-Agent", "GameNative-GW2-pad")
        try {
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode} for $url")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

}

/** Name of the area (sector) on this map that contains the continent point, if known. */
fun Gw2MapInfo.areaAt(x: Float, y: Float): String? {
    for (p in points) {
        if (p.type != Gw2PointType.SECTOR) continue
        val b = p.bounds ?: continue
        var inside = false
        var j = b.size - 2
        var i = 0
        while (i < b.size) {
            val xi = b[i]
            val yi = b[i + 1]
            val xj = b[j]
            val yj = b[j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
            i += 2
        }
        if (inside) return p.name
    }
    return null
}
