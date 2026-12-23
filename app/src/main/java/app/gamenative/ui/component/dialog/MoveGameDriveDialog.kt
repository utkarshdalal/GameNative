package app.gamenative.ui.component.dialog

import androidx.compose.foundation.background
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.ContainerStorageManager
import app.gamenative.utils.FormatUtils
import app.gamenative.utils.InstallVolumes
import app.gamenative.utils.VolumeOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Wraps the lookup outcome so "still loading" (null) is distinguishable from "not found". */
private class EntryLookupResult(val entry: ContainerStorageManager.Entry?)

/**
 * Drive selector for moving a game container to another drive.
 *
 * Opens instantly: the frame, title and subtitle render immediately while the game's
 * container entry, the volume options and the free-space stats load in the background.
 *
 * Volume convention: null = internal drive, non-null = external install root.
 *
 * @param gameName Display name of the game being moved.
 * @param appId Container id of the game (e.g. `STEAM_730`), used to resolve its entry.
 * @param onMove Called with the resolved entry and the selected volume (null = internal).
 * @param onDismiss Called when the dialog is dismissed without moving.
 * @param preloadedEntry Optional entry the caller already holds (settings flow, which
 * runs a full inventory). When provided, no lookup is performed.
 */
@Composable
fun MoveGameDriveDialog(
    gameName: String,
    appId: String,
    onMove: (ContainerStorageManager.Entry, String?) -> Unit,
    onDismiss: () -> Unit,
    preloadedEntry: ContainerStorageManager.Entry? = null,
) {
    val context = LocalContext.current

    // Resolved in the background with a cheap single-entry lookup (no full-storage
    // inventory, no recursive size walk). Skipped entirely when the caller already
    // holds the entry.
    val entryResult by produceState<EntryLookupResult?>(
        initialValue = preloadedEntry?.let { EntryLookupResult(it) },
        key1 = appId,
        key2 = preloadedEntry,
    ) {
        if (preloadedEntry == null) {
            value = EntryLookupResult(ContainerStorageManager.findEntryForGame(context, appId))
        }
    }
    val entry = entryResult?.entry
    val options by produceState<List<VolumeOption>>(
        initialValue = emptyList(),
        context,
    ) {
        value = withContext(Dispatchers.IO) { InstallVolumes.options(context) }
    }
    val freeSpace = remember { mutableStateMapOf<String?, Long>() }
    var freeSpaceReady by remember(appId) { mutableStateOf(false) }
    LaunchedEffect(options) {
        if (options.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                for (option in options) {
                    freeSpace[option.path] = InstallVolumes.availableBytes(context, option.path)
                }
            }
            freeSpaceReady = true
        }
    }

    val currentVolume = entry?.installPath?.let { installPath ->
        InstallVolumes.rootContainingPath(options.map { it.path }, installPath)
    }
    val gameSizeBytes = entry?.gameInstallSizeBytes

    fun VolumeOption.isMovable(): Boolean {
        if (path == currentVolume) return false
        val free = freeSpace[path] ?: return true
        return gameSizeBytes == null || free >= gameSizeBytes
    }

    // null + !selectionInitialized means "not selected yet" (null is a valid
    // selection: the internal drive).
    var selectedOption by remember(appId) { mutableStateOf<VolumeOption?>(null) }
    var selectionInitialized by remember(appId) { mutableStateOf(false) }
    // Pre-select the first target that can actually fit the game, once everything is
    // known, so the Move button is usable in one press.
    LaunchedEffect(options, entry, freeSpaceReady) {
        if (!selectionInitialized && options.isNotEmpty() && entry != null && freeSpaceReady) {
            selectedOption = options.firstOrNull { it.isMovable() }
            selectionInitialized = true
        }
    }

    // Entry lookup finished and found nothing: surface why, then close.
    LaunchedEffect(entryResult) {
        val result = entryResult
        if (result != null && result.entry == null) {
            SnackbarManager.show(context.getString(R.string.move_game_not_installed))
            onDismiss()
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
                    if (gameSizeBytes != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.move_game_size, FormatUtils.formatBytes(gameSizeBytes)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    if (options.isEmpty() || entry == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.height(24.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(R.string.move_game_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        options.forEach { option ->
                            val isCurrent = option.path == currentVolume
                            val free = freeSpace[option.path]
                            val insufficient = !isCurrent &&
                                free != null &&
                                gameSizeBytes != null &&
                                free < gameSizeBytes
                            // Disable rows until the free-space check has completed, so a
                            // destination can't be picked before we know it has room
                            // (StorageUtils.moveDirectory is not transactional).
                            val rowEnabled = freeSpaceReady && !isCurrent && !insufficient
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .selectable(
                                        selected = selectionInitialized && selectedOption?.path == option.path,
                                        enabled = rowEnabled,
                                        role = Role.RadioButton,
                                        onClick = {
                                            selectedOption = option
                                            selectionInitialized = true
                                        },
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selectionInitialized && selectedOption?.path == option.path,
                                    enabled = rowEnabled,
                                    onClick = {
                                        selectedOption = option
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
                                        insufficient -> free?.let {
                                            stringResource(
                                                R.string.move_game_not_enough_space,
                                                FormatUtils.formatBytes(it),
                                            )
                                        }.orEmpty()
                                        else -> free?.let {
                                            stringResource(R.string.move_game_free_space, FormatUtils.formatBytes(it))
                                        } ?: ""
                                    }
                                    if (caption.isNotBlank()) {
                                        Text(
                                            text = caption,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (insufficient) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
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
                        val selectedPath = selectedOption?.path
                        // null path == internal destination (valid); require the option to
                        // exist, the capacity check to be complete, and enough free space.
                        val selectedFree = freeSpace[selectedPath]
                        val selectedMovable = selectedFree != null &&
                            (gameSizeBytes == null || selectedFree >= gameSizeBytes)
                        RingFilledTonalButton(
                            onClick = {
                                entry?.let { onMove(it, selectedPath) }
                            },
                            enabled = selectionInitialized && freeSpaceReady &&
                                selectedOption != null && selectedPath != currentVolume &&
                                selectedMovable,
                        ) {
                            Text(stringResource(R.string.move_game_confirm))
                        }
                    }
                }
            }
        }
    }
}
