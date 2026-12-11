package app.gamenative.service

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.gamenative.PluviaApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Follows keyboard requests from a game running under the headless Steam host, so the app can open
 * the on-screen keyboard or a text prompt when the game asks for one. Runs for the whole game session.
 */
object GameKeyboardRequestWatcher {

    private const val POLL_INTERVAL_MS = 500L

    private var scope: CoroutineScope? = null

    /** The game's current request, or null before the host first answers. */
    var request by mutableStateOf<SteamHostKeyboardRequest?>(null)
        private set

    /** The last request the app answered; a poll already in flight may still report it as open. */
    @Volatile
    private var answeredSeq = -1L

    /** True while the soft keyboard is up because the game asked for it, so other UI leaves it open. */
    @Volatile
    var keyboardOpenedForGame = false

    fun start() {
        stop()
        answeredSeq = -1L
        val pollScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope = pollScope
        pollScope.launch {
            while (isActive) {
                when (val poll = SteamOverlayClient.pollKeyboardRequest()) {
                    is SteamHostKeyboardPoll.State -> withContext(Dispatchers.Main) { publish(poll.request) }
                    SteamHostKeyboardPoll.Unsupported -> {
                        Timber.i("GameKeyboardRequestWatcher: host has no keyboard requests, stopping")
                        return@launch
                    }
                    SteamHostKeyboardPoll.NoAnswer -> Unit
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        scope?.cancel()
        scope = null
        request = null
        keyboardOpenedForGame = false
    }

    /** Sends the text the player typed into the game's prompt. False when the host did not get it. */
    suspend fun submitText(seq: Long, text: String): Boolean {
        keepGameRunning()
        val ok = SteamOverlayClient.submitKeyboardText(seq, text)
        if (ok) markAnswered(seq)
        return ok
    }

    /**
     * Cancels the game's prompt, or tells it that its keyboard was closed. [resumeGame] is for a
     * player's answer only; a background report must not wake a game the menu suspended.
     */
    suspend fun close(seq: Long, resumeGame: Boolean = true): Boolean {
        if (resumeGame) keepGameRunning()
        val ok = SteamOverlayClient.closeKeyboardRequest(seq)
        if (ok) markAnswered(seq)
        return ok
    }

    private fun publish(next: SteamHostKeyboardRequest) {
        request = if (next !is SteamHostKeyboardRequest.Idle && next.seq == answeredSeq) {
            SteamHostKeyboardRequest.Idle(next.seq)
        } else {
            next
        }
    }

    private fun markAnswered(seq: Long) {
        answeredSeq = seq
        if (request?.seq == seq) request = SteamHostKeyboardRequest.Idle(seq)
    }

    /**
     * Headless Steam is a Wine process in the game's container, so a suspended game cannot take the
     * answer. Resumes it first, as the invite tab does.
     */
    private fun keepGameRunning() {
        if (!PluviaApp.isOverlayPaused) return
        PluviaApp.xEnvironment?.onResume()
        PluviaApp.isOverlayPaused = false
        PluviaApp.inputControlsView?.setGyroGameplayActive(true)
    }
}
