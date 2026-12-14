package app.gamenative.ui.screen.xserver

import android.content.Context
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.gamenative.PluviaApp
import app.gamenative.service.GameKeyboardRequestWatcher
import app.gamenative.service.SteamHostKeyboardRequest
import app.gamenative.ui.component.dialog.GameTextInputDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val IME_CHECK_INTERVAL_MS = 250L
private const val CLOSE_RETRY_INTERVAL_MS = 1_000L
private const val KEYBOARD_OPENED_EVENT = "onscreen_keyboard_opened_for_game_request"

/**
 * Opens the on-screen keyboard or a text prompt when the game asks for one, and reports back when the
 * player closes it. Kept out of [XServerScreen], which sits at the dex register limit.
 */
@Composable
internal fun GameKeyboardRequestHost(
    ui: XServerScreenState,
    view: View,
    showSoftKeyboard: (View, String) -> Unit,
) {
    val request = GameKeyboardRequestWatcher.request
    val scope = rememberCoroutineScope()
    // The floating request already acted on, so a keyboard the player closed is not reopened for it.
    var handledFloatingSeq by remember { mutableLongStateOf(-1L) }
    // The floating request whose keyboard is being watched for the player closing it.
    var watchedSeq by remember { mutableStateOf<Long?>(null) }
    // A closed keyboard not yet reported to the game.
    var pendingCloseSeq by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(request, ui.showQuickMenu, PluviaApp.isOverlayPaused) {
        when (request) {
            is SteamHostKeyboardRequest.Floating -> {
                if (request.seq == handledFloatingSeq) return@LaunchedEffect
                if (watchedSeq != null) {
                    // a new request while the keyboard is still up for the previous one: keep it up
                    handledFloatingSeq = request.seq
                    watchedSeq = request.seq
                    return@LaunchedEffect
                }
                if (ui.showQuickMenu || PluviaApp.isOverlayPaused) return@LaunchedEffect
                handledFloatingSeq = request.seq
                watchedSeq = request.seq
                if (!view.isImeVisible()) {
                    GameKeyboardRequestWatcher.keyboardOpenedForGame = true
                    showSoftKeyboard(view, KEYBOARD_OPENED_EVENT)
                }
            }
            is SteamHostKeyboardRequest.Idle -> {
                if (watchedSeq == null) return@LaunchedEffect
                watchedSeq = null
                if (GameKeyboardRequestWatcher.keyboardOpenedForGame) {
                    GameKeyboardRequestWatcher.keyboardOpenedForGame = false
                    hideSoftKeyboard(view, ui)
                }
            }
            // the prompt's own text field takes the keyboard
            is SteamHostKeyboardRequest.Modal -> {
                watchedSeq = null
                GameKeyboardRequestWatcher.keyboardOpenedForGame = false
            }
            null -> Unit
        }
    }

    val watched = watchedSeq
    LaunchedEffect(watched) {
        if (watched == null) return@LaunchedEffect
        // the keyboard opens after a delay, so only a keyboard seen up can count as closed
        var seenVisible = false
        while (true) {
            delay(IME_CHECK_INTERVAL_MS)
            if (view.isImeVisible()) {
                seenVisible = true
            } else if (seenVisible) {
                break
            }
        }
        GameKeyboardRequestWatcher.keyboardOpenedForGame = false
        pendingCloseSeq = watched
        watchedSeq = null
    }

    // reported once the game runs: a suspended host cannot take it, and this must not resume the game
    val pendingClose = pendingCloseSeq
    LaunchedEffect(pendingClose, PluviaApp.isOverlayPaused) {
        if (pendingClose == null || PluviaApp.isOverlayPaused) return@LaunchedEffect
        while (true) {
            val current = GameKeyboardRequestWatcher.request
            if (current is SteamHostKeyboardRequest.Idle || (current != null && current.seq != pendingClose)) break
            if (GameKeyboardRequestWatcher.close(pendingClose, resumeGame = false)) break
            delay(CLOSE_RETRY_INTERVAL_MS)
        }
        pendingCloseSeq = null
    }

    val modal = request as? SteamHostKeyboardRequest.Modal ?: return
    var sending by remember(modal.seq) { mutableStateOf(false) }
    GameTextInputDialog(
        request = modal,
        sending = sending,
        onSubmit = { text ->
            sending = true
            scope.launch {
                GameKeyboardRequestWatcher.submitText(modal.seq, text)
                sending = false
            }
        },
        onCancel = {
            scope.launch { GameKeyboardRequestWatcher.close(modal.seq) }
        },
    )
}

private fun View.isImeVisible(): Boolean =
    ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true

private fun hideSoftKeyboard(view: View, ui: XServerScreenState) {
    ui.imeInputReceiver?.hideKeyboard()
    view.post {
        if (Build.VERSION.SDK_INT >= 30) {
            view.windowInsetsController?.hide(WindowInsets.Type.ime())
        } else {
            val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            if (view.windowToken != null) imm.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }
}
