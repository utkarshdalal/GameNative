package app.gamenative.externaldisplay.gw2

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import org.json.JSONObject
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sin

/**
 * Health, endurance and experience as plain numbers (0..1). A null value means "can't read it
 * right now" (loading screen, HUD hidden, not lined up yet).
 */
data class Gw2Vitals(
    val health: Float? = null,
    /** First dodge (0-50 endurance) and second dodge (50-100), each 0..1. */
    val enduranceLeft: Float? = null,
    val enduranceRight: Float? = null,
    val xp: Float? = null,
)

/**
 * Where GW2's health orb and experience bar sit on the top screen, as fractions of the game view.
 * GW2 moves them with its Interface Size setting, so the pad can line them up (settings).
 */
class Gw2VitalsLayout(context: Context) {
    private val prefs = context.getSharedPreferences("gw2_pad", Context.MODE_PRIVATE)

    /** Orb centre, x as a fraction of width and y as a fraction of height. */
    var orbX: Float
        get() = prefs.getFloat("vit_orb_x", 0.5f)
        set(v) = prefs.edit().putFloat("vit_orb_x", v).apply()
    var orbY: Float
        get() = prefs.getFloat("vit_orb_y", 0.918f)
        set(v) = prefs.edit().putFloat("vit_orb_y", v).apply()
    /** Orb radius as a fraction of the view's height. */
    var orbR: Float
        get() = prefs.getFloat("vit_orb_r", 0.052f)
        set(v) = prefs.edit().putFloat("vit_orb_r", v).apply()
    /** Experience bar: its row (fraction of height) and its half width (fraction of width). */
    var xpY: Float
        get() = prefs.getFloat("vit_xp_y", 0.994f)
        set(v) = prefs.edit().putFloat("vit_xp_y", v).apply()
    var xpHalfWidth: Float
        get() = prefs.getFloat("vit_xp_half", 0.215f)
        set(v) = prefs.edit().putFloat("vit_xp_half", v).apply()

    /** Max health per character, typed in once from the Hero panel. 0 = not set. */
    fun maxHealth(name: String): Int = prefs.getInt("maxhp_$name", 0)
    fun setMaxHealth(name: String, v: Int) = prefs.edit().putInt("maxhp_$name", v).apply()

    /** Level per character: set by hand or from the API, and bumped when the XP bar rolls over. */
    fun level(name: String): Int = prefs.getInt("level_$name", 0)
    fun setLevel(name: String, v: Int) = prefs.edit().putInt("level_$name", v).apply()

    var apiKey: String
        get() = prefs.getString("gw2_api_key", "") ?: ""
        set(v) = prefs.edit().putString("gw2_api_key", v.trim()).apply()

    fun reset() {
        prefs.edit().remove("vit_orb_x").remove("vit_orb_y").remove("vit_orb_r").remove("vit_xp_y").remove("vit_xp_half").apply()
    }
}

/**
 * Reads health, endurance and experience from what GW2 draws on the top screen, about 12 times a
 * second, and hands back plain numbers. Nothing is copied to the pad: the pad draws its own orb
 * and bar from these numbers. Only on-screen pixels are read, never the game's memory.
 *
 * - Health: how high the red liquid in the orb reaches.
 * - Endurance: how much of the gold ring around the orb is lit, left half and right half. The
 *   ring's shape is learned while watching (a spot counts as ring once it has been lit often).
 * - Experience: how far along the bottom bar the bright fill reaches.
 */
