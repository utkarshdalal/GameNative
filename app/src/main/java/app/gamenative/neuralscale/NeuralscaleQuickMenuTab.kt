package app.gamenative.neuralscale

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.gamenative.R
import app.gamenative.ui.component.QuickMenuAdjustmentRow
import app.gamenative.ui.component.QuickMenuSectionHeader
import app.gamenative.ui.component.QuickMenuToggleRow
import app.gamenative.ui.component.SelectorMenuItem
import app.gamenative.ui.component.SelectorRow
import app.gamenative.ui.theme.PluviaTheme
import com.winlator.container.Container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private fun persist(container: Container?, key: String, value: String) {
    if (container == null) return
    container.putExtra(key, value)
    container.saveData()
}

@Composable
fun NeuralscaleQuickMenuTab(
    container: Container?,
    scrollState: ScrollState,
    focusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val accentColor = PluviaTheme.colors.accentPurple
    val appCtx = LocalContext.current.applicationContext
    val filesDir = appCtx.filesDir

    var backend by remember(container?.id) {
        mutableStateOf(NeuralscaleSettings.backend(container))
    }
    var npuSync by remember(container?.id) {
        mutableStateOf(NeuralscaleSettings.sync(container))
    }
    var sharpness by remember(container?.id) {
        mutableIntStateOf(NeuralscaleSettings.sharpness(container))
    }
    var spoof by remember(container?.id) {
        mutableStateOf(NeuralscaleSettings.spoof(container))
    }
    var power by remember(container?.id) {
        mutableStateOf(NeuralscaleSettings.power(container))
    }
    var ultraPerf by remember(container?.id) {
        mutableStateOf(NeuralscaleSettings.ultraPerf(container))
    }
    var antiThrottle by remember(container?.id) {
        mutableStateOf(NeuralscaleSettings.antiThrottle(container))
    }
    var spoofExpanded by remember { mutableStateOf(false) }
    var powerExpanded by remember { mutableStateOf(false) }
    var backendExpanded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<NeuralscaleSettings.Status?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            status = withContext(Dispatchers.IO) { NeuralscaleSettings.readStatus(filesDir) }
            delay(1000)
        }
    }

    fun applyLive() {
        NeuralscaleSettings.applyLive(container, filesDir, appCtx)
    }

    fun setBackend(value: String) {
        backend = value
        persist(container, NeuralscaleSettings.EXTRA_BACKEND, value)
        applyLive()
    }

    fun setSync(value: Boolean) {
        npuSync = value
        persist(
            container,
            NeuralscaleSettings.EXTRA_SYNC,
            if (value) NeuralscaleSettings.SYNC_SYNC else NeuralscaleSettings.SYNC_ASYNC,
        )
        applyLive()
    }

    fun setSharpness(value: Int) {
        sharpness = value.coerceIn(0, 100)
        persist(container, NeuralscaleSettings.EXTRA_SHARPNESS, sharpness.toString())
        applyLive()
    }

    val nsCtx = appCtx
    val gameApisCsv = NeuralscaleSettings.gameApisCsv(container)
    val screenSize = container?.screenSize
    val backendChoices = listOf(
        NeuralscaleSettings.BACKEND_OFF to stringResource(R.string.neuralscale_backend_off),
        NeuralscaleSettings.BACKEND_AUTO to stringResource(R.string.neuralscale_backend_auto),
        NeuralscaleSettings.BACKEND_FSR3_GPU to stringResource(R.string.neuralscale_backend_fsr3),
        NeuralscaleSettings.BACKEND_SGSR2_GPU to stringResource(R.string.neuralscale_backend_sgsr2),
        NeuralscaleSettings.BACKEND_GPU_LITE to stringResource(R.string.neuralscale_backend_gpu_lite),
        NeuralscaleSettings.BACKEND_GPU_FULL to stringResource(R.string.neuralscale_backend_gpu_full),
        NeuralscaleSettings.BACKEND_NPU_LITE to stringResource(R.string.neuralscale_backend_npu),
        NeuralscaleSettings.BACKEND_NPU_FULL to stringResource(R.string.neuralscale_backend_npu_full),
    )
    val offered = remember(backendChoices, gameApisCsv, screenSize) {
        backendChoices.filter {
            NeuralscaleSettings.offered(it.first, nsCtx.filesDir, gameApisCsv, screenSize)
        }
    }
    val backends = offered.map { it.first }
    val backendLabels = offered.map { it.second }
    val gameBlocked = NeuralscaleSettings.gameCanUpscale(gameApisCsv) == false
    val shownBackend = NeuralscaleSettings.serveBackendFor(backend, screenSize)
        .takeIf { it in backends }
        ?: NeuralscaleSettings.BACKEND_GPU_LITE.takeIf { it in backends }
        ?: backends.first()
    val spoofs = listOf(
        NeuralscaleSettings.SPOOF_OFF,
        NeuralscaleSettings.SPOOF_DLSS,
        NeuralscaleSettings.SPOOF_RDNA4,
    )
    val spoofLabels = listOf(
        stringResource(R.string.neuralscale_spoof_off),
        stringResource(R.string.neuralscale_spoof_dlss),
        stringResource(R.string.neuralscale_spoof_rdna4),
    )
    val powerChoices = listOf(
        NeuralscaleSettings.POWER_TURBO to stringResource(R.string.neuralscale_power_turbo),
        NeuralscaleSettings.POWER_BALANCED to stringResource(R.string.neuralscale_power_balanced),
        NeuralscaleSettings.POWER_LOW to stringResource(R.string.neuralscale_power_low),
        NeuralscaleSettings.POWER_BURST to stringResource(R.string.neuralscale_power_burst),
    )
    val powers = powerChoices.map { it.first }
    val powerLabels = powerChoices.map { it.second }

    Column(
        modifier = modifier
            .verticalScroll(scrollState)
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        QuickMenuSectionHeader(title = stringResource(R.string.neuralscale_upscaler))
        SelectorRow(
            valueText = backendLabels.getOrElse(backends.indexOf(shownBackend)) { "" },
            accentColor = accentColor,
            expanded = backendExpanded,
            onExpandedChange = { backendExpanded = it },
            focusRequester = focusRequester,
            modifier = Modifier.fillMaxWidth(),
        ) { menuFocusRequester ->
            backends.forEachIndexed { index, entry ->
                SelectorMenuItem(
                    accentColor = accentColor,
                    focusRequester = if (entry == shownBackend) menuFocusRequester else null,
                    onClick = {
                        backendExpanded = false
                        setBackend(entry)
                    },
                    text = {
                        Text(
                            text = backendLabels[index],
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                )
            }
        }

        if (gameBlocked) {
            Text(
                text = stringResource(R.string.neuralscale_no_game_api),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }

        if (NeuralscaleSettings.isNpu(shownBackend)) {
            Spacer(modifier = Modifier.height(8.dp))
            QuickMenuToggleRow(
                title = stringResource(R.string.neuralscale_sync),
                enabled = npuSync,
                onToggle = { setSync(!npuSync) },
                accentColor = accentColor,
                subtitle = stringResource(R.string.neuralscale_sync_description),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (shownBackend != NeuralscaleSettings.BACKEND_OFF) {
            Spacer(modifier = Modifier.height(8.dp))
            QuickMenuAdjustmentRow(
                title = stringResource(R.string.neuralscale_sharpness),
                valueText = sharpness.toString(),
                progress = sharpness / 100f,
                onDecrease = { setSharpness(sharpness - 5) },
                onIncrease = { setSharpness(sharpness + 5) },
                accentColor = accentColor,
            )

            if (NeuralscaleSettings.SPOOF_ENABLED) {
                Spacer(modifier = Modifier.height(8.dp))
                QuickMenuSectionHeader(title = stringResource(R.string.neuralscale_spoof))
                SelectorRow(
                    valueText = spoofLabels[spoofs.indexOf(spoof).coerceAtLeast(0)],
                    accentColor = accentColor,
                    expanded = spoofExpanded,
                    onExpandedChange = { spoofExpanded = it },
                    descriptionText = stringResource(R.string.neuralscale_next_launch),
                    modifier = Modifier.fillMaxWidth(),
                ) { menuFocusRequester ->
                    spoofs.forEachIndexed { index, entry ->
                        SelectorMenuItem(
                            accentColor = accentColor,
                            focusRequester = if (entry == spoof) menuFocusRequester else null,
                            onClick = {
                                spoofExpanded = false
                                spoof = entry
                                persist(container, NeuralscaleSettings.EXTRA_SPOOF, entry)
                            },
                            text = {
                                Text(
                                    text = spoofLabels[index],
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            },
                        )
                    }
                }
            }

            if (NeuralscaleSettings.isNpu(shownBackend)) {
                Spacer(modifier = Modifier.height(8.dp))
                QuickMenuSectionHeader(title = stringResource(R.string.neuralscale_power))
                SelectorRow(
                    valueText = powerLabels[powers.indexOf(power).coerceAtLeast(0)],
                    accentColor = accentColor,
                    expanded = powerExpanded,
                    onExpandedChange = { powerExpanded = it },
                    descriptionText = stringResource(R.string.neuralscale_next_launch),
                    modifier = Modifier.fillMaxWidth(),
                ) { menuFocusRequester ->
                    powers.forEachIndexed { index, entry ->
                        SelectorMenuItem(
                            accentColor = accentColor,
                            focusRequester = if (entry == power) menuFocusRequester else null,
                            onClick = {
                                powerExpanded = false
                                power = entry
                                persist(container, NeuralscaleSettings.EXTRA_POWER, entry)
                            },
                            text = {
                                Text(
                                    text = powerLabels[index],
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                QuickMenuToggleRow(
                    title = stringResource(R.string.neuralscale_ultraperf),
                    enabled = ultraPerf,
                    onToggle = {
                        ultraPerf = !ultraPerf
                        persist(
                            container,
                            NeuralscaleSettings.EXTRA_ULTRAPERF,
                            if (ultraPerf) "1" else "0",
                        )
                    },
                    accentColor = accentColor,
                    subtitle = stringResource(R.string.neuralscale_next_launch),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (backend == NeuralscaleSettings.BACKEND_AUTO) {
                    Spacer(modifier = Modifier.height(8.dp))
                    QuickMenuToggleRow(
                        title = stringResource(R.string.neuralscale_anti_throttle),
                        enabled = antiThrottle,
                        onToggle = {
                            antiThrottle = !antiThrottle
                            persist(
                                container,
                                NeuralscaleSettings.EXTRA_ANTI_THROTTLE,
                                if (antiThrottle) "1" else "0",
                            )
                            applyLive()
                        },
                        accentColor = accentColor,
                        subtitle = stringResource(R.string.neuralscale_anti_throttle_description),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        QuickMenuSectionHeader(title = stringResource(R.string.neuralscale_status))
        val current = status
        if (current == null) {
            Text(
                text = stringResource(R.string.neuralscale_status_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        } else {
            StatusLine(
                label = stringResource(R.string.neuralscale_status_backend),
                value = current.backendTag.ifEmpty { current.quality },
            )
            StatusLine(
                label = stringResource(R.string.neuralscale_status_frame),
                value = "${current.render} → ${current.output}",
            )
            StatusLine(
                label = stringResource(R.string.neuralscale_status_gpu),
                value = "%.2f ms".format(current.gpuUs / 1000f),
            )
            if (current.npu) {
                StatusLine(
                    label = stringResource(R.string.neuralscale_status_npu),
                    value = "%.2f ms".format(current.htpUs / 1000f),
                )
            }
            StatusLine(
                label = stringResource(R.string.neuralscale_status_dispatches),
                value = current.dispatches.toString(),
            )
            StatusLine(
                label = stringResource(R.string.neuralscale_status_reason),
                value = if (current.active) current.reason else stringResource(R.string.neuralscale_status_idle),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
