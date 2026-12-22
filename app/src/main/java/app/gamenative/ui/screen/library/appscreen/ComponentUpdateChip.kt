package app.gamenative.ui.screen.library.appscreen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Upgrade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.gamenative.R
import app.gamenative.ui.component.ActionHintChip
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.ComponentUpdates
import app.gamenative.utils.ComponentUpdates.Component
import app.gamenative.utils.ContainerUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Offers this game's container the newer Proton / FEX / Box64 builds; [eligible] = installed, not running, not downloading. */
@Composable
internal fun ComponentUpdateChip(
    appId: String,
    eligible: Boolean,
    refreshKey: Any?,
    playFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(appId) { mutableStateOf<List<ComponentUpdates.PendingUpdate>>(emptyList()) }
    var updating by remember(appId) { mutableStateOf(false) }

    LaunchedEffect(appId, eligible, refreshKey) {
        pending = if (!eligible) {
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
    if (pending.isEmpty()) return

    val components = pending.map { it.component }.toSet()
    val subtitle = when {
        Component.PROTON in components && Component.FEXCORE in components -> R.string.component_update_proton_fex
        Component.PROTON in components && Component.BOX64 in components -> R.string.component_update_proton_box64
        Component.PROTON in components -> R.string.component_update_proton
        Component.FEXCORE in components -> R.string.component_update_fex
        else -> R.string.component_update_box64
    }

    ActionHintChip(
        icon = Icons.Default.Upgrade,
        text = stringResource(R.string.component_update_title),
        subtitle = stringResource(subtitle),
        modifier = modifier,
        enabled = !updating,
        onClick = {
            updating = true
            scope.launch {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        runCatching {
                            ComponentUpdates.update(context, ContainerUtils.getContainer(context, appId))
                        }.onFailure { Timber.w(it, "Component update failed for $appId") }.getOrDefault(emptyList())
                    }
                    runCatching { playFocusRequester.requestFocus() }
                    pending = emptyList()
                    if (updated.isNotEmpty()) SnackbarManager.show(context.getString(R.string.component_update_done))
                } finally {
                    updating = false
                }
            }
        },
    )
}
