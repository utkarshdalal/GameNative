package app.gamenative.utils

import android.content.Context
import android.os.storage.StorageManager
import app.gamenative.PrefManager
import app.gamenative.R
import java.io.File
import timber.log.Timber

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

    /**
     * The configured default volume, or null when none is configured **or the
     * configured volume is not currently mounted** — callers must never resolve
     * to a root that doesn't exist on disk.
     */
    fun defaultVolumeMounted(context: Context): String? {
        val root = defaultVolume(context) ?: return null
        val sm = context.getSystemService(StorageManager::class.java)
        return if (StorageUtils.isOnMountedVolume(sm, File(root))) root else null
    }

    /**
     * What the [InstallTarget.Default] chip actually resolves to right now —
     * used to tag the right chip in selectors. An unconfigured or unmounted
     * default behaves like internal storage.
     */
    fun defaultResolvesTo(context: Context): InstallTarget =
        InstallVolumes.defaultVolumeMounted(context)?.let { InstallTarget.External(it) } ?: InstallTarget.Internal

    /**
     * Free/usable bytes on the volume that [path] resolves to (`null` = internal
     * storage). Resolves not-yet-created install roots to their nearest existing
     * ancestor so the value reflects the real volume backing the destination.
     */
    fun availableBytes(context: Context, path: String?): Long {
        val probe = if (path == null) context.filesDir.absolutePath else path
        return try {
            StorageUtils.getAvailableSpaceForUncreatedPath(probe)
        } catch (e: Exception) {
            // A volume that just unmounted (or a path StatFs can't stat) must not
            // crash the UI — report 0 bytes so the caller surfaces "no free space".
            Timber.w(e, "availableBytes: failed to stat $probe, reporting 0")
            0L
        }
    }

    /**
     * Which configured volume root contains [installPath]. Matches on a path
     * boundary so a root never claims an install that merely shares a string
     * prefix (e.g. `/storage/12` must not claim `/storage/123/...`); when roots
     * nest, the most specific (longest) one wins. Returns null for the internal
     * drive or any path outside the given roots.
     */
    fun rootContainingPath(roots: List<String?>, installPath: String): String? {
        // Identify the volume by its top-level key (first two segments, e.g.
        // /storage/UUID or /storage/emulated) rather than by the specific install
        // root. A volume's option path is its *default* install root (e.g.
        // /storage/UUID/GameNative), but an existing install may live in a
        // different subtree of the same volume (e.g.
        // /storage/UUID/Android/data/.../files/GOG/games/common/...). A prefix
        // match on the root misses that; the volume key matches it. This is what
        // lets the dialog recognise a game on an external drive and offer moving
        // it to the internal drive.
        val installKey = volumeKey(installPath)
        return roots
            .mapNotNull { it }
            .firstOrNull { volumeKey(it) == installKey }
    }

    /**
     * Top-level identity of a volume path: the first two segments
     * (e.g. `/storage/UUID`, `/storage/emulated`). Paths on the same physical
     * volume share this regardless of which install subtree they live in.
     */
    private fun volumeKey(path: String): String {
        val parts = path.trimStart('/').split('/')
        return if (parts.size >= 2 && parts[0].isNotEmpty())
            "${parts[0]}/${parts[1]}"
        else
            path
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

    /**
     * Persist the selected volume as the new default, keeping the legacy
     * "write to external storage" / "storage volume" pair in sync. The install-volume
     * setter writes all three keys in one atomic DataStore edit.
     */
    fun persist(context: Context, volume: String?) {
        PrefManager.installVolumePath = volume.orEmpty()
    }
}
