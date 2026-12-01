package app.gamenative.ui.component.dialog

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.gamenative.PluviaApp
import app.gamenative.R
import app.gamenative.display.GamescopeSettings
import app.gamenative.neuralscale.NeuralscaleSettings
import app.gamenative.ui.component.ThemedSlider
import app.gamenative.ui.component.settings.SettingsListDropdown
import app.gamenative.ui.component.settings.SettingsListDropdownSearchable
import app.gamenative.ui.component.settings.SettingsMultiListDropdown
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.settingsTileColors
import app.gamenative.ui.theme.settingsTileColorsAlt
import app.gamenative.utils.LsfgVkManager
import com.alorma.compose.settings.ui.SettingsGroup
import app.gamenative.ui.component.settings.SettingsSwitch
import com.alorma.compose.settings.ui.base.internal.LocalSettingsGroupEnabled
import com.winlator.container.Container.CONTAINER_VARIANT_HTML5
import com.winlator.contents.ContentProfile
import com.winlator.container.Container
import com.winlator.core.KeyValueSet
import com.winlator.core.StringUtils
import com.winlator.core.envvars.EnvVars
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun GraphicsTabContent(
    state: ContainerConfigState,
    default: Boolean = false,
    // greys out wine-only items; renderScale is the only Graphics control that affects the WebView.
    isHtml5: Boolean = false,
) {
    val config = state.config.value
    val isX11Display = Container.isX11Display(config.containerVariant, config.displayServer)
    SettingsGroup() {
        CompositionLocalProvider(
            LocalSettingsGroupEnabled provides !isHtml5,
        ) {
        if (config.containerVariant.equals(Container.BIONIC, ignoreCase = true)) {
            // Bionic: Graphics Driver (Wrapper/Wrapper-v2)
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.graphics_driver)) },
                value = state.bionicDriverIndex.value,
                items = state.bionicGraphicsDrivers,
                onItemSelected = { idx ->
                    state.bionicDriverIndex.value = idx
                    state.config.value = config.copy(graphicsDriver = StringUtils.parseIdentifier(state.bionicGraphicsDrivers[idx]))
                },
            )
            // Bionic: Graphics Driver Version (stored in graphicsDriverConfig.version; list from manifest + installed)
            SettingsListDropdownSearchable(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.graphics_driver_version)) },
                value = state.wrapperVersionIndex.value.coerceIn(0, (state.wrapperOptions.labels.size - 1).coerceAtLeast(0)),
                items = state.wrapperOptions.labels,
                itemMuted = state.wrapperOptions.muted,
                onItemSelected = { idx ->
                    val selectedId = state.wrapperOptions.ids.getOrNull(idx).orEmpty()
                    val isManifestNotInstalled = state.wrapperOptions.muted.getOrNull(idx) == true
                    val manifestEntry = state.wrapperManifestById[selectedId]
                    if (isManifestNotInstalled && manifestEntry != null) {
                        state.launchManifestDriverInstall(manifestEntry) {
                            val cfg = KeyValueSet(config.graphicsDriverConfig)
                            cfg.put("version", state.wrapperOptions.labels[idx])
                            state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                        }
                        return@SettingsListDropdownSearchable
                    }
                    state.wrapperVersionIndex.value = idx
                    val cfg = KeyValueSet(config.graphicsDriverConfig)
                    cfg.put("version", selectedId.ifEmpty { state.wrapperOptions.labels[idx] })
                    state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                },
            )
            // Wrapper-gamenative only: BCn transcoder (CPU/GPU) and texture quality (low/high).
            // Both are stored in graphicsDriverConfig and turned into WRAPPER_* env vars on boot.
            if (config.graphicsDriver.equals("wrapper-gamenative", ignoreCase = true)) {
                val transcoderValue = KeyValueSet(config.graphicsDriverConfig).get("transcoder", "cpu")
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.transcoder)) },
                    value = if (transcoderValue.equals("gpu", ignoreCase = true)) 1 else 0,
                    items = listOf(
                        stringResource(R.string.transcoder_cpu),
                        stringResource(R.string.transcoder_gpu),
                    ),
                    onItemSelected = { idx ->
                        val cfg = KeyValueSet(config.graphicsDriverConfig)
                        cfg.put("transcoder", if (idx == 1) "gpu" else "cpu")
                        state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                    },
                )
                val qualityValue = KeyValueSet(config.graphicsDriverConfig).get("quality", "low")
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.wrapper_quality)) },
                    value = if (qualityValue.equals("high", ignoreCase = true)) 1 else 0,
                    items = listOf(
                        stringResource(R.string.wrapper_quality_low),
                        stringResource(R.string.wrapper_quality_high),
                    ),
                    onItemSelected = { idx ->
                        val cfg = KeyValueSet(config.graphicsDriverConfig)
                        cfg.put("quality", if (idx == 1) "high" else "low")
                        state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                    },
                )
            }
            // Display Server: decides whether the X11 renderer below is used.
            val displayServerIds = listOf(Container.DISPLAY_SERVER_X11, Container.DISPLAY_SERVER_GAMESCOPE)
            val displayServerLabels = listOf(
                stringResource(R.string.display_server_x11),
                stringResource(R.string.display_server_gamescope),
            )
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.display_server)) },
                value = displayServerIds.indexOf(config.displayServer).coerceAtLeast(0),
                items = displayServerLabels,
                onItemSelected = { idx ->
                    if (idx >= 0 && idx < displayServerIds.size) {
                        state.config.value = config.copy(displayServer = displayServerIds[idx])
                    }
                },
            )
            if (!isX11Display) {
                // Upscaling resolution: the session's scan-out size (-W/-H and the daemon's emulated mode); Disabled follows the container screen size.
                val outputResolutionLabels = stringArrayResource(R.array.screen_size_entries).drop(1).reversed()
                val outputResolutionValues = listOf(
                    GamescopeSettings.OUTPUT_RESOLUTION_OFF,
                    GamescopeSettings.OUTPUT_RESOLUTION_DEVICE,
                ) + outputResolutionLabels.map { it.substringBefore(' ') }
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.gamescope_output_resolution)) },
                    value = outputResolutionValues.indexOf(config.gamescopeOutputResolution).coerceAtLeast(0),
                    items = listOf(
                        stringResource(R.string.disabled),
                        stringResource(R.string.gamescope_output_resolution_device),
                    ) + outputResolutionLabels,
                    onItemSelected = { idx ->
                        state.config.value = config.copy(gamescopeOutputResolution = outputResolutionValues[idx])
                    },
                )
                // Gamescope Guest GL mode
                val guestGlIds = listOf(GamescopeSettings.GUEST_GL_ZINK, GamescopeSettings.GUEST_GL_KOPPER)
                val guestGlLabels = listOf(
                    stringResource(R.string.gamescope_guest_gl_zink),
                    stringResource(R.string.gamescope_guest_gl_kopper),
                )
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.gamescope_guest_gl)) },
                    subtitle = { Text(text = stringResource(R.string.gamescope_guest_gl_description)) },
                    value = guestGlIds.indexOf(config.gamescopeGuestGl).coerceAtLeast(0),
                    items = guestGlLabels,
                    onItemSelected = { idx ->
                        if (idx >= 0 && idx < guestGlIds.size) {
                            state.config.value = config.copy(gamescopeGuestGl = guestGlIds[idx])
                        }
                    },
                )
            }
            // HDR is a launch-time Gamescope flag; hidden on the X11 display server, and
            // on a panel with no HDR types — the switch would silently do nothing there.
            val hdrCapable = remember { PluviaApp.getDisplayHdrCapabilities() != null }
            if (!isX11Display && hdrCapable) {
                SettingsSwitch(
                    colors = settingsTileColorsAlt(),
                    title = { Text(text = stringResource(R.string.gamescope_hdr)) },
                    subtitle = { Text(text = stringResource(R.string.gamescope_hdr_description)) },
                    state = config.hdrEnabled,
                    onCheckedChange = {
                        state.config.value = config.copy(hdrEnabled = it)
                    },
                )
            }
            val nsCtx = LocalContext.current.applicationContext
            val nsAll = listOf(
                NeuralscaleSettings.BACKEND_OFF,
                NeuralscaleSettings.BACKEND_FSR3_GPU,
                NeuralscaleSettings.BACKEND_XESS3_GPU,
                NeuralscaleSettings.BACKEND_GPU_LITE,
                NeuralscaleSettings.BACKEND_GPU_FULL,
                NeuralscaleSettings.BACKEND_FSR4_0_NPU,
                NeuralscaleSettings.BACKEND_NPU_LITE,
                NeuralscaleSettings.BACKEND_NPU_FULL,
            )
            val nsLabels = listOf(
                stringResource(R.string.neuralscale_backend_off),
                stringResource(R.string.neuralscale_backend_fsr3),
                stringResource(R.string.neuralscale_backend_xess3),
                stringResource(R.string.neuralscale_backend_gpu_lite),
                stringResource(R.string.neuralscale_backend_gpu_full),
                stringResource(R.string.neuralscale_backend_npu_40),
                stringResource(R.string.neuralscale_backend_npu),
                stringResource(R.string.neuralscale_backend_npu_full),
            )
            val nsUsable = nsAll.map { NeuralscaleSettings.offered(it, nsCtx.filesDir, config.neuralscaleGameApis) }
            val nsBackends = nsAll.filterIndexed { i, _ -> nsUsable[i] }
            val nsBackendLabels = nsLabels.filterIndexed { i, _ -> nsUsable[i] }
            val nsSelected = config.neuralscaleBackend
                .takeIf { it in nsBackends } ?: nsBackends.first()
            val nsBlocked = NeuralscaleSettings.gameCanUpscale(config.neuralscaleGameApis) == false
            SettingsListDropdown(
                colors = settingsTileColors(),
                enabled = !nsBlocked,
                title = { Text(text = stringResource(R.string.neuralscale_upscaler)) },
                subtitle = {
                    if (nsBlocked) {
                        Text(text = stringResource(R.string.neuralscale_no_game_api))
                    } else if (config.neuralscaleBackend !in nsBackends) {
                        Text(text = stringResource(R.string.neuralscale_npu_unavailable))
                    }
                },
                value = nsBackends.indexOf(nsSelected).coerceAtLeast(0),
                items = nsBackendLabels,
                onItemSelected = { idx ->
                    if (idx >= 0 && idx < nsBackends.size) {
                        state.config.value = config.copy(neuralscaleBackend = nsBackends[idx])
                    }
                },
            )
            if (NeuralscaleSettings.isNpu(nsSelected)) {
                val nsSync = listOf(NeuralscaleSettings.SYNC_ASYNC, NeuralscaleSettings.SYNC_SYNC)
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.neuralscale_sync)) },
                    value = nsSync.indexOf(config.neuralscaleSync).coerceAtLeast(0),
                    items = listOf(
                        stringResource(R.string.neuralscale_sync_async),
                        stringResource(R.string.neuralscale_sync_sync),
                    ),
                    onItemSelected = { idx ->
                        if (idx >= 0 && idx < nsSync.size) {
                            state.config.value = config.copy(neuralscaleSync = nsSync[idx])
                        }
                    },
                )
            }
            if (nsSelected != NeuralscaleSettings.BACKEND_OFF) {
                val nsSpoof = listOf(
                    NeuralscaleSettings.SPOOF_OFF,
                    NeuralscaleSettings.SPOOF_DLSS,
                    NeuralscaleSettings.SPOOF_RDNA4,
                )
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.neuralscale_spoof)) },
                    value = nsSpoof.indexOf(config.neuralscaleSpoof).coerceAtLeast(0),
                    items = listOf(
                        stringResource(R.string.neuralscale_spoof_off),
                        stringResource(R.string.neuralscale_spoof_dlss),
                        stringResource(R.string.neuralscale_spoof_rdna4),
                    ),
                    onItemSelected = { idx ->
                        if (idx >= 0 && idx < nsSpoof.size) {
                            state.config.value = config.copy(neuralscaleSpoof = nsSpoof[idx])
                        }
                    },
                )
                if (NeuralscaleSettings.isNpu(config.neuralscaleBackend)) {
                    val nsPower = listOf(
                        NeuralscaleSettings.POWER_TURBO,
                        NeuralscaleSettings.POWER_BALANCED,
                        NeuralscaleSettings.POWER_LOW,
                    )
                    SettingsListDropdown(
                        colors = settingsTileColors(),
                        title = { Text(text = stringResource(R.string.neuralscale_power)) },
                        value = nsPower.indexOf(config.neuralscalePower).coerceAtLeast(0),
                        items = listOf(
                            stringResource(R.string.neuralscale_power_turbo),
                            stringResource(R.string.neuralscale_power_balanced),
                            stringResource(R.string.neuralscale_power_low),
                        ),
                        onItemSelected = { idx ->
                            if (idx >= 0 && idx < nsPower.size) {
                                state.config.value = config.copy(neuralscalePower = nsPower[idx])
                            }
                        },
                    )
                    SettingsSwitch(
                        colors = settingsTileColorsAlt(),
                        title = { Text(text = stringResource(R.string.neuralscale_ultraperf)) },
                        state = config.neuralscaleUltraPerf,
                        onCheckedChange = {
                            state.config.value = config.copy(neuralscaleUltraPerf = it)
                        },
                    )
                }
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(text = stringResource(R.string.neuralscale_sharpness))
                    ThemedSlider(
                        value = config.neuralscaleSharpness.toFloat(),
                        onValueChange = { newValue ->
                            val clamped = newValue.roundToInt().coerceIn(0, 100)
                            state.config.value = config.copy(neuralscaleSharpness = clamped)
                        },
                        valueRange = 0f..100f,
                        colors = PluviaTheme.sliderColors(),
                    )
                    Text(text = "${config.neuralscaleSharpness}%")
                }
            }
            DxWrapperSection(state)
            // Bionic: Exposed Vulkan Extensions (same UI as Vortek)
            SettingsMultiListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.exposed_vulkan_extensions)) },
                values = state.exposedExtIndices.value,
                items = state.gpuExtensions,
                fallbackDisplay = "all",
                onItemSelected = { idx ->
                    val current = state.exposedExtIndices.value
                    state.exposedExtIndices.value =
                        if (current.contains(idx)) current.filter { it != idx } else current + idx
                    val cfg = KeyValueSet(config.graphicsDriverConfig)
                    val allSelected = state.exposedExtIndices.value.size == state.gpuExtensions.size
                    if (allSelected) cfg.put("exposedDeviceExtensions", "all") else cfg.put(
                        "exposedDeviceExtensions",
                        state.exposedExtIndices.value.sorted().joinToString("|") { state.gpuExtensions[it] },
                    )
                    val blacklisted = if (allSelected) "" else
                        state.gpuExtensions.indices
                            .filter { it !in state.exposedExtIndices.value }
                            .sorted()
                            .joinToString(",") { state.gpuExtensions[it] }
                    cfg.put("blacklistedExtensions", blacklisted)
                    state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                },
            )
            // Bionic: Max Device Memory (same as Vortek)
            run {
                val memValues = listOf("0", "512", "1024", "2048", "4096")
                val memLabels = listOf("0 MB", "512 MB", "1024 MB", "2048 MB", "4096 MB")
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.max_device_memory)) },
                    value = state.maxDeviceMemoryIndex.value.coerceIn(0, memValues.lastIndex),
                    items = memLabels,
                    onItemSelected = { idx ->
                        state.maxDeviceMemoryIndex.value = idx
                        val cfg = KeyValueSet(config.graphicsDriverConfig)
                        cfg.put("maxDeviceMemory", memValues[idx])
                        state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                    },
                )
            }
            // Bionic: Use Adrenotools Turnip
            SettingsSwitch(
                colors = settingsTileColorsAlt(),
                title = { Text(text = stringResource(R.string.use_adrenotools_turnip)) },
                state = state.adrenotoolsTurnipChecked.value,
                onCheckedChange = { checked ->
                    state.adrenotoolsTurnipChecked.value = checked
                    val cfg = KeyValueSet(config.graphicsDriverConfig)
                    cfg.put("adrenotoolsTurnip", if (checked) "1" else "0")
                    state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                },
            )
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.present_modes)) },
                value = state.presentModeIndex.value.coerceIn(0, state.presentModes.lastIndex.coerceAtLeast(0)),
                items = state.presentModes,
                onItemSelected = { idx ->
                    state.presentModeIndex.value = idx
                    val cfg = KeyValueSet(config.graphicsDriverConfig)
                    cfg.put("presentMode", state.presentModes[idx])
                    state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                },
            )
            if (app.gamenative.BuildConfig.XR_BUILD && !default) {
                val xrRates = listOf(72, 90, 120)
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.xr_refresh_rate)) },
                    value = xrRates.indexOf(config.xrRefreshRate).coerceAtLeast(0),
                    items = xrRates.map { "$it Hz" },
                    onItemSelected = { idx ->
                        state.config.value = config.copy(xrRefreshRate = xrRates[idx])
                    },
                )
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(text = stringResource(R.string.xr_render_scale))
                    ThemedSlider(
                        value = config.xrRenderScale.toFloat(),
                        onValueChange = { newValue ->
                            val stepped = ((newValue.roundToInt() + 2) / 5 * 5).coerceIn(25, 100)
                            state.config.value = config.copy(xrRenderScale = stepped)
                        },
                        valueRange = 25f..100f,
                        colors = PluviaTheme.sliderColors(),
                    )
                    Text(text = "${config.xrRenderScale}%")
                }
                if (config.windowsVrEnabled) {
                    SettingsSwitch(
                        colors = settingsTileColorsAlt(),
                        title = { Text(text = stringResource(R.string.xr_open_composite_toggle)) },
                        subtitle = { Text(text = stringResource(R.string.xr_open_composite_toggle_desc)) },
                        state = config.openCompositeEnabled,
                        onCheckedChange = { checked ->
                            state.config.value = config.copy(openCompositeEnabled = checked)
                        },
                    )
                }
            }

            if (isX11Display) {
                SettingsListDropdown(
                    colors = settingsTileColors(),
                    title = { Text(text = stringResource(R.string.renderer_present_modes)) },
                    value = state.rendererPresentModeIndex.value.coerceIn(0, state.rendererPresentModes.lastIndex.coerceAtLeast(0)),
                    items = state.rendererPresentModes,
                    onItemSelected = { idx ->
                        state.rendererPresentModeIndex.value = idx
                        state.config.value = config.copy(rendererPresentMode = state.rendererPresentModes[idx])
                    },
                )
            }

            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.resource_type)) },
                value = state.resourceTypeIndex.value.coerceIn(0, state.resourceTypes.lastIndex.coerceAtLeast(0)),
                items = state.resourceTypes,
                onItemSelected = { idx ->
                    state.resourceTypeIndex.value = idx
                    val cfg = KeyValueSet(config.graphicsDriverConfig)
                    cfg.put("resourceType", state.resourceTypes[idx])
                    state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                },
            )
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.bcn_emulation)) },
                value = state.bcnEmulationIndex.value.coerceIn(0, state.bcnEmulationEntries.lastIndex.coerceAtLeast(0)),
                items = state.bcnEmulationEntries,
                onItemSelected = { idx ->
                    state.bcnEmulationIndex.value = idx
                    val cfg = KeyValueSet(config.graphicsDriverConfig)
                    cfg.put("bcnEmulation", state.bcnEmulationEntries[idx])
                    state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                },
            )
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.bcn_emulation_type)) },
                value = state.bcnEmulationTypeIndex.value.coerceIn(0, state.bcnEmulationTypeEntries.lastIndex.coerceAtLeast(0)),
                items = state.bcnEmulationTypeEntries,
                onItemSelected = { i ->
                    state.bcnEmulationTypeIndex.value = i
                    val cfg = KeyValueSet(config.graphicsDriverConfig)
                    cfg.put("bcnEmulationType", state.bcnEmulationTypeEntries[i])
                    state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                },
            )
            // Sharpness (vkBasalt)
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.sharpness_effect)) },
                value = state.sharpnessEffectIndex.value.coerceIn(0, state.sharpnessEffects.lastIndex.coerceAtLeast(0)),
                items = state.sharpnessDisplayItems,
                onItemSelected = { idx ->
                    state.sharpnessEffectIndex.value = idx
                    state.config.value = config.copy(sharpnessEffect = state.sharpnessEffects[idx])
                },
            )
            val selectedBoost = state.sharpnessEffects
                .getOrNull(state.sharpnessEffectIndex.value)
                ?.equals("None", ignoreCase = true)
                ?.not() ?: false
            if (selectedBoost) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(text = stringResource(R.string.sharpness_level))
                    ThemedSlider(
                        value = state.sharpnessLevel.value.toFloat(),
                        onValueChange = { newValue ->
                            val clamped = newValue.roundToInt().coerceIn(0, 100)
                            state.sharpnessLevel.value = clamped
                            state.config.value = config.copy(sharpnessLevel = clamped)
                        },
                        valueRange = 0f..100f,
                        colors = PluviaTheme.sliderColors(),
                    )
                    Text(text = "${state.sharpnessLevel.value}%")
                }
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(text = stringResource(R.string.sharpness_denoise))
                    ThemedSlider(
                        value = state.sharpnessDenoise.value.toFloat(),
                        onValueChange = { newValue ->
                            val clamped = newValue.roundToInt().coerceIn(0, 100)
                            state.sharpnessDenoise.value = clamped
                            state.config.value = config.copy(sharpnessDenoise = clamped)
                        },
                        valueRange = 0f..100f,
                        colors = PluviaTheme.sliderColors(),
                    )
                    Text(text = "${state.sharpnessDenoise.value}%")
                }
            }
        }
        else {
            // Non-bionic: existing driver/version UI and Vortek-specific options
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.graphics_driver)) },
                value = state.graphicsDriverIndex.value,
                items = state.graphicsDrivers.value,
                onItemSelected = {
                    state.graphicsDriverIndex.value = it
                    state.graphicsDriverVersionIndex.value = 0
                    state.config.value = config.copy(
                        graphicsDriver = StringUtils.parseIdentifier(state.graphicsDrivers.value[it]),
                        graphicsDriverVersion = "",
                    )
                },
            )
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.graphics_driver_version)) },
                value = state.graphicsDriverVersionIndex.value,
                items = state.getVersionsForDriver(),
                onItemSelected = {
                    state.graphicsDriverVersionIndex.value = it
                    val selectedVersion = if (it == 0) "" else state.getVersionsForDriver()[it]
                    state.config.value = config.copy(graphicsDriverVersion = selectedVersion)
                },
            )
            DxWrapperSection(state)
            // Vortek/Adreno specific settings
            run {
                val driverType = StringUtils.parseIdentifier(state.graphicsDrivers.value.getOrNull(state.graphicsDriverIndex.value).orEmpty())
                val isVortekLike = config.containerVariant.equals(Container.GLIBC) && (driverType == "vortek" || driverType == "adreno" || driverType == "sd-8-elite")
                if (isVortekLike) {
                    val vkVersions = listOf("1.0", "1.1", "1.2", "1.3")
                    SettingsListDropdown(
                        colors = settingsTileColors(),
                        title = { Text(text = stringResource(R.string.vulkan_version)) },
                        value = state.vkMaxVersionIndex.value.coerceIn(0, 3),
                        items = vkVersions,
                        onItemSelected = { idx ->
                            state.vkMaxVersionIndex.value = idx
                            val cfg = KeyValueSet(config.graphicsDriverConfig)
                            cfg.put("vkMaxVersion", vkVersions[idx])
                            state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                        },
                    )
                    SettingsMultiListDropdown(
                        colors = settingsTileColors(),
                        title = { Text(text = stringResource(R.string.exposed_vulkan_extensions)) },
                        values = state.exposedExtIndices.value,
                        items = state.gpuExtensions,
                        fallbackDisplay = "all",
                        onItemSelected = { idx ->
                            val current = state.exposedExtIndices.value
                            state.exposedExtIndices.value =
                                if (current.contains(idx)) current.filter { it != idx } else current + idx
                            val cfg = KeyValueSet(config.graphicsDriverConfig)
                            val allSelected = state.exposedExtIndices.value.size == state.gpuExtensions.size
                            if (allSelected) cfg.put("exposedDeviceExtensions", "all") else cfg.put(
                                "exposedDeviceExtensions",
                                state.exposedExtIndices.value.sorted().joinToString("|") { state.gpuExtensions[it] },
                            )
                            val blacklisted = if (allSelected) "" else
                                state.gpuExtensions.indices
                                    .filter { it !in state.exposedExtIndices.value }
                                    .sorted()
                                    .joinToString(",") { state.gpuExtensions[it] }
                            cfg.put("blacklistedExtensions", blacklisted)
                            state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                        },
                    )
                    val imageSizes = listOf("64", "128", "256", "512", "1024")
                    val imageLabels = listOf("64", "128", "256", "512", "1024").map { "$it MB" }
                    SettingsListDropdown(
                        colors = settingsTileColors(),
                        title = { Text(text = stringResource(R.string.image_cache_size)) },
                        value = state.imageCacheIndex.value.coerceIn(0, imageSizes.lastIndex),
                        items = imageLabels,
                        onItemSelected = { idx ->
                            state.imageCacheIndex.value = idx
                            val cfg = KeyValueSet(config.graphicsDriverConfig)
                            cfg.put("imageCacheSize", imageSizes[idx])
                            state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                        },
                    )
                    val memValues = listOf("0", "512", "1024", "2048", "4096")
                    val memLabels = listOf("0 MB", "512 MB", "1024 MB", "2048 MB", "4096 MB")
                    SettingsListDropdown(
                        colors = settingsTileColors(),
                        title = { Text(text = stringResource(R.string.max_device_memory)) },
                        value = state.maxDeviceMemoryIndex.value.coerceIn(0, memValues.lastIndex),
                        items = memLabels,
                        onItemSelected = { idx ->
                            state.maxDeviceMemoryIndex.value = idx
                            val cfg = KeyValueSet(config.graphicsDriverConfig)
                            cfg.put("maxDeviceMemory", memValues[idx])
                            state.config.value = config.copy(graphicsDriverConfig = cfg.toString())
                        },
                    )
                }
            }
        }

        // Frame Generation (LSFG) — hooks the Vulkan swapchain for
        // transparent frame generation. Only effective on Bionic containers
        // with a Vortek/Adreno graphics driver.
        if (!default) LsfgSection(state)

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.use_dri3)) },
            subtitle = { Text(text = stringResource(R.string.use_dri3_description)) },
            state = config.useDRI3,
            onCheckedChange = {
                state.config.value = config.copy(useDRI3 = it)
            },
        )
        } // renderScale below stays enabled for html5

        // html5 DPR override. 0f (or less) = device-native.
        if (config.containerVariant.equals(CONTAINER_VARIANT_HTML5, ignoreCase = true)) {
            // sub-1 DPRs shrink the canvas backing store for engines that size it from devicePixelRatio;
            // chromium scales it back up. DOM/CSS/text stay at physical res.
            val renderScaleValues = listOf(0f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f)
            val renderScaleLabels = listOf(
                stringResource(R.string.render_scale_device),
                stringResource(R.string.render_scale_0_5x),
                stringResource(R.string.render_scale_0_75x),
                stringResource(R.string.render_scale_1x),
                stringResource(R.string.render_scale_1_5x),
                stringResource(R.string.render_scale_2x),
                stringResource(R.string.render_scale_3x),
                stringResource(R.string.render_scale_4x),
            )
            // tolerance match: Float identity bites at 1.5f vs persisted bits.
            val renderScaleIndex = rememberSaveable {
                mutableIntStateOf(
                    renderScaleValues.indexOfFirst { abs(it - config.renderScale) < 0.001f }
                        .coerceAtLeast(0),
                )
            }
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.render_scale_label)) },
                subtitle = { Text(text = stringResource(R.string.render_scale_description)) },
                value = renderScaleIndex.value,
                items = renderScaleLabels,
                onItemSelected = { idx ->
                    renderScaleIndex.value = idx
                    state.config.value = config.copy(renderScale = renderScaleValues[idx])
                },
            )
        }
    }
}
@Composable
private fun DxWrapperSection(state: ContainerConfigState) {
    val config = state.config.value
    val isX11Display = Container.isX11Display(config.containerVariant, config.displayServer)
    if (isX11Display) {
        SettingsListDropdown(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.display_renderer)) },
            value = state.displayRendererIndex.value,
            items = state.displayRenderers,
            onItemSelected = {
                state.displayRendererIndex.value = it
                state.config.value = config.copy(displayRenderer = StringUtils.parseIdentifier(state.displayRenderers[it]))
            },
        )
        // Show color correction toggle only for ASurfaceRenderer (SurfaceFlinger)
        if (StringUtils.parseIdentifier(state.displayRenderers.getOrNull(state.displayRendererIndex.value).orEmpty()) == "surfaceflinger") {
            SettingsSwitch(
                colors = settingsTileColorsAlt(),
                title = { Text(text = stringResource(R.string.sf_compat_mode)) },
                subtitle = { Text(text = stringResource(R.string.sf_compat_mode_description)) },
                state = config.sfCompatMode,
                onCheckedChange = {
                    state.config.value = config.copy(sfCompatMode = it)
                },
            )
        }
    }
    SettingsListDropdown(
        colors = settingsTileColors(),
        title = { Text(text = stringResource(R.string.dx_wrapper)) },
        value = state.dxWrapperIndex.value,
        items = state.dxWrappers,
        onItemSelected = {
            state.dxWrapperIndex.value = it
            state.config.value = config.copy(dxwrapper = StringUtils.parseIdentifier(state.dxWrappers[it]))
        },
    )
    // DXVK Version Dropdown (always visible - allows configuration even when VKD3D is selected)
    run {
        val context = state.currentDxvkContext()
        val items = context.labels
        val itemIds = context.ids
        val itemMuted = context.muted
        SettingsListDropdown(
            colors = settingsTileColors(),
            title = { Text(text = stringResource(R.string.dxvk_version)) },
            value = state.dxvkVersionIndex.value.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
            items = items,
            itemMuted = itemMuted,
            onItemSelected = {
                state.dxvkVersionIndex.value = it
                val selectedId = itemIds.getOrNull(it).orEmpty()
                val isManifestNotInstalled = state.isBionicVariant && itemMuted?.getOrNull(it) == true
                val manifestEntry = if (state.isBionicVariant) state.dxvkManifestById[selectedId] else null
                if (isManifestNotInstalled && manifestEntry != null) {
                    state.launchManifestContentInstall(
                        manifestEntry,
                        ContentProfile.ContentType.CONTENT_TYPE_DXVK,
                    ) {
                        val currentConfig = KeyValueSet(config.dxwrapperConfig)
                        currentConfig.put("version", selectedId)
                        if (selectedId.contains("async", ignoreCase = true)) currentConfig.put("async", "1")
                        else currentConfig.put("async", "0")
                        if (selectedId.contains("gplasync", ignoreCase = true)) currentConfig.put("asyncCache", "1")
                        else currentConfig.put("asyncCache", "0")
                        state.config.value = config.copy(dxwrapperConfig = currentConfig.toString())
                    }
                    return@SettingsListDropdown
                }
                val version = selectedId.ifEmpty { StringUtils.parseIdentifier(items.getOrNull(it).orEmpty()) }
                val currentConfig = KeyValueSet(config.dxwrapperConfig)
                currentConfig.put("version", version)
                val envVarsSet = EnvVars(config.envVars)
                if (version.contains("async", ignoreCase = true)) currentConfig.put("async", "1")
                else currentConfig.put("async", "0")
                if (version.contains("gplasync", ignoreCase = true)) currentConfig.put("asyncCache", "1")
                else currentConfig.put("asyncCache", "0")
                state.config.value =
                    config.copy(dxwrapperConfig = currentConfig.toString(), envVars = envVarsSet.toString())
            },
        )
    }
    // VKD3D Version UI (visible only when VKD3D selected)
    run {
        val isVKD3D = StringUtils.parseIdentifier(state.dxWrappers.getOrNull(state.dxWrapperIndex.value).orEmpty()) == "vkd3d"
        if (isVKD3D) {
            val label = "VKD3D Version"
            val availableVersions = if (state.isBionicVariant) state.vkd3dOptions.labels else state.vkd3dVersionsBase
            val availableIds = if (state.isBionicVariant) state.vkd3dOptions.ids else state.vkd3dVersionsBase
            val availableMuted = if (state.isBionicVariant) state.vkd3dOptions.muted else null
            val selectedVersion =
                KeyValueSet(config.dxwrapperConfig).get("vkd3dVersion").ifEmpty { state.vkd3dForcedVersion() }
            val selectedIndex = availableIds.indexOf(selectedVersion).coerceAtLeast(0)

            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = label) },
                value = selectedIndex,
                items = availableVersions,
                itemMuted = availableMuted,
                onItemSelected = { idx ->
                    val selectedId = availableIds.getOrNull(idx).orEmpty()
                    val isManifestNotInstalled = state.isBionicVariant && availableMuted?.getOrNull(idx) == true
                    val manifestEntry = if (state.isBionicVariant) state.vkd3dManifestById[selectedId] else null
                    if (isManifestNotInstalled && manifestEntry != null) {
                        state.launchManifestContentInstall(
                            manifestEntry,
                            ContentProfile.ContentType.CONTENT_TYPE_VKD3D,
                        ) {
                            val currentConfig = KeyValueSet(config.dxwrapperConfig)
                            currentConfig.put("vkd3dVersion", selectedId)
                            state.config.value = config.copy(dxwrapperConfig = currentConfig.toString())
                        }
                        return@SettingsListDropdown
                    }
                    val currentConfig = KeyValueSet(config.dxwrapperConfig)
                    currentConfig.put("vkd3dVersion", selectedId.ifEmpty { availableVersions.getOrNull(idx).orEmpty() })
                    state.config.value = config.copy(dxwrapperConfig = currentConfig.toString())
                },
            )

            val featureLevels = listOf("12_2", "12_1", "12_0", "11_1", "11_0")
            val cfg = KeyValueSet(config.dxwrapperConfig)
            val currentLevel = cfg.get("vkd3dFeatureLevel", "12_1")
            val currentLevelIndex = featureLevels.indexOf(currentLevel).coerceAtLeast(0)
            SettingsListDropdown(
                colors = settingsTileColors(),
                title = { Text(text = stringResource(R.string.vkd3d_feature_level)) },
                value = currentLevelIndex,
                items = featureLevels,
                onItemSelected = {
                    val selected = featureLevels[it]
                    val currentConfig = KeyValueSet(config.dxwrapperConfig)
                    currentConfig.put("vkd3dFeatureLevel", selected)
                    state.config.value = config.copy(dxwrapperConfig = currentConfig.toString())
                },
            )
        }
    }
}

