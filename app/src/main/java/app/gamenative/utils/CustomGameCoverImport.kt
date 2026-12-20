package app.gamenative.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Locale

internal enum class CoverSlot {
    COVER, COVERH, COVERV
}

internal fun <T> importCoverImages(
    images: List<Pair<String?, T>>,
    containerCustomCoverType: Int,
    save: (T, CoverSlot) -> Boolean,
): Boolean {
    if (containerCustomCoverType == 1) {
        return images.firstOrNull()?.let { (_, image) -> save(image, CoverSlot.COVER) } ?: true
    }
    if (containerCustomCoverType != 2) return true

    val selected = images.map { (name, image) ->
        CoverSlot.entries.firstOrNull { it.name.equals(name?.substringBeforeLast('.'), ignoreCase = true) } to image
    }
    val (named, other) = selected.partition { it.first != null }
    var namedCoverSaved = false
    val namedSaved = named.map { (slot, image) ->
        val saved = save(image, checkNotNull(slot))
        if (saved && slot == CoverSlot.COVER) namedCoverSaved = true
        saved
    }.all { it }
    val fallbackSaved = namedCoverSaved || other.isEmpty() ||
        other.any { (_, image) -> save(image, CoverSlot.COVER) }
    return namedSaved && fallbackSaved
}

internal fun replaceCoverImage(folder: File, slot: CoverSlot, open: () -> InputStream?): Boolean {
    if (!folder.isDirectory) return false
    val filename = "${slot.name.lowercase(Locale.ROOT)}.png"
    val target = folder.listFiles()?.firstOrNull { it.name.equals(filename, ignoreCase = true) }
        ?: File(folder, filename)
    if (target.canonicalFile != File(folder.canonicalFile, target.name) ||
        (target.exists() && !target.isFile)
    ) return false

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val probe = open() ?: return false
    probe.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
        bounds.outMimeType !in setOf("image/png", "image/jpeg", "image/webp")
    ) return false
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        val longestSide = maxOf(bounds.outWidth, bounds.outHeight)
        while (longestSide / inSampleSize > 4096) inSampleSize *= 2
    }
    val bitmap = open()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return false
    try {
        val pending = Files.createTempFile(folder.toPath(), ".cover-", ".tmp")
        try {
            val encoded = pending.toFile().outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!encoded) return false
            Files.move(pending, target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(pending)
        }
    } finally {
        bitmap.recycle()
    }
    return true
}
