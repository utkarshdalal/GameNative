package app.gamenative.ui.component.dialog

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.gamenative.R
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.importCoverImages
import app.gamenative.utils.replaceCoverImage
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CoverPicker(folder: File, onImagesChanged: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }

    fun importImages(uris: List<Uri>, useNames: Boolean) {
        if (uris.isEmpty() || saving) return
        saving = true
        scope.launch {
            try {
                val (changed, complete) = withContext(Dispatchers.IO) {
                    val images = uris.map { uri ->
                        val name = if (useNames) runCatching {
                            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        }.getOrNull() else null
                        name to uri
                    }
                    var changed = false
                    val complete = importCoverImages(images) { uri, slot ->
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
                    changed to complete
                }
                if (changed) onImagesChanged()
                if (!complete) SnackbarManager.show(context.getString(R.string.container_image_import_error))
            } finally {
                saving = false
            }
        }
    }

    val pickCover = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        uri?.let { importImages(listOf(it), useNames = false) }
    }
    val pickImages = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
        importImages(uris, useNames = true)
    }
    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            enabled = !saving,
            onClick = { pickCover.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
        ) {
            Text(stringResource(R.string.container_choose_cover))
        }
        OutlinedButton(
            enabled = !saving,
            onClick = { pickImages.launch(arrayOf("image/png", "image/jpeg", "image/webp")) },
        ) {
            Text(stringResource(R.string.container_choose_images))
        }
    }
}