class Gw2VitalsReader(
    private val sourceProvider: () -> View?,
    val layout: Gw2VitalsLayout,
    /** Mouse position on the game screen as fractions (0..1), or null if unknown. */
    private val pointerProvider: () -> Pair<Float, Float>?,
    private val onVitals: (Gw2Vitals) -> Unit,
) {
    // Last trusted values, kept while the mouse sits over the orb or XP bar (GW2 then draws
    // tooltips and numbers on top of them, which would throw the reading off).
    private var heldHealth: Float? = null
    private var heldEndL: Float? = null
    private var heldEndR: Float? = null
    private var heldXp: Float? = null
    // Last three raw readings: the middle one wins, so a single odd frame never shows.
    private val healthHist = ArrayDeque<Float?>()
    private val xpHist = ArrayDeque<Float?>()

    /** Called with (old, new) when the XP bar rolls over from nearly full to nearly empty. */
    var onLevelUp: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var running = false
    private var busy = false
    private var bitmap: Bitmap? = null
    private var pixels = IntArray(0)

    /** Last captured area, kept for the line-up screen. */
    @Volatile var lastCapture: Bitmap? = null
        private set
    @Volatile var lastCaptureArea: Rect? = null
        private set
    @Volatile var lastSurfaceSize: Pair<Int, Int> = 0 to 0
        private set

    // Learned endurance ring: how many frames each sample spot has been lit.
    private val ringHits = IntArray(RING_SAMPLES * RING_RADII.size)
    private val ringMisses = IntArray(RING_SAMPLES * RING_RADII.size)
    private var ringFrames = 0

    /** True once the endurance ring has been learned (after a dodge or two). */
    @Volatile var learnedRing = false
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            capture()
            main.postDelayed(this, INTERVAL_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        thread = HandlerThread("gw2pad-vitals").apply { start() }
        worker = Handler(thread!!.looper)
        main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        thread?.quitSafely()
        thread = null
        worker = null
    }

    /** Forget the learned endurance ring (after moving the orb guides). */
    fun relearn() {
        ringHits.fill(0)
        ringMisses.fill(0)
        ringFrames = 0
        learnedRing = false
        heldHealth = null
        heldXp = null
    }

    private fun capture() {
        val view = sourceProvider() as? SurfaceView ?: return report(Gw2Vitals())
        val w = worker ?: return
        if (busy) return
        val surface = view.holder.surface
        if (surface == null || !surface.isValid) return
        val frame = view.holder.surfaceFrame
        val sw = if (frame.width() > 0) frame.width() else view.width
        val sh = if (frame.height() > 0) frame.height() else view.height
        if (sw <= 0 || sh <= 0) return
        lastSurfaceSize = sw to sh

        // One copy: the bottom strip that holds the orb, its ring and the experience bar.
        val r = layout.orbR * sh
        val ringOuter = r * RING_OUTER
        val left = minOf(layout.orbX * sw - ringOuter, (0.5f - layout.xpHalfWidth) * sw)
        val right = maxOf(layout.orbX * sw + ringOuter, (0.5f + layout.xpHalfWidth) * sw)
        val top = layout.orbY * sh - ringOuter
        val bottom = maxOf(layout.orbY * sh + ringOuter, layout.xpY * sh + 3)
        val area = Rect(
            left.toInt().coerceIn(0, sw - 2),
            top.toInt().coerceIn(0, sh - 2),
            right.toInt().coerceIn(1, sw),
            bottom.toInt().coerceIn(1, sh),
        )
        if (area.width() < 8 || area.height() < 8) return
        val scale = minOf(1f, MAX_COPY_WIDTH.toFloat() / area.width())
        val ow = (area.width() * scale).toInt().coerceAtLeast(8)
        val oh = (area.height() * scale).toInt().coerceAtLeast(8)
        var bmp = bitmap
        if (bmp == null || bmp.width != ow || bmp.height != oh) {
            bmp = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            pixels = IntArray(ow * oh)
        }
        val target = bmp
        busy = true
        try {
            PixelCopy.request(view, area, target, { result ->
                if (result == PixelCopy.SUCCESS && running) {
                    analyse(target, area, scale, sw, sh)
                }
                busy = false
            }, w)
        } catch (e: IllegalArgumentException) {
            busy = false
            Timber.w(e, "GW2 pad: vitals copy rejected")
        }
    }

    /**
     * Look for the health orb near the bottom middle of the screen (a round patch of red) and move
     * the guides onto it. Works best with health full. [onDone] gets true when it found one.
     */
    fun findOrb(onDone: (Boolean) -> Unit) {
        val view = sourceProvider() as? SurfaceView ?: return onDone(false)
        val w = worker ?: return onDone(false)
        val frame = view.holder.surfaceFrame
        val sw = if (frame.width() > 0) frame.width() else view.width
        val sh = if (frame.height() > 0) frame.height() else view.height
        if (sw <= 0 || sh <= 0) return onDone(false)
        val area = Rect((sw * 0.25f).toInt(), (sh * 0.62f).toInt(), (sw * 0.75f).toInt(), sh)
        val scale = minOf(1f, 640f / area.width())
        val bw = (area.width() * scale).toInt()
        val bh = (area.height() * scale).toInt()
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(view, area, bmp, { result ->
                var found = false
                if (result == PixelCopy.SUCCESS) {
                    val px = IntArray(bw * bh)
                    bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
                    val colCount = IntArray(bw)
                    val rowCount = IntArray(bh)
                    for (y in 0 until bh) for (x in 0 until bw) {
                        if (isHealthRed(px[y * bw + x])) {
                            colCount[x]++
                            rowCount[y]++
                        }
                    }
                    // The orb is the widest run of columns with plenty of red in them.
                    val colMin = maxOf(3, (colCount.maxOrNull() ?: 0) / 4)
                    var bestStart = -1
                    var bestLen = 0
                    var runStart = -1
                    for (x in 0..bw) {
                        val on = x < bw && colCount[x] >= colMin
                        if (on && runStart < 0) runStart = x
                        if (!on && runStart >= 0) {
                            if (x - runStart > bestLen) {
                                bestLen = x - runStart
                                bestStart = runStart
                            }
                            runStart = -1
                        }
                    }
                    if (bestLen >= 8) {
                        var bottom = -1
                        for (y in bh - 1 downTo 0) {
                            var c = 0
                            for (x in bestStart until bestStart + bestLen) if (isHealthRed(px[y * bw + x])) c++
                            if (c >= bestLen / 4) {
                                bottom = y
                                break
                            }
                        }
                        if (bottom > 0) {
                            val rPx = bestLen / 2f / scale
                            val cxPx = area.left + (bestStart + bestLen / 2f) / scale
                            val cyPx = area.top + (bottom + 1) / scale - rPx
                            layout.orbX = cxPx / sw
                            layout.orbY = cyPx / sh
                            layout.orbR = rPx / sh
                            relearn()
                            found = true
                        }
                    }
                }
                bmp.recycle()
                main.post { onDone(found) }
            }, w)
        } catch (e: IllegalArgumentException) {
            onDone(false)
        }
    }

    /** Runs on the worker thread. */
    private fun analyse(bmp: Bitmap, area: Rect, scale: Float, sw: Int, sh: Int) {
        val bw = bmp.width
        val bh = bmp.height
        bmp.getPixels(pixels, 0, bw, 0, 0, bw, bh)
        fun px(x: Float, y: Float): Int {
            val ix = ((x - area.left) * scale).toInt()
            val iy = ((y - area.top) * scale).toInt()
            if (ix < 0 || iy < 0 || ix >= bw || iy >= bh) return 0
            return pixels[iy * bw + ix]
        }

        val cx = layout.orbX * sw
        val cy = layout.orbY * sh
        val r = layout.orbR * sh

        // ---- health: rows of red liquid, from the orb's bottom up ----
        var redRows = 0
        var rows = 0
        var anyRed = false
        val steps = 40
        for (i in 0 until steps) {
            val y = cy + r * 0.86f - (i + 0.5f) / steps * r * 1.72f
            rows++
            var votes = 0
            for (dx in floatArrayOf(-0.32f, -0.12f, 0.12f, 0.32f)) if (isHealthRed(px(cx + dx * r, y))) votes++
            if (votes >= 2) {
                redRows++
                anyRed = true
            }
        }
        val health = if (anyRed) (redRows.toFloat() / rows).coerceIn(0f, 1f) else null
        // Snap the top: a nearly full orb (decorations hide the last sliver) reads as full.
        val healthShown = health?.let { if (it > 0.96f) 1f else it }

        // ---- endurance ----
        // A grid of spots (angle x radius) around the orb. GW2's gold frame around the orb is
        // always lit, so it can't be told apart by colour. The endurance ring is the part that
        // goes dark when you dodge and lights up again, so only spots that have been seen both
        // lit (mostly) and dark (sometimes) count as ring. Dodge a couple of times to teach it.
        val pointerNow = pointerProvider()
        val mouseNearOrb = pointerNow != null &&
            kotlin.math.abs(pointerNow.first * sw - cx) < r * 7f && pointerNow.second * sh > cy - r * 5f
        val cells = RING_SAMPLES * RING_RADII.size
        val litCell = BooleanArray(cells)
        for (i in 0 until RING_SAMPLES) {
            val a = Math.PI * 2 * i / RING_SAMPLES
            for ((k, rf) in RING_RADII.withIndex()) {
                val c = i * RING_RADII.size + k
                litCell[c] = isEnduranceGold(px(cx + (cos(a) * r * rf).toFloat(), cy + (sin(a) * r * rf).toFloat()))
                if (!mouseNearOrb) {
                    if (litCell[c]) ringHits[c]++ else ringMisses[c]++
                }
            }
        }
        if (!mouseNearOrb) ringFrames++
        var leftMask = 0
        var leftLit = 0
        var rightMask = 0
        var rightLit = 0
        for (i in 0 until RING_SAMPLES) {
            var inRing = false
            var on = false
            for (k in RING_RADII.indices) {
                val c = i * RING_RADII.size + k
                val seen = ringHits[c] + ringMisses[c]
                val isRing = seen > 0 && ringMisses[c] >= MIN_DARK_FRAMES && ringHits[c] >= seen * 0.5f
                if (isRing) {
                    inRing = true
                    if (litCell[c]) on = true
                }
            }
            if (!inRing) continue
            val a = Math.PI * 2 * i / RING_SAMPLES
            if (cos(a) < 0) {
                leftMask++
                if (on) leftLit++
            } else {
                rightMask++
                if (on) rightLit++
            }
        }
        val endLeft = if (leftMask >= 3) leftLit.toFloat() / leftMask else null
        val endRight = if (rightMask >= 3) rightLit.toFloat() / rightMask else null
        learnedRing = leftMask >= 3 || rightMask >= 3

        // ---- experience: how far the bright fill runs from the left ----
        val xLeft = (0.5f - layout.xpHalfWidth) * sw
        val xRight = (0.5f + layout.xpHalfWidth) * sw
        val y = layout.xpY * sh
        val n = 120
        val bright = FloatArray(n)
        var lo = 999f
        var hi = -1f
        for (i in 0 until n) {
            val x = xLeft + (i + 0.5f) / n * (xRight - xLeft)
            var b = 0f
            for (dy in floatArrayOf(-1f, 0f, 1f)) b = maxOf(b, brightness(px(x, y + dy)))
            bright[i] = b
            lo = minOf(lo, b)
            hi = maxOf(hi, b)
        }
        val xp: Float? = if (hi - lo < 35f) {
            // Flat: either empty or completely full. Bright means full.
            if (hi > 150f) 1f else if (hi < 60f) 0f else null
        } else {
            val cut = (lo + hi) / 2
            var end = 0
            var gaps = 0
            for (i in 0 until n) {
                if (bright[i] >= cut) {
                    end = i + 1
                    gaps = 0
                } else if (++gaps > 3) {
                    break // segment ticks are thin; a longer dark run is the end of the fill
                }
            }
            end.toFloat() / n
        }

        // Keep a small copy for the line-up screen.
        lastCapture = bmp.copy(Bitmap.Config.ARGB_8888, false)
        lastCaptureArea = area

        // ---- mouse over the orb or XP bar: keep the last good values ----
        val pointer = pointerProvider()
        val overOrb = pointer != null &&
            kotlin.math.abs(pointer.first * sw - cx) < r * 7f &&
            pointer.second * sh > cy - r * 5f
        val overXp = pointer != null && pointer.second > layout.xpY - 0.07f &&
            kotlin.math.abs(pointer.first - 0.5f) < layout.xpHalfWidth + 0.04f
        val outHealth: Float?
        val outL: Float?
        val outR: Float?
        if (overOrb && heldHealth != null) {
            outHealth = heldHealth
            outL = heldEndL
            outR = heldEndR
        } else {
            outHealth = median(healthHist, healthShown)
            outL = endLeft
            outR = endRight
            heldHealth = outHealth
            heldEndL = outL
            heldEndR = outR
        }
        val outXp: Float?
        if (overXp && heldXp != null) {
            outXp = heldXp
        } else {
            outXp = median(xpHist, xp)
            val before = heldXp
            if (before != null && outXp != null && before > 0.85f && outXp < 0.15f) main.post { onLevelUp?.invoke() }
            heldXp = outXp
        }

        report(Gw2Vitals(outHealth, outL, outR, outXp))
    }

    /** Middle of the last three readings (ignores one-frame glitches). */
    private fun median(hist: ArrayDeque<Float?>, v: Float?): Float? {
        hist.addLast(v)
        while (hist.size > 3) hist.removeFirst()
        val vals = hist.filterNotNull().sorted()
        if (v == null && vals.size < 2) return null
        return if (vals.isEmpty()) null else vals[vals.size / 2]
    }

    private fun report(v: Gw2Vitals) {
        main.post { onVitals(v) }
    }

    companion object {
        private const val INTERVAL_MS = 80L
        private const val MAX_COPY_WIDTH = 700
        private const val RING_SAMPLES = 72
        /** The endurance ring sits just outside the orb; check a band of radii. */
        private val RING_RADII = floatArrayOf(1.02f, 1.08f, 1.14f, 1.2f, 1.27f, 1.34f, 1.42f)
        /** A spot must have gone dark at least this many frames (about half a second) to count as ring. */
        private const val MIN_DARK_FRAMES = 6
        const val RING_OUTER = 1.5f

        fun isHealthRed(p: Int): Boolean {
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            return r > 70 && r > g * 1.7f && r > b * 1.5f
        }

        fun isEnduranceGold(p: Int): Boolean {
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            return r > 150 && g > 105 && r > b + 70 && g > b + 35
        }

        fun brightness(p: Int): Float = (Color.red(p) * 0.3f + Color.green(p) * 0.59f + Color.blue(p) * 0.11f)
    }
}

