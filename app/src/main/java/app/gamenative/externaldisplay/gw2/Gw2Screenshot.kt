package app.gamenative.externaldisplay.gw2

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Takes one picture of both Thor screens: the game (top) above the pad (bottom), and saves it
 * as a PNG in the chosen folder through Android's media store, so it shows up in the Gallery.
 */
object Gw2Screenshot {

    /** Folders the user can choose from (Android lets apps save pictures to these without extra permission). */
    val FOLDERS = listOf("Pictures/GW2 Pad", "DCIM/GW2 Pad", "Pictures/Screenshots", "Download/GW2 Pad")

    fun take(
        context: Context,
        gameView: View?,
        padView: View,
        folder: String,
        onDone: (String) -> Unit,
    ) {
        val main = Handler(Looper.getMainLooper())
        val pad = try {
            Bitmap.createBitmap(padView.width.coerceAtLeast(1), padView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                .also { padView.draw(Canvas(it)) }
        } catch (e: Exception) {
            Timber.w(e, "GW2 pad: could not draw the pad for a screenshot")
            null
        }
        val surface = gameView as? SurfaceView
        if (surface == null || surface.width == 0 || !surface.holder.surface.isValid) {
            save(context, null, pad, folder, main, onDone)
            return
        }
        val frame = surface.holder.surfaceFrame
        val w = if (frame.width() > 0) frame.width() else surface.width
        val h = if (frame.height() > 0) frame.height() else surface.height
        val game = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surface, game, { result ->
                save(context, if (result == PixelCopy.SUCCESS) game else null, pad, folder, main, onDone)
            }, main)
        } catch (e: IllegalArgumentException) {
            save(context, null, pad, folder, main, onDone)
        }
    }

    private fun save(context: Context, game: Bitmap?, pad: Bitmap?, folder: String, main: Handler, onDone: (String) -> Unit) {
        Thread({
            val message = try {
                val combined = stack(game, pad)
                val name = "GW2 " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date()) + ".png"
                val where = writeAnywhere(context, combined, folder, name)
                combined.recycle()
                if (game == null) "Saved (game screen couldn't be read): $where" else "Screenshot saved: $where"
            } catch (e: Exception) {
                Timber.w(e, "GW2 pad: screenshot failed")
                "Screenshot failed: ${e.message}"
            } finally {
                game?.recycle()
                pad?.recycle()
            }
            main.post { onDone(message) }
        }, "gw2pad-screenshot").start()
    }

    /** Top screen above bottom screen, each centred, on a dark background like the device. */
    private fun stack(top: Bitmap?, bottom: Bitmap?): Bitmap {
        val width = maxOf(top?.width ?: 0, bottom?.width ?: 0).coerceAtLeast(1)
        val gap = if (top != null && bottom != null) 24 else 0
        val height = ((top?.height ?: 0) + gap + (bottom?.height ?: 0)).coerceAtLeast(1)
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.rgb(14, 13, 12))
        var y = 0
        top?.let {
            c.drawBitmap(it, null, Rect((width - it.width) / 2, 0, (width + it.width) / 2, it.height), null)
            y = it.height + gap
        }
        bottom?.let { c.drawBitmap(it, null, Rect((width - it.width) / 2, y, (width + it.width) / 2, y + it.height), null) }
        return out
    }

    /**
     * Saves to the chosen folder through Android's media store. If Android refuses (GameNative is
     * an older-style app that may not be allowed to add files to shared folders), saves to
     * Android/media/<app>/GW2 Pad instead, which needs no permission and still shows up in the
     * gallery. Returns where the file went.
     */
    private fun writeAnywhere(context: Context, bitmap: Bitmap, folder: String, name: String): String {
        try {
            write(context, bitmap, folder, name)
            return "$folder/$name"
        } catch (e: Exception) {
            Timber.w(e, "GW2 pad: media store refused the screenshot, using the app's media folder")
        }
        val file = Gw2MediaFallback.file(context, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Gw2MediaFallback.scan(context, file, "image/png")
        return Gw2MediaFallback.describe(file)
    }

    private fun write(context: Context, bitmap: Bitmap, folder: String, name: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = if (folder.startsWith("Download")) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(collection, values) ?: throw java.io.IOException("Couldn't create the file")
            try {
                resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    ?: throw java.io.IOException("Couldn't open the file")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStorageDirectory(), folder).apply { mkdirs() }
            File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

/** Android/media/<app>/GW2 Pad: always writable by the app and picked up by gallery apps. */
object Gw2MediaFallback {
    fun file(context: Context, name: String): File {
        val base = context.externalMediaDirs.firstOrNull { it != null } ?: context.getExternalFilesDir(null)
            ?: throw java.io.IOException("No storage available")
        val dir = File(base, "GW2 Pad").apply { mkdirs() }
        return File(dir, name)
    }

    fun scan(context: Context, file: File, mime: String) {
        android.media.MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
    }

    /** Short, readable location like "Android/media/app.gamenative.gw2pad/GW2 Pad/x.png". */
    fun describe(file: File): String {
        val path = file.absolutePath
        val i = path.indexOf("Android/media/")
        return if (i >= 0) path.substring(i) else path
    }
}
