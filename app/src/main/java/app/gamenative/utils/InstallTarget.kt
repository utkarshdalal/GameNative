package app.gamenative.utils

/**
 * Where a game is (or should be) installed.
 *
 * Replaces the ambiguous "volume root, or null for default" convention that the store
 * code used everywhere: a `null` volume silently meant "whatever the settings default
 * happens to be", and that default is itself a chain of hidden preferences
 * (legacy "install to external storage" + the "storage volume" setting), so the real
 * drive could differ from what the dialog showed as selected.
 *
 * Resolution rules (applied per store by the store's path helpers):
 * - [Default]: the user-configured default install volume (Settings → Storage).
 *   Falls back to internal storage when no external default is configured, or the
 *   configured volume is not currently mounted.
 * - [Internal]: always the device's internal storage.
 * - [External]: the given external install root (one of [InstallVolumes.options]).
 *   Falls back to [Default] when the volume is not currently mounted.
 */
sealed class InstallTarget {
    /** The user-configured default install volume (Settings → Storage). */
    object Default : InstallTarget()

    /** Always the device's internal storage. */
    object Internal : InstallTarget()

    /** A specific external install root (one of [InstallVolumes.options]). */
    data class External(val root: String) : InstallTarget()
}
