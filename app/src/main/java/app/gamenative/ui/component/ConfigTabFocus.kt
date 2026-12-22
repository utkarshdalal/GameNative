package app.gamenative.ui.component

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * Focus pairing for a tab strip that selects one of several content areas, the "submenu" pattern shared by the
 * per-game container config dialog and the settings sections. The selected tab and its content are each in their own
 * focus group, so up/down routes between the tab and its content; the other tabs stay reachable via the d-pad.
 *
 * A screen wires it by applying [configTabFocus] to each tab, [configTabContentFocus] to the content area, and
 * [ConfigTabFocusEffects] plus [tabBumpers] once.
 */
internal class ConfigTabFocus {
    val selectedTab = FocusRequester()
    val content = FocusRequester()
}

// the selected tab holds the requester (open focus, up from the content); down from any tab enters the content.
// each tab sits in its own group so down from the top bar (save, close), which picks the nearest tab, is sent on to
// the selected one.
internal fun Modifier.configTabFocus(isSelected: Boolean, focus: ConfigTabFocus): Modifier =
    focusProperties {
        onEnter = {
            if (!isSelected && requestedFocusDirection == FocusDirection.Down) {
                runCatching { focus.selectedTab.requestFocus() }
            }
        }
    }
        .focusGroup()
        .then(if (isSelected) Modifier.focusRequester(focus.selectedTab) else Modifier)
        .focusProperties { down = focus.content }

// up out of the content lands on the selected tab, not the geometrically nearest one.
internal fun Modifier.configTabContentFocus(focus: ConfigTabFocus): Modifier =
    focusRequester(focus.content)
        .focusProperties {
            onExit = {
                if (requestedFocusDirection == FocusDirection.Up) runCatching { focus.selectedTab.requestFocus() }
            }
        }
        .focusGroup()

// opens on the selected tab. a tab change (L1/R1) moves focus to the new tab: the old tab's content, which may
// have held it, is gone. [fallback] is used when the selected tab cannot take focus yet; full-screen callers pass
// their back button.
@Composable
internal fun ConfigTabFocusEffects(
    focus: ConfigTabFocus,
    selectedTab: MutableIntState,
    fallback: FocusRequester? = null,
) {
    FocusOnOpen(focus.selectedTab, fallback = fallback)
    val tab = selectedTab.intValue
    val inputModeManager = LocalInputModeManager.current
    val shownTab = remember { mutableIntStateOf(tab) }
    LaunchedEffect(tab) {
        if (tab == shownTab.intValue) return@LaunchedEffect
        shownTab.intValue = tab
        if (inputModeManager.inputMode == InputMode.Keyboard) focus.selectedTab.requestFocusAfterLayout()
    }
}

// controller shoulder buttons cycle the tabs: R1/R2 forward, L1/L2 back (both wrap). on the root, so it fires
// wherever focus is, top bar included.
internal fun Modifier.tabBumpers(selectedTab: MutableIntState, tabCount: Int): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when (event.key) {
        Key.ButtonR1, Key.ButtonR2 -> {
            selectedTab.intValue = (selectedTab.intValue + 1) % tabCount
            true
        }
        Key.ButtonL1, Key.ButtonL2 -> {
            selectedTab.intValue = (selectedTab.intValue - 1 + tabCount) % tabCount
            true
        }
        else -> false
    }
}
