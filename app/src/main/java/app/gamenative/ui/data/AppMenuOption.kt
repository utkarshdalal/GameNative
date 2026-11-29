package app.gamenative.ui.data

import app.gamenative.ui.enums.AppOptionMenuType

data class AppMenuOption(
    val optionType: AppOptionMenuType,
    val onClick: () -> Unit,
    /** False shows the option dimmed: it can still be focused, and selecting it does nothing. */
    val enabled: Boolean = true,
)
