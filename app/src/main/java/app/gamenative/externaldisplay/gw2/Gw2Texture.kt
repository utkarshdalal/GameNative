package app.gamenative.externaldisplay.gw2

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Draws the pad's background: dark charcoal stone with soft mottling, a few faint warm
 * patches and fine grain. Generated in code (no game artwork) and tiled seamlessly.
 */
object Gw2Texture {
    private const val SIZE = 320
    private var cached: Bitmap? = null

    fun drawable(resources: Resources): BitmapDrawable =
        BitmapDrawable(resources, bitmap()).apply {
            setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }

    @Synchronized
    private fun bitmap(): Bitmap {
        cached?.let { return it }
        var seed = 7L
        fun rnd(): Float {
            seed = (seed * 16807L) % 2147483647L
            return seed / 2147483647f
        }

        data class Blob(val x: Float, val y: Float, val r2: Float, val warm: Boolean, val a: Float)
        val blobs = List(48) {
            val radius = 12f + rnd() * 50f
            Blob(rnd() * SIZE, rnd() * SIZE, radius * radius, rnd() < 0.25f, rnd())
        }

        val pixels = IntArray(SIZE * SIZE)
        for (y in 0 until SIZE) {
            for (x in 0 until SIZE) {
                var shade = 0f
                var warmth = 0f
                for (b in blobs) {
                    // Wrap-around distance so the tile repeats without seams.
                    val dx = min(abs(x - b.x), SIZE - abs(x - b.x))
                    val dy = min(abs(y - b.y), SIZE - abs(y - b.y))
                    val d = exp(-(dx * dx + dy * dy) / b.r2)
                    if (b.warm) warmth += d * b.a else shade += d * (b.a - 0.5f)
                }
                val grain = (rnd() - 0.5f) * 10f
                val r = (33 + shade * 14 + warmth * 14 + grain).toInt().coerceIn(0, 255)
                val g = (33 + shade * 14 + warmth * 6 + grain).toInt().coerceIn(0, 255)
                val bl = (30 + shade * 12 + grain).toInt().coerceIn(0, 255)
                pixels[y * SIZE + x] = Color.rgb(r, g, bl)
            }
        }
        return Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888).also { cached = it }
    }
}
