package app.gamenative.ui.screen.library.appscreen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Update
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.gamenative.NetworkMonitor
import app.gamenative.R
import app.gamenative.ui.component.ActionHintChip
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.ComponentUpdates
import app.gamenative.utils.ContainerUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Offers this game's container the newer Proton / FEX / Box64 builds; [eligible] = installed, not running, not downloading. */
@Composable
internal fun ComponentUpdateChip(
    appId: String,
    gameId: Int,
    eligible: Boolean,
    refreshKey: Any?,
    playFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var pending by remember(appId) { mutableStateOf<List<ComponentUpdates.PendingUpdate>>(emptyList()) }
    var updating by remember(appId) { mutableStateOf(false) }
    var written by remember(appId) { mutableStateOf(0) }
    val online by NetworkMonitor.hasInternet.collectAsState()

    // Re-read after a write too: a check started while the install ran may have read the old builds
    LaunchedEffect(appId, eligible, refreshKey, online, written) {
        pending = if (!eligible || !online) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    if (!ContainerUtils.hasContainer(context, appId)) {
                        emptyList()
                    } else {
                        ComponentUpdates.pendingFor(context, ContainerUtils.getContainer(context, appId))
                    }
                }.onFailure { Timber.w(it, "Component update check failed for $appId") }.getOrDefault(emptyList())
            }
        }
    }
    if (ComponentUpdates.shown(online, pending).isEmpty()) return

    ActionHintChip(
        icon = Icons.Default.Update,
        text = stringResource(R.string.component_update_title),
        modifier = modifier,
        enabled = !updating,
        onClick = {
            if (updating) return@ActionHintChip
            updating = true
            // Not tied to the page: leaving mid-download still ends in the write, or in nothing when the install fails
            CoroutineScope(Dispatchers.Main.immediate).launch {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        runCatching {
                            ComponentUpdates.update(context, ContainerUtils.getContainer(context, appId)) { config ->
                                installMissingComponentsForConfig(
                                    context = context,
                                    gameId = gameId,
                                    configJson = config,
                                    matchType = "exact_gpu_match",
                                    preserveConfigValues = true,
                                    reportInstalled = false,
                                )
                            }
                        }.onFailure { Timber.w(it, "Component update failed for $appId") }.getOrDefault(emptyList())
                    }
                    if (updated.isNotEmpty()) {
                        runCatching { playFocusRequester.requestFocus() }
                        pending = emptyList()
                        written++
                        SnackbarManager.show(context.getString(R.string.component_update_done))
                    }
                } finally {
                    updating = false
                }
            }
        },
    )
}
