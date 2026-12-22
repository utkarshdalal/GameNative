package app.gamenative.utils

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import app.gamenative.PrefManager
import app.gamenative.R
import java.io.File

/**
 * A selectable install volume. [path] is null for the internal drive,
 * otherwise the preferred install root on the external volume.
 */
data class VolumeOption(
    val path: String?,
    val label: String,
)

/**
 * Helpers for the per-install "storage volume" selection (settings + install dialogs).
 *
 * [volume] is represented as: null = internal drive, non-null = external install root.
 */
object InstallVolumes {

    /**
     * The currently configured default install volume, resolving the legacy
     * "write to external storage" + "storage volume" pair into one value.
     */
    fun defaultVolume(context: Context): String? {
        val stored = PrefManager.installVolumePath
        if (stored.isNotBlank()) return stored
        return if (PrefManager.useExternalStorage) {
            PrefManager.externalStoragePath.takeIf { it.isNotBlank() }
        } else {
            null
        }
    }

    /** All selectable volumes: internal drive first, then every external install target. */
    fun options(context: Context): List<VolumeOption> {
        val sm = context.getSystemService(StorageManager::class.java)
        val externalRoots = StorageUtils.getExternalInstallTargets(context)
            .map { StorageUtils.preferredInstallRoot(it) }
            .distinct()
        return (
            listOf(VolumeOption(null, context.getString(R.string.install_storage_volume_internal))) +
                externalRoots.map { root ->
                    val desc = StorageUtils.findStorageVolume(sm, File(root))?.getDescription(context)
                    VolumeOption(root, desc?.takeIf { it.isNotBlank() } ?: root)
                }
            )
    }

    /** Free space on a volume (null = internal). 0 on failure. */
    fun availableBytes(context: Context, volume: String?): Long = try {
        if (volume.isNullOrEmpty()) StorageUtils.getAvailableSpace(context.filesDir.path)
        else StorageUtils.getAvailableSpaceForUncreatedPath(volume)
    } catch (e: Exception) {
        0L
    }

    /**
     * Persist the selected volume as the new default, keeping the legacy
     * "write to external storage" / "storage volume" pair in sync.
     */
    fun persist(context: Context, volume: String?) {
        PrefManager.installVolumePath = volume.orEmpty()
        PrefManager.useExternalStorage = !volume.isNullOrEmpty()
        if (!volume.isNullOrEmpty()) PrefManager.externalStoragePath = volume
    }
}
