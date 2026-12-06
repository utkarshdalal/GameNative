package app.gamenative.ui.component.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.gamenative.ui.component.FocusOnOpen
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedDropdownMenu
import app.gamenative.ui.theme.ThemedDropdownMenuItem
import app.gamenative.ui.theme.hasMenuFocusFill
import com.alorma.compose.settings.ui.base.internal.LocalSettingsGroupEnabled
import com.alorma.compose.settings.ui.base.internal.SettingsTileColors
import com.alorma.compose.settings.ui.base.internal.SettingsTileDefaults
import app.gamenative.ui.component.settings.SettingsTileScaffold

@Composable
fun SettingsListDropdown(
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalSettingsGroupEnabled.current,
    value: Int,
    items: List<String>,
    itemMuted: List<Boolean>? = null,
    fallbackDisplay: String = "",
    onItemSelected: (Int) -> Unit,
    title: @Composable () -> Unit,
    subtitle: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    colors: SettingsTileColors = SettingsTileDefaults.colors(),
    tonalElevation: Dp = ListItemDefaults.Elevation,
    shadowElevation: Dp = ListItemDefaults.Elevation,
    action: @Composable (() -> Unit)? = null,
) {
    var isDropdownExpanded by remember { mutableStateOf(false) }
    val selectedText = if (value >= 0 && value < items.size) items[value] else fallbackDisplay

    // Keep a handle on the anchor tile so we can return focus to it when the menu
    // closes. Without this, dismissing the popup leaves focus cleared and D-pad /
    // controller navigation has nowhere to go.
    val focusRequester = remember { FocusRequester() }
    val selectedItemFocusRequester = remember { FocusRequester() }
    val firstItemFocusRequester = remember { FocusRequester() }

    SettingsTileScaffold(
        modifier = Modifier
            .focusRequester(focusRequester)
            .settingsTileClickable(enabled) { isDropdownExpanded = true }
            .then(modifier),
        enabled = enabled,
        title = title,
        subtitle = {
            if (subtitle != null) {
                Column {
                    ProvideTextStyle(value = LocalTextStyle.current.merge(TextStyle(fontStyle = FontStyle.Italic))) {
                        subtitle()
                    }
                    Text(
                        text = selectedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontWeight = FontWeight.Bold),
                    )
                }
            } else {
                Text(
                    text = selectedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontWeight = FontWeight.Bold),
                )
            }
        },
        icon = icon,
        colors = colors,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
    ) {
        ThemedDropdownMenu(
            expanded = isDropdownExpanded,
            onDismissRequest = {
                isDropdownExpanded = false
                focusRequester.requestFocus()
            },
            containerColor = PluviaTheme.menuContainerColor,
        ) {
            // under a controller the menu opens on the current value (scrolled into view), else the first item
            FocusOnOpen(selectedItemFocusRequester, fallback = firstItemFocusRequester)
            val focusFilled = hasMenuFocusFill
            items.forEachIndexed { index, text ->
                val isMuted = itemMuted?.getOrNull(index) == true
                val textColor = if (isMuted) {
                    PluviaTheme.onMenuColor(MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.6f)
                } else {
                    PluviaTheme.onMenuColor(MaterialTheme.colorScheme.onSurface)
                }
                ThemedDropdownMenuItem(
                    modifier = Modifier
                        .then(if (index == 0) Modifier.focusRequester(firstItemFocusRequester) else Modifier)
                        .then(if (index == value) Modifier.focusRequester(selectedItemFocusRequester) else Modifier),
                    enabled = enabled,
                    text = { if (focusFilled) Text(text = text) else Text(text = text, color = textColor) },
                    onClick = {
                        onItemSelected(index)
                        isDropdownExpanded = false
                        focusRequester.requestFocus()
                    },
                    colors = if (focusFilled) PluviaTheme.menuItemColors().copy(textColor = textColor) else PluviaTheme.menuItemColors(),
                )
            }
        }
        Row {
            if (enabled) {
                Icon(
                    modifier = Modifier.align(Alignment.CenterVertically),
                    imageVector = if (isDropdownExpanded) {
                        Icons.Filled.ArrowDropUp
                    } else {
                        Icons.Filled.ArrowDropDown
                    },
                    contentDescription = "Dropdown arrow",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (action != null) {
                if (enabled) Spacer(modifier.width(16.dp))
                action()
            }
        }
    }
}
