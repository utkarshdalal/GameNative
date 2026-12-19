package app.gamenative.externaldisplay.gw2

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Mount pictures for the Mounts tab, from the official GW2 API: each mount type's default
 * skin icon. Downloaded once to the device's cache, never bundled with the app.
 */
class Gw2MountIcons(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "gw2pad-mount-icons").apply { isDaemon = true } }
    private val dir = File(context.cacheDir, "gw2pad_mount_icons").apply { mkdirs() }
    private val icons = ConcurrentHashMap<String, Bitmap>()
    @Volatile private var started = false

    /** Called on the main thread when icons have arrived. */
    var onLoaded: (() -> Unit)? = null

    /** Icon for a pad button id such as "mount_raptor", or null if it isn't ready (or isn't a mount). */
    fun iconFor(buttonId: String): Bitmap? {
        val type = TYPE_BY_BUTTON[buttonId] ?: return null
        icons[type]?.let { return it }
        startLoading()
        return null
    }

    fun shutdown() = pool.shutdownNow()

    private fun startLoading() {
        if (started || pool.isShutdown) return
        started = true
        pool.execute {
            try {
                // Cached files first, so the tab fills instantly after the first time.
                TYPE_BY_BUTTON.values.forEach { type ->
                    val f = File(dir, "$type.png")
                    if (f.isFile && f.length() > 0) BitmapFactory.decodeFile(f.absolutePath)?.let { icons[type] = it }
                }
                if (icons.size < TYPE_BY_BUTTON.size) {
                    val types = JSONArray(get("https://api.guildwars2.com/v2/mounts/types?ids=all"))
                    val skinByType = HashMap<String, Int>()
                    for (i in 0 until types.length()) {
                        val t = types.getJSONObject(i)
                        skinByType[t.getString("id")] = t.optInt("default_skin", 0)
                    }
                    val skinIds = skinByType.values.filter { it != 0 }.joinToString(",")
                    val skins = JSONArray(get("https://api.guildwars2.com/v2/mounts/skins?ids=$skinIds"))
                    val iconBySkin = HashMap<Int, String>()
                    for (i in 0 until skins.length()) {
                        val s = skins.getJSONObject(i)
                        iconBySkin[s.getInt("id")] = s.optString("icon")
                    }
                    skinByType.forEach { (type, skin) ->
                        if (icons.containsKey(type)) return@forEach
                        val url = iconBySkin[skin]?.takeIf { it.isNotBlank() } ?: return@forEach
                        val f = File(dir, "$type.png")
                        try {
                            f.writeBytes(getBytes(url))
                            BitmapFactory.decodeFile(f.absolutePath)?.let { icons[type] = it }
                        } catch (e: Exception) {
                            f.delete()
                        }
                    }
                }
            } catch (e: Exception) {
                Timber.w(e, "GW2 pad: mount icons failed")
                started = false
            }
            main.post { onLoaded?.invoke() }
        }
    }

    private fun get(url: String) = String(getBytes(url), Charsets.UTF_8)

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

    companion object {
        /** Pad button id -> GW2 API mount type id. */
        private val TYPE_BY_BUTTON = mapOf(
            "mount_raptor" to "raptor",
            "mount_springer" to "springer",
            "mount_skimmer" to "skimmer",
            "mount_jackal" to "jackal",
            "mount_griffon" to "griffon",
            "mount_roller_beetle" to "roller_beetle",
            "mount_warclaw" to "warclaw",
            "mount_skyscale" to "skyscale",
            "mount_siege_turtle" to "turtle",
        )
    }
}
