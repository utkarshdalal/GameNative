package app.gamenative.ui.component.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.gamenative.R
import app.gamenative.launch.BaseGameGate
import app.gamenative.ui.component.RingButton
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedDialogSurface
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BaseGameDialog(
    addOnName: String,
    baseName: String,
    state: BaseGameGate.State,
    canInstall: Boolean,
    onChoice: (BaseGameGate.Choice) -> Unit,
) {
    Dialog(
        onDismissRequest = { onChoice(BaseGameGate.Choice.CANCEL) },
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
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = stringResource(R.string.base_game_title),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Text(
                        text = if (state == BaseGameGate.State.NOT_OWNED) {
                            stringResource(R.string.base_game_not_owned_message, addOnName, baseName)
                        } else {
                            stringResource(R.string.base_game_not_installed_message, addOnName, baseName)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                val initialFocus = remember { FocusRequester() }
                val isWindowFocused = LocalWindowInfo.current.isWindowFocused
                LaunchedEffect(isWindowFocused) {
                    if (isWindowFocused) {
                        delay(100)
                        runCatching { initialFocus.requestFocus() }
                    }
                }
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    RingTextButton(
                        onClick = { onChoice(BaseGameGate.Choice.CANCEL) },
                        modifier = if (canInstall) Modifier else Modifier.focusRequester(initialFocus),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                    RingTextButton(
                        onClick = { onChoice(BaseGameGate.Choice.LAUNCH_ANYWAY) },
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text(stringResource(R.string.base_game_launch_anyway))
                    }
                    if (canInstall) {
                        RingButton(
                            onClick = { onChoice(BaseGameGate.Choice.INSTALL) },
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .focusRequester(initialFocus),
                        ) {
                            Text(stringResource(R.string.base_game_install, baseName))
                        }
                    }
                }
            }
        }
    }
}
