package app.gamenative.launch

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.gamenative.data.GameSource
import app.gamenative.service.SteamService
import app.gamenative.ui.component.dialog.AnticheatWarningDialog
import app.gamenative.utils.IntentLaunchManager
import app.gamenative.utils.launchdependencies.BionicSteamAssetsDependency
import com.winlator.container.Container
import com.winlator.container.ContainerManager
import com.winlator.xenvironment.components.LinuxFexHybrid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Asks once per game before a launch in the x86-64 mode; the mode stays off until the user accepts.
 * A switch that a known config turned on is only an offer: when the container cannot use the mode,
 * the launch goes on without it and without the question.
 */
object AnticheatGate {

    enum class Choice { PLAY, PLAY_WITHOUT, CANCEL }

    private val lock = Mutex()

    private var request by mutableStateOf<CompletableDeferred<Choice>?>(null)

    /** False when the user cancelled the launch. */
    suspend fun confirm(
        context: Context,
        container: Container,
        gameSource: GameSource,
        temporaryOverride: Boolean,
        setLoadingDialogVisible: (Boolean) -> Unit,
    ): Boolean = lock.withLock {
        if (!needsAnswer(container.isEnableAnticheat, container.isAnticheatAccepted)) return@withLock true
        if (!container.isAnticheatUserSet && !canUse(context, container, gameSource)) {
            Timber.tag("AnticheatGate").i("%s cannot use the x86-64 mode; launching without it", container.id)
            return@withLock true
        }

        setLoadingDialogVisible(false)
        val choice = ask()
        if (choice == Choice.CANCEL) return@withLock false

        store(container, choice)
        if (temporaryOverride) {
            // the launch container holds the intent's settings in memory only; the answer goes to the stored one
            ContainerManager(context).getContainerById(container.id)?.let {
                store(it, choice)
                it.saveData()
            }
            IntentLaunchManager.getOriginalConfig(container.id)?.let {
                IntentLaunchManager.setOriginalConfig(
                    container.id,
                    it.copy(enableAnticheat = container.isEnableAnticheat, anticheatUserSet = true),
                )
            }
        } else {
            container.saveData()
        }
        setLoadingDialogVisible(true)
        true
    }

    private fun store(container: Container, choice: Choice) {
        val wasOn = container.isAnticheatEnabled
        container.isEnableAnticheat = choice == Choice.PLAY
        container.isAnticheatUserSet = true
        if (choice == Choice.PLAY) container.setAnticheatAccepted()
        if (wasOn != container.isAnticheatEnabled) container.setNeedsUnpacking(true)
    }

    internal fun needsAnswer(switchOn: Boolean, accepted: Boolean): Boolean = switchOn && !accepted

    private fun canUse(context: Context, container: Container, gameSource: GameSource): Boolean {
        if (gameSource != GameSource.STEAM && gameSource != GameSource.EPIC) return false
        if (!container.containerVariant.equals(Container.BIONIC, ignoreCase = true)) return false
        if (!container.wineVersion.contains("arm64ec", ignoreCase = true)) return false
        if (!LinuxFexHybrid.isSupportedProton(BionicSteamAssetsDependency.wineInstallDir(context, container))) return false
        return gameSource == GameSource.EPIC || SteamService.isLoggedIn ||
            LinuxFexHybrid.AC_RUNTIME_APP_IDS.all { LinuxFexHybrid.isAcRuntimeComplete(LinuxFexHybrid.acRuntimeDir(context.filesDir, it)) }
    }

    private suspend fun ask(): Choice {
        val result = CompletableDeferred<Choice>()
        request = result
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
            AnticheatWarningDialog(onChoice = { current.complete(it) })
        }
    }
}
