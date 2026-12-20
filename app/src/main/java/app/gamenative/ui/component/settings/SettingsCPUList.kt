package app.gamenative.ui.component.settings

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.gamenative.R
import app.gamenative.powercontrol.metrics.CpuClusterKind
import app.gamenative.powercontrol.metrics.CpuClusterLayout
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.component.focusRing
import com.alorma.compose.settings.ui.base.internal.LocalSettingsGroupEnabled
import com.alorma.compose.settings.ui.base.internal.SettingsTileColors
import com.alorma.compose.settings.ui.base.internal.SettingsTileDefaults
import app.gamenative.ui.component.settings.SettingsTileScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The cores as the device groups them, fastest group first, each with its name; one unnamed group when the device
 * tells no clusters apart or its grouping does not cover every core. For display only.
 */
internal fun cpuListGroups(layout: List<CpuClusterKind>?, cpuCount: Int): List<Pair<String?, List<Int>>> {
    val all = (0 until cpuCount).toList()
    val kinds = layout.orEmpty().groupBy({ it.kind }, { it.cores }).mapValues { it.value.flatten().sorted() }
    if (kinds.size < 2 || kinds.values.flatten().sorted() != all) return listOf(null to all)
    return listOf(CpuClusterLayout.PRIME, CpuClusterLayout.BIG, CpuClusterLayout.LITTLE)
        .mapNotNull { kind -> kinds[kind]?.let { kind to it } }
}

/** [selected] with every core of [cores] added, or removed when all were selected; never left empty. */
internal fun toggleCpuGroup(selected: List<Int>, cores: List<Int>): List<Int> {
    if (!selected.containsAll(cores)) return (selected + cores).distinct().sorted()
    return selected.filter { it !in cores }.ifEmpty { selected }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsCPUList(
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalSettingsGroupEnabled.current,
    value: String,
    onValueChange: (String) -> Unit,
    title: @Composable () -> Unit,
    icon: (@Composable () -> Unit)? = null,
    colors: SettingsTileColors = SettingsTileDefaults.colors(),
    tonalElevation: Dp = ListItemDefaults.Elevation,
    shadowElevation: Dp = ListItemDefaults.Elevation,
    action: @Composable (() -> Unit)? = null,
) {
    SettingsTileScaffold(
        modifier = modifier,
        enabled = enabled,
        title = title,
        icon = icon,
        colors = colors,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
        action = action,
        subtitle = {
            val cpuAffinity = value.split(",").mapNotNull { it.toIntOrNull() }
            val cpuCount = Runtime.getRuntime().availableProcessors()
            val layout by produceState<List<CpuClusterKind>?>(null) {
                this.value = withContext(Dispatchers.IO) { runCatching { CpuClusterLayout.device() }.getOrNull() }
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                for ((kind, cores) in cpuListGroups(layout, cpuCount)) {
                    if (kind != null) {
                        // the group name selects or clears the whole group
                        RingTextButton(
                            onClick = { onValueChange(toggleCpuGroup(cpuAffinity, cores).joinToString(",")) },
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text(
                                stringResource(
                                    when (kind) {
                                        CpuClusterLayout.PRIME -> R.string.cpu_cluster_prime
                                        CpuClusterLayout.LITTLE -> R.string.cpu_cluster_efficiency
                                        else -> R.string.cpu_cluster_performance
                                    },
                                ),
                            )
                        }
                    }
                    // wraps to more lines where the cores do not fit in one (portrait, many cores)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (cpu in cores) {
                            val isLastSelectedCpu = cpuAffinity.size == 1 && cpuAffinity.contains(cpu)
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                // the tile itself is not focusable here, so each checkbox is its own D-pad stop
                                val interactionSource = remember { MutableInteractionSource() }
                                Checkbox(
                                    checked = cpuAffinity.contains(cpu),
                                    enabled = enabled && !isLastSelectedCpu,
                                    interactionSource = interactionSource,
                                    modifier = Modifier.focusRing(interactionSource, CircleShape, width = 2.dp),
                                    onCheckedChange = {
                                        val newAffinity = if (it) {
                                            (cpuAffinity + cpu).sorted()
                                        } else {
                                            cpuAffinity.takeIf { it.size > 1 }?.filter { it != cpu } ?: cpuAffinity
                                        }
                                        onValueChange(newAffinity.joinToString(","))
                                    },
                                )
                                Text(stringResource(R.string.cpu_label, cpu), maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        },
    )
}
