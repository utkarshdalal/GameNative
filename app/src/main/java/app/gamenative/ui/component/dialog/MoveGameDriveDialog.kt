package app.gamenative.ui.component.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.gamenative.R
import app.gamenative.ui.component.RingFilledTonalButton
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.component.focusOnOpen
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedDialogSurface
import app.gamenative.utils.FormatUtils
import app.gamenative.utils.InstallVolumes
import app.gamenative.utils.VolumeOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Drive selector for moving a game container to another drive.
 *
 * Volume convention: null = internal drive, non-null = external install root.
 *
 * @param gameName Display name of the game being moved.
 * @param currentVolume Current install volume, null when the game is on internal storage.
 * @param onMove Called with the selected volume, null for internal storage.
 * @param onDismiss Called when the dialog is dismissed without moving.
 */
@Composable
fun MoveGameDriveDialog(
    gameName: String,
    currentVolume: String?,
    onMove: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val options by produceState(initialValue = emptyList<VolumeOption>()) {
        value = withContext(Dispatchers.IO) { InstallVolumes.options(context) }
    }
    val freeSpace = remember { mutableStateOf(emptyMap<String?, Long>()) }
    LaunchedEffect(options) {
        if (options.isNotEmpty()) {
            freeSpace.value = withContext(Dispatchers.IO) {
                options.associate { option ->
                    option.path to InstallVolumes.availableBytes(context, option.path)
                }
            }
        }
    }
    // null + selectionInitialized == false means "not selected yet" (null is a valid
    // selection: the internal drive).
    var selected by remember { mutableStateOf<String?>(null) }
    var selectionInitialized by remember { mutableStateOf(false) }
    LaunchedEffect(options) {
        if (!selectionInitialized && options.isNotEmpty()) {
            selected = options.firstOrNull { it.path != currentVolume }?.path
            selectionInitialized = true
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .statusBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            ThemedDialogSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .focusOnOpen(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PluviaTheme.colors.surfacePanel)
                        .padding(24.dp),
                ) {
                    Text(
                        text = stringResource(R.string.move_game_dialog_title, gameName),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.move_game_dialog_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    options.forEach { option ->
                        val isCurrent = option.path == currentVolume
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable(enabled = !isCurrent) {
                                    selected = option.path
                                    selectionInitialized = true
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectionInitialized && selected == option.path,
                                enabled = !isCurrent,
                                onClick = {
                                    selected = option.path
                                    selectionInitialized = true
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                val caption = when {
                                    isCurrent -> stringResource(R.string.move_game_current)
                                    else -> freeSpace.value[option.path]?.let {
                                        stringResource(R.string.move_game_free_space, FormatUtils.formatBytes(it))
                                    } ?: ""
                                }
                                if (caption.isNotBlank()) {
                                    Text(
                                        text = caption,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        RingTextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.cancel))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        RingFilledTonalButton(
                            onClick = { onMove(selected) },
                            enabled = selectionInitialized && selected != currentVolume,
                        ) {
                            Text(stringResource(R.string.move_game_confirm))
                        }
                    }
                }
            }
        }
    }
}
