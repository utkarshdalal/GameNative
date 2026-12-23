package app.gamenative.ui.component.dialog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.gamenative.R
import app.gamenative.ui.component.RingButton
import app.gamenative.utils.InstallTarget
import app.gamenative.utils.InstallVolumes
import app.gamenative.utils.VolumeOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Compact "install location" selector shown inside install dialogs. Renders
 * nothing when only the internal drive is available.
 *
 * [selected] is an [InstallTarget]; [InstallTarget.Default] means "wherever
 * the app's configured default resolves to". The chip the default currently
 * resolves to carries a "(default)" marker, and the marker follows the
 * resolution: when the configured default volume is not mounted, the marker
 * moves to the chip a default install would actually land on, so the picker
 * never advertises a volume that isn't there.
 *
 * Highlighting always shows where the install goes: a selected external
 * volume that has since been detached is stale and highlights the default
 * resolution instead — the same fallback the install path takes.
 */
@Composable
fun InstallVolumeSelector(
    selected: InstallTarget,
    onSelected: (InstallTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val options by produceState(initialValue = emptyList<VolumeOption>()) {
        value = withContext(Dispatchers.IO) { InstallVolumes.options(context) }
    }
    if (options.size <= 1) return

    val defaultTarget = remember(context, options) {
        InstallVolumes.defaultResolvesTo(context)
    }
    // Where the install actually goes: Default → the default's resolution,
    // Internal → internal, a detached external → the default's resolution
    // (the store path helpers apply the same fallback, so the highlight and
    // the install destination always agree).
    val effective = remember(selected, options, defaultTarget) {
        when (selected) {
            InstallTarget.Default -> defaultTarget
            InstallTarget.Internal -> InstallTarget.Internal
            is InstallTarget.External ->
                if (options.any { it.path == selected.root }) selected else defaultTarget
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.install_storage_volume),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 4.dp),
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { option ->
                val target: InstallTarget =
                    if (option.path == null) InstallTarget.Internal
                    else InstallTarget.External(requireNotNull(option.path))
                VolumeChip(
                    option = option,
                    isDefault = target == defaultTarget,
                    isSelected = target == effective,
                    onClick = { onSelected(target) },
                )
            }
        }
    }
}

@Composable
private fun VolumeChip(
    option: VolumeOption,
    isDefault: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RingButton(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            contentColor = if (isSelected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Text(
            text = if (isDefault) {
                option.label + " " + stringResource(R.string.install_storage_volume_default)
            } else {
                option.label
            },
        )
    }
}
