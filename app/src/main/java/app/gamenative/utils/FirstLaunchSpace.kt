package app.gamenative.utils

import android.content.Context
import android.os.StatFs
import app.gamenative.service.SteamService

/** The Windows layer is set up once, on the first launch of any game, and always on internal storage. */
object FirstLaunchSpace {
    // Estimate until first_game_setup_size reports real sizes; the warning text names about 3.5 GB.
    private const val WARN_BELOW_BYTES = 4_000_000_000L

    /** Free internal space as text when the layer is not set up yet and that space is short; null otherwise. */
    fun shortfall(context: Context): String? {
        return try {
            if (SteamService.isImageFsInstalled(context)) return null
            val free = StatFs(context.filesDir.path).availableBytes
            if (free < WARN_BELOW_BYTES) StorageUtils.formatBinarySize(free) else null
        } catch (e: Exception) {
            null
        }
    }
}