@Composable
private fun LsfgSection(state: ContainerConfigState) {
    val config = state.config.value
    val lsfgSupported = config.containerVariant.equals(Container.BIONIC, ignoreCase = true)
    if (!lsfgSupported) return

    var dllAvailable by rememberSaveable { mutableStateOf(LsfgVkManager.isDllAvailable()) }
    val ownsApp = LsfgVkManager.ownsLosslessScaling()

    SettingsGroup {
        when {
            dllAvailable -> {
                // State 1: DLL found — toggle works normally
                SettingsSwitch(
                    colors = settingsTileColorsAlt(),
                    title = { Text(text = stringResource(R.string.lsfg_enable)) },
                    subtitle = { Text(text = stringResource(R.string.lsfg_description)) },
                    state = config.lsfgEnabled,
                    onCheckedChange = {
                        state.config.value = if (it) {
                            config.copy(lsfgEnabled = true)
                        } else {
                            config.copy(lsfgEnabled = false)
                        }
                    },
                )
            }
            ownsApp -> {
                // State 2: User owns Lossless Scaling but hasn't installed it yet
                SettingsSwitch(
                    colors = settingsTileColorsAlt(),
                    title = { Text(text = stringResource(R.string.lsfg_enable)) },
                    subtitle = { Text(text = stringResource(R.string.lsfg_install_prompt)) },
                    state = false,
                    onCheckedChange = {
                        state.launchSteamAppDownload(
                            LsfgVkManager.LOSSLESS_SCALING_APP_ID,
                            "Lossless Scaling",
                        ) {
                            dllAvailable = LsfgVkManager.isDllAvailable()
                            if (dllAvailable) {
                                state.config.value = state.config.value.copy(lsfgEnabled = true)
                            }
                        }
                    },
                )
            }
            else -> {
                // State 3: User doesn't own Lossless Scaling
                SettingsSwitch(
                    colors = settingsTileColorsAlt(),
                    title = { Text(text = stringResource(R.string.lsfg_enable)) },
                    subtitle = { Text(text = stringResource(R.string.lsfg_not_in_library)) },
                    state = false,
                    onCheckedChange = {},
                )
            }
        }
    }
}
