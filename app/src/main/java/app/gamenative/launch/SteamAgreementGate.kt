package app.gamenative.launch

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.service.SteamService
import app.gamenative.service.epic.EpicService
import java.util.Locale
import app.gamenative.ui.component.dialog.SteamAgreementDialog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

object SteamAgreementGate {

    private const val SSA_URL = "https://store.steampowered.com/subscriber_agreement/"
    private const val SSA_CHECK_TIMEOUT_MS = 5_000L
    private const val EPIC_CHECK_TIMEOUT_MS = 8_000L

    private class Request(
        val title: String,
        val url: String,
        val message: String?,
        val result: CompletableDeferred<Boolean>,
    )

    private val lock = Mutex()

    @Volatile
    private var ssaHandledFor = 0L

    private var request by mutableStateOf<Request?>(null)

    suspend fun confirm(
        context: Context,
        appId: Int,
        isOffline: Boolean,
        setLoadingDialogVisible: (Boolean) -> Unit,
    ): Boolean = lock.withLock {
        val steamId = PrefManager.steamUserSteamId64
        if (ssaHandledFor != steamId && !isOffline && SteamService.isConnected && SteamService.isLoggedIn) {
            val state = withTimeoutOrNull(SSA_CHECK_TIMEOUT_MS) { SteamService.getSteamAgreementState() }
            if (state != null && !state.needsAcceptance) {
                ssaHandledFor = steamId
            } else if (state != null) {
                setLoadingDialogVisible(false)
                if (!ask(context.getString(R.string.steam_agreement_ssa_title), SSA_URL)) return@withLock false
                setLoadingDialogVisible(true)
                if (SteamService.acceptSteamAgreement()) {
                    ssaHandledFor = steamId
                } else {
                    Timber.w("Steam Subscriber Agreement acceptance failed, continuing launch")
                }
            }
        }

        val app = SteamService.getAppInfoOf(appId) ?: return@withLock true
        val pending = PrefManager.getPendingSteamEulas(app)
        if (pending.isEmpty()) return@withLock true
        setLoadingDialogVisible(false)
        for (eula in pending) {
            val title = eula.name.ifBlank { context.getString(R.string.steam_agreement_eula_title) }
            if (!ask(title, eula.url)) return@withLock false
            PrefManager.markSteamEulasAccepted(listOf(eula))
        }
        setLoadingDialogVisible(true)
        true
    }

    /** The game's Epic license agreements, which the Epic launcher asks for before a launch. */
    suspend fun confirmEpic(
        context: Context,
        appId: Int,
        isOffline: Boolean,
        setLoadingDialogVisible: (Boolean) -> Unit,
    ): Boolean = lock.withLock {
        if (isOffline) return@withLock true
        val manager = EpicService.getInstance()?.epicManager ?: return@withLock true
        val game = manager.getGameById(appId) ?: return@withLock true
        val pending = withTimeoutOrNull(EPIC_CHECK_TIMEOUT_MS) {
            manager.pendingEulas(context, game, Locale.getDefault().language)
        }.orEmpty()
        if (pending.isEmpty()) return@withLock true
        setLoadingDialogVisible(false)
        for (eula in pending) {
            val title = eula.title.ifBlank { context.getString(R.string.steam_agreement_eula_title) }
            if (!ask(title, eula.url, context.getString(R.string.epic_agreement_message))) return@withLock false
            if (!manager.acceptEula(context, eula)) Timber.w("Epic agreement ${eula.key} acceptance failed, continuing launch")
        }
        setLoadingDialogVisible(true)
        true
    }

    private suspend fun ask(title: String, url: String, message: String? = null): Boolean {
        val result = CompletableDeferred<Boolean>()
        request = Request(title, url, message, result)
        return try {
            result.await()
        } finally {
            request = null
        }
    }

    @Composable
    fun Prompt() {
        val current = request ?: return
        key(current) {
            SteamAgreementDialog(
                title = current.title,
                url = current.url,
                message = current.message ?: stringResource(R.string.steam_agreement_message),
                onAccept = { current.result.complete(true) },
                onDecline = { current.result.complete(false) },
            )
        }
    }
}
