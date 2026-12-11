package app.gamenative.ui.component.dialog

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.window.DialogProperties
import app.gamenative.R
import app.gamenative.service.SteamHostKeyboardProtocol
import app.gamenative.service.SteamHostKeyboardRequest
import app.gamenative.ui.component.NoExtractOutlinedTextField
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.theme.DialogDefaultFocus
import app.gamenative.ui.theme.MenuColorScope
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedAlertDialog
import kotlinx.coroutines.delay

/** The text prompt a game opened through Steam: the player's text goes back to the game as a whole. */
@Composable
fun GameTextInputDialog(
    request: SteamHostKeyboardRequest.Modal,
    sending: Boolean,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by rememberSaveable(request.seq) {
        mutableStateOf(SteamHostKeyboardProtocol.limitLength(request.existingText, request.maxChars))
    }
    val focusRequester = remember(request.seq) { FocusRequester() }
    val title = request.description.ifBlank { stringResource(R.string.game_text_input_title) }
    val submit = { if (!sending) onSubmit(text) }

    MenuColorScope {
    ThemedAlertDialog(
        onDismissRequest = onCancel,
        containerColor = PluviaTheme.dialogContainerColor,
        properties = DialogProperties(dismissOnClickOutside = false),
        defaultFocus = DialogDefaultFocus.None,
        title = { Text(title) },
        text = {
            NoExtractOutlinedTextField(
                value = text,
                onValueChange = { text = SteamHostKeyboardProtocol.limitLength(it, request.maxChars) },
                singleLine = !request.isMultiLine,
                minLines = if (request.isMultiLine) 3 else 1,
                visualTransformation = if (request.isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (request.isPassword) KeyboardType.Password else KeyboardType.Text,
                    imeAction = if (request.isMultiLine) ImeAction.Default else ImeAction.Done,
                ),
                keyboardActions = if (request.isMultiLine) null else KeyboardActions(onDone = { submit() }),
                supportingText = if (request.maxChars > 0) {
                    { Text("${SteamHostKeyboardProtocol.length(text)} / ${request.maxChars}") }
                } else {
                    null
                },
                showKeyboardOnFocus = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
            // the field lives in the dialog's own window: focus it once that window has focus
            var focused by remember(request.seq) { mutableStateOf(false) }
            val isWindowFocused = LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(isWindowFocused) {
                if (isWindowFocused && !focused) {
                    delay(100)
                    focused = runCatching { focusRequester.requestFocus() }.isSuccess
                }
            }
        },
        confirmButton = {
            RingTextButton(enabled = !sending, onClick = submit) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            RingTextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        },
    )
    }
}