/**
 * Character level from the official GW2 API (needs an API key with the "characters" permission).
 * The character's name comes from MumbleLink.
 */
class Gw2CharacterLevel(private val layout: Gw2VitalsLayout, private val onLevel: (String, Int?, String?) -> Unit) {
    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var lastName = ""
    private var lastFetch = 0L

    /** Call with each MumbleLink update; fetches when the character changes or once a minute. */
    fun onCharacter(name: String) {
        if (name.isBlank() || layout.apiKey.isBlank()) return
        val now = System.currentTimeMillis()
        if (name == lastName && now - lastFetch < REFRESH_MS) return
        lastName = name
        lastFetch = now
        val key = layout.apiKey
        pool.execute {
            var problem: String? = null
            val level = try {
                val url = "https://api.guildwars2.com/v2/characters/" +
                    URLEncoder.encode(name, "UTF-8").replace("+", "%20") + "/core?access_token=" + key
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                val code = conn.responseCode
                if (code != 200) {
                    problem = when (code) {
                        401, 403 -> "API key rejected: make one with \"characters\" ticked"
                        404 -> "API key doesn't belong to the account with $name"
                        else -> "GW2 API answered $code"
                    }
                    null
                } else {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    JSONObject(body).optInt("level", 0).takeIf { it > 0 }
                }
            } catch (e: Exception) {
                Timber.w(e, "GW2 pad: level lookup failed")
                problem = "Couldn't reach the GW2 API"
                null
            }
            main.post { onLevel(name, level, problem) }
        }
    }

    fun forceRefresh() {
        lastFetch = 0L
        val n = lastName
        lastName = ""
        onCharacter(n)
    }

    fun shutdown() = pool.shutdownNow()

    companion object {
        private const val REFRESH_MS = 60_000L
    }
}
