package app.gamenative.ui.component.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.gamenative.R
import app.gamenative.launch.AnticheatGate
import app.gamenative.ui.component.RingButton
import app.gamenative.ui.component.RingCheckbox
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedDialogSurface
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnticheatWarningDialog(onChoice: (AnticheatGate.Choice) -> Unit) {
    var accepted by rememberSaveable { mutableStateOf(false) }
    Dialog(
        onDismissRequest = { onChoice(AnticheatGate.Choice.CANCEL) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
        ),
    ) {
        ThemedDialogSurface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .wrapContentHeight(),
            shape = RoundedCornerShape(20.dp),
            color = PluviaTheme.colors.surfaceElevated,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                // the text and the checkbox scroll on a small screen; the buttons stay in view
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = stringResource(R.string.anticheat_warning_title),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Text(
                        text = stringResource(R.string.anticheat_warning_message),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )

                    val checkboxFocusRequester = remember { FocusRequester() }
                    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
                    LaunchedEffect(isWindowFocused) {
                        if (isWindowFocused) {
                            delay(100)
                            runCatching { checkboxFocusRequester.requestFocus() }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RingCheckbox(
                            checked = accepted,
                            onCheckedChange = { accepted = it },
                            modifier = Modifier.focusRequester(checkboxFocusRequester),
                        )
                        Text(
                            text = stringResource(R.string.anticheat_warning_accept),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    RingTextButton(onClick = { onChoice(AnticheatGate.Choice.CANCEL) }) {
                        Text(stringResource(R.string.cancel))
                    }
                    RingTextButton(
                        onClick = { onChoice(AnticheatGate.Choice.PLAY_WITHOUT) },
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text(stringResource(R.string.anticheat_warning_play_without))
                    }
                    RingButton(
                        onClick = { onChoice(AnticheatGate.Choice.PLAY) },
                        enabled = accepted,
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text(stringResource(R.string.run_app))
                    }
                }
            }
        }
    }
}
