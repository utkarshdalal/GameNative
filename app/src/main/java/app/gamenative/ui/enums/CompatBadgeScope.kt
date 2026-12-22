package app.gamenative.ui.enums

import androidx.annotation.StringRes
import app.gamenative.R

/**
 * Where community compatibility badges (Plays well / Runs / Untested, etc.)
 * show on library cards.
 */
enum class CompatBadgeScope(
    @param:StringRes val displayTextRes: Int,
    val key: String,
) {
    ALL(
        displayTextRes = R.string.settings_interface_compat_badges_all,
        key = "all",
    ),
    INSTALLED(
        displayTextRes = R.string.settings_interface_compat_badges_installed,
        key = "installed",
    ),
    UNINSTALLED(
        displayTextRes = R.string.settings_interface_compat_badges_uninstalled,
        key = "uninstalled",
    ),
    NONE(
        displayTextRes = R.string.settings_interface_compat_badges_none,
        key = "none",
    ),
    ;

    /** Whether the badge should show for a game with this installed state. */
    fun shouldShowBadge(isInstalled: Boolean): Boolean = when (this) {
        ALL -> true
        INSTALLED -> isInstalled
        UNINSTALLED -> !isInstalled
        NONE -> false
    }

    companion object {
        fun fromKey(key: String): CompatBadgeScope =
            entries.find { it.key == key } ?: ALL
    }
}
