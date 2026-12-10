package app.gamenative.launch

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.gamenative.PluviaApp
import app.gamenative.R
import app.gamenative.events.AndroidEvent
import app.gamenative.service.SteamService
import app.gamenative.ui.component.dialog.BaseGameDialog
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import com.winlator.container.ContainerManager
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Asks before launching a Steam add-on whose base game is not installed. "Launch anyway" is
 * remembered per add-on and base, so it asks once.
 */
object BaseGameGate {

    enum class State { READY, NOT_INSTALLED, NOT_OWNED }

    enum class Choice { INSTALL, LAUNCH_ANYWAY, CANCEL }

    /** Container extra holding the base app id the user chose to launch without. */
    private const val LAUNCH_ANYWAY_EXTRA = "baseGameLaunchAnyway"

    private class Request(
        val addOnName: String,
        val baseName: String,
        val state: State,
        val canInstall: Boolean,
        val result: CompletableDeferred<Choice>,
    )

    private val lock = Mutex()

    private var request by mutableStateOf<Request?>(null)

    /** "Launch anyway" answers for containers that did not exist yet when the user answered. */
    private val pendingLaunchAnyway = ConcurrentHashMap<String, Int>()

    /** Offline, a base app with a row counts as owned: licenses may be out of date. */
    internal fun state(baseInstalled: Boolean, inLibrary: Boolean, hasBaseRow: Boolean, isOffline: Boolean): State = when {
        baseInstalled -> State.READY
        inLibrary || (isOffline && hasBaseRow) -> State.NOT_INSTALLED
        else -> State.NOT_OWNED
    }

    /** False when the launch should stop: the user cancelled or chose to install the base game. */
    suspend fun confirm(
        context: Context,
        appId: String,
        isOffline: Boolean,
        setLoadingDialogVisible: (Boolean) -> Unit,
    ): Boolean = lock.withLock {
        val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
        val app = SteamService.getAppInfoOf(gameId) ?: return@withLock true
        val baseId = BaseAppResolver.declaredBaseAppId(app) { SteamService.getAppInfoOf(it) } ?: return@withLock true
        val base = SteamService.getAppInfoOf(baseId)
        val state = state(
            baseInstalled = base != null && SteamService.isAppInstalled(baseId),
            inLibrary = SteamService.isAppInLibrary(baseId),
            hasBaseRow = base != null,
            isOffline = isOffline,
        )
        if (state == State.READY) return@withLock true
        val stored = ContainerManager(context).getContainerById(appId)?.getExtra(LAUNCH_ANYWAY_EXTRA, "")
        if (stored == baseId.toString()) return@withLock true

        setLoadingDialogVisible(false)
        val baseName = base?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.base_game_unknown_name, baseId)
        val choice = ask(app.name, baseName, state, canInstall = state == State.NOT_INSTALLED && base != null)
        when (choice) {
            Choice.CANCEL -> false
            Choice.INSTALL -> {
                withContext(Dispatchers.Main) { PluviaApp.events.emit(AndroidEvent.OpenLibraryApp(baseId)) }
                false
            }
            Choice.LAUNCH_ANYWAY -> {
                pendingLaunchAnyway[appId] = baseId
                setLoadingDialogVisible(true)
                true
            }
        }
    }

    /**
     * Stores a "Launch anyway" answer once the launch has its container. With a temporary override
     * the launch container lives in memory only, so the answer also goes to the stored one.
     */
    fun storeAnswer(context: Context, container: Container, temporaryOverride: Boolean) {
        val baseId = pendingLaunchAnyway.remove(container.id) ?: return
        container.putExtra(LAUNCH_ANYWAY_EXTRA, baseId.toString())
        if (temporaryOverride) {
            ContainerManager(context).getContainerById(container.id)?.let {
                it.putExtra(LAUNCH_ANYWAY_EXTRA, baseId.toString())
                it.saveData()
            }
        } else {
            container.saveData()
        }
    }

    private suspend fun ask(addOnName: String, baseName: String, state: State, canInstall: Boolean): Choice {
        val result = CompletableDeferred<Choice>()
        request = Request(addOnName, baseName, state, canInstall, result)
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
            BaseGameDialog(
                addOnName = current.addOnName,
                baseName = current.baseName,
                state = current.state,
                canInstall = current.canInstall,
                onChoice = { current.result.complete(it) },
            )
        }
    }
}
