package app.gamenative.ui.component.dialog

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.gamenative.R
import app.gamenative.ui.component.NoExtractOutlinedTextField
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.GameMetadata
import app.gamenative.utils.GameMetadataManager
import app.gamenative.utils.importCoverImages
import app.gamenative.utils.replaceCoverImage
import com.alorma.compose.settings.ui.SettingsGroup
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CustomGameCoverConfig(
    val folder: File,
    private val context: Context,
    private val scope: CoroutineScope,
    val onChanged: () -> Unit,
) {
    private var savedName by mutableStateOf(GameMetadataManager.read(folder)?.customName.orEmpty())
    var name by mutableStateOf(savedName)
    var savingName by mutableStateOf(false)
        private set
    val hasNameChange get() = name.trim() != savedName

    fun saveName(onSaved: () -> Unit, onFailed: () -> Unit = {}) {
        if (!hasNameChange) {
            onSaved()
            return
        }
        if (savingName) {
            onFailed()
            return
        }
        savingName = true
        val newName = name.trim()
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val metadata = GameMetadataManager.read(folder) ?: return@withContext false
                    GameMetadataManager.write(folder, GameMetadata(metadata.appId, customName = newName))
                }
                if (saved) {
                    savedName = newName
                    onChanged()
                    onSaved()
                } else {
                    SnackbarManager.show(context.getString(R.string.container_custom_name_error))
                    onFailed()
                }
            } finally {
                savingName = false
            }
        }
    }

    fun saveHtml5(save: (onComplete: () -> Unit) -> Unit): (onComplete: () -> Unit) -> Unit =
        { onComplete -> saveName({ save(onComplete) }, onComplete) }
}

@Composable
internal fun rememberCustomGameCoverConfig(folder: File?, onChanged: () -> Unit): CustomGameCoverConfig? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val callback by rememberUpdatedState(onChanged)
    return remember(folder) { folder?.let { CustomGameCoverConfig(it, context, scope) { callback() } } }
}

@Composable
internal fun CustomGameNameAndCover(config: CustomGameCoverConfig) {
    SettingsGroup {
        Text(
            text = stringResource(R.string.container_overview),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            // The field reserves extra space above its outline for the floating label.
            verticalAlignment = Alignment.Bottom,
        ) {
            CoverPicker(config.folder, config.onChanged)
            NoExtractOutlinedTextField(
                modifier = Modifier.weight(1f),
                value = config.name,
                onValueChange = { config.name = it },
                placeholder = { Text(config.folder.name) },
                label = { Text(stringResource(R.string.container_custom_name)) },
                enabled = !config.savingName,
                singleLine = true,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CoverPicker(folder: File, onImagesChanged: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var isDropdownExpanded by remember { mutableStateOf(false) }
    var showImageTypes by remember { mutableStateOf(false) }

    fun importImages(uris: List<Uri>, containerCustomCoverType: Int) {
        if (uris.isEmpty() || saving) return
        saving = true
        scope.launch {
            try {
                val (changed, complete) = withContext(Dispatchers.IO) {
                    val selectedUris = if (containerCustomCoverType == 1) uris.take(1) else uris.distinct()
                    val images = selectedUris.map { uri ->
                        val name = if (containerCustomCoverType == 2) runCatching {
                            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        }.getOrNull() else null
                        name to uri
                    }
                    var changed = false
                    val complete = importCoverImages(images, containerCustomCoverType) { uri, slot ->
                        val saved = try {
                            replaceCoverImage(folder, slot) { resolver.openInputStream(uri) }
                        } catch (_: IOException) {
                            false
                        } catch (_: SecurityException) {
                            false
                        } catch (_: IllegalArgumentException) {
                            false
                        }
                        changed = changed || saved
                        saved
                    }
                    val modeSaved = !changed || GameMetadataManager.read(folder)?.let { metadata ->
                        GameMetadataManager.write(folder, GameMetadata(metadata.appId, containerCustomCoverType = containerCustomCoverType))
                    } == true
                    changed to (complete && modeSaved)
                }
                if (changed) onImagesChanged()
                if (!complete) SnackbarManager.show(context.getString(R.string.container_image_import_error))
            } finally {
                saving = false
            }
        }
    }

    val pickCover = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        // Exclusively use one image.
        uri?.let { importImages(listOf(it), containerCustomCoverType = 1) }
    }
    val pickImages = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
        // Pick multiple image types, with one possible fallback.
        importImages(uris, containerCustomCoverType = 2)
    }
    Box {
        OutlinedButton(
            enabled = !saving,
            onClick = { isDropdownExpanded = true },
            modifier = Modifier.size(OutlinedTextFieldDefaults.MinHeight),
            shape = OutlinedTextFieldDefaults.shape,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = TopAppBarDefaults.topAppBarColors().actionIconContentColor,
            ),
            border = BorderStroke(
                OutlinedTextFieldDefaults.UnfocusedBorderThickness,
                OutlinedTextFieldDefaults.colors().unfocusedIndicatorColor,
            ),
            contentPadding = PaddingValues(0.dp),
        ) {
            Icon(Icons.Default.Collections, contentDescription = stringResource(R.string.container_cover))
        }
        DropdownMenu(expanded = isDropdownExpanded, onDismissRequest = { isDropdownExpanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.container_choose_cover)) },
                leadingIcon = { Icon(Icons.Default.Collections, contentDescription = null) },
                onClick = {
                    isDropdownExpanded = false
                    pickCover.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.container_choose_images)) },
                leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) },
                onClick = {
                    isDropdownExpanded = false
                    pickImages.launch(arrayOf("image/png", "image/jpeg", "image/webp"))
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.container_option_image_types)) },
                leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                onClick = {
                    isDropdownExpanded = false
                    showImageTypes = true
                },
            )
        }
    }
    MessageDialog(
        visible = showImageTypes,
        title = stringResource(R.string.container_option_image_types),
        message = stringResource(R.string.container_dialog_image),
        confirmBtnText = stringResource(R.string.ok),
        onDismissRequest = { showImageTypes = false },
        onConfirmClick = { showImageTypes = false },
    )
}
