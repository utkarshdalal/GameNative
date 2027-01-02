package app.gamenative.ui.component.dialog

import android.os.SystemClock
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WineBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import app.gamenative.ui.component.FocusOnOpen
import app.gamenative.ui.component.requestFocusAfterLayout
import app.gamenative.ui.component.NoExtractOutlinedTextField
import app.gamenative.ui.component.focusRing
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.data.GameSource
import app.gamenative.R
import app.gamenative.ui.theme.ThemedAlertDialog
import app.gamenative.ui.theme.ThemedDropdownMenuItem
import app.gamenative.ui.theme.ThemedExposedDropdownMenu
import app.gamenative.ui.theme.hasMenuFocusFill
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.ui.component.dialog.state.MessageDialogState
import app.gamenative.ui.component.settings.SettingsCPUList
import app.gamenative.ui.component.settings.SettingsCenteredLabel
import app.gamenative.ui.component.settings.SettingsListDropdown
import app.gamenative.ui.components.rememberCustomGameFolderPicker
import app.gamenative.ui.components.requestPermissionsForPath
import app.gamenative.ui.theme.MenuColorScope
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.settingsTileColors
import app.gamenative.ui.theme.settingsTileColorsAlt
import app.gamenative.utils.CustomGameScanner
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.DxWrapperSelection
import app.gamenative.utils.ManifestComponentHelper
import app.gamenative.utils.ManifestContentTypes
import app.gamenative.utils.ManifestData
import app.gamenative.utils.ManifestEntry
import app.gamenative.utils.ManifestInstaller
import app.gamenative.service.SteamService
import app.gamenative.service.download.SteamDownloadMode
import app.gamenative.utils.ManifestComponentHelper.VersionOptionList
import app.gamenative.utils.ManifestRepository
import com.winlator.contents.ContentProfile
import com.alorma.compose.settings.ui.SettingsGroup
import app.gamenative.ui.component.settings.SettingsMenuLink
import app.gamenative.ui.component.settings.SettingsSwitch
import com.winlator.box86_64.Box86_64Preset
import com.winlator.box86_64.Box86_64PresetManager
import com.winlator.container.Container
import com.winlator.container.ContainerData
import com.winlator.core.KeyValueSet
import com.winlator.core.StringUtils
import com.winlator.core.envvars.EnvVars
import com.winlator.core.DefaultVersion
import com.winlator.core.GPUHelper
import com.winlator.core.GPUInformation
import com.winlator.core.WineInfo
import com.winlator.core.WineInfo.MAIN_WINE_VERSION
import com.winlator.core.WineThemeManager
import com.winlator.fexcore.FEXCoreManager
import com.winlator.fexcore.FEXCorePreset
import com.winlator.fexcore.FEXCorePresetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Gets the component title for Win Components settings group.
 */
internal fun winComponentsItemTitleRes(string: String): Int {
    return when (string) {
        "direct3d" -> R.string.direct3d
        "directsound" -> R.string.directsound
        "directinput8" -> R.string.directinput8
        "directinput" -> R.string.directinput
        "directmusic" -> R.string.directmusic
        "directplay" -> R.string.directplay
        "directshow" -> R.string.directshow
        "directx" -> R.string.directx
        "vcrun2005" -> R.string.vcrun2005
        "vcrun2008" -> R.string.vcrun2008
        "vcrun2010" -> R.string.vcrun2010
        "vcrun2012" -> R.string.vcrun2012
        "vcrun2013" -> R.string.vcrun2013
        "vcrun2022" -> R.string.vcrun2022
        "xaudio" -> R.string.xaudio
        "wmdecoder" -> R.string.wmdecoder
        "opengl" -> R.string.opengl
        "physx" -> R.string.physx
        else -> throw IllegalArgumentException("No string res found for Win Components title: $string")
    }
}

private data class ContainerConfigDialogStaticData(
    val screenSizes: List<String>,
    val baseGraphicsDrivers: List<String>,
    val dxWrappers: List<String>,
    val displayRenderers: List<String>,
    val dxvkVersionsBase: List<String>,
    val vkd3dVersionsBase: List<String>,
    val audioDrivers: List<String>,
    val gpuCards: Map<Int, ContainerUtils.GpuInfo>,
    val presentModes: List<String>,
    val rendererPresentModes: List<String>,
    val resourceTypes: List<String>,
    val bcnEmulationEntries: List<String>,
    val bcnEmulationTypeEntries: List<String>,
    val sharpnessEffects: List<String>,
    val sharpnessDisplayItems: List<String>,
    val renderingModes: List<String>,
    val videoMemSizes: List<String>,
    val mouseWarps: List<String>,
    val externalDisplayModes: List<String>,
    val winCompOpts: List<String>,
    val box64Versions: List<String>,
    val wowBox64VersionsBase: List<String>,
    val box64BionicVersionsBase: List<String>,
    val box64Presets: List<Box86_64Preset>,
    val fexcoreVersionsBase: List<String>,
    val fexcorePresets: List<FEXCorePreset>,
    val fexcoreTSOPresets: List<String>,
    val fexcoreX87Presets: List<String>,
    val fexcoreMultiblockValues: List<String>,
    val startupSelectionEntries: List<String>,
    val turnipVersions: List<String>,
    val virglVersions: List<String>,
    val zinkVersions: List<String>,
    val vortekVersions: List<String>,
    val adrenoVersions: List<String>,
    val sd8EliteVersions: List<String>,
    val containerVariants: List<String>,
    val bionicWineEntriesBase: List<String>,
    val glibcWineEntriesBase: List<String>,
    val emulatorEntries: List<String>,
    val bionicGraphicsDrivers: List<String>,
    val baseWrapperVersions: List<String>,
    val languages: List<String>,
)

@Composable
private fun rememberContainerConfigDialogStaticData(): ContainerConfigDialogStaticData {
    val context = LocalContext.current
    val sharpnessEffects = stringArrayResource(R.array.vkbasalt_sharpness_entries).toList()
    val sharpnessEffectLabels = stringArrayResource(R.array.vkbasalt_sharpness_labels).toList()
    val containerVariants = stringArrayResource(R.array.container_variant_entries).toList()
        .let { variants ->
            if (BuildConfig.MODERN_ANDROID) {
                variants.filterNot { it.equals(Container.GLIBC, ignoreCase = true) }
            } else {
                variants
            }
        }

    return ContainerConfigDialogStaticData(
        screenSizes = stringArrayResource(R.array.screen_size_entries).toList(),
        baseGraphicsDrivers = stringArrayResource(R.array.graphics_driver_entries).toList(),
        dxWrappers = stringArrayResource(R.array.dxwrapper_entries).toList(),
        displayRenderers = stringArrayResource(R.array.displayrenderers_entries).toList(),
        dxvkVersionsBase = stringArrayResource(R.array.dxvk_version_entries).toList(),
        vkd3dVersionsBase = stringArrayResource(R.array.vkd3d_version_entries).toList(),
        audioDrivers = stringArrayResource(R.array.audio_driver_entries).toList(),
        gpuCards = ContainerUtils.getGPUCards(context),
        presentModes = stringArrayResource(R.array.present_mode_entries).toList(),
        rendererPresentModes = listOf("fifo", "mailbox"),
        resourceTypes = stringArrayResource(R.array.resource_type_entries).toList(),
        bcnEmulationEntries = stringArrayResource(R.array.bcn_emulation_entries).toList(),
        bcnEmulationTypeEntries = stringArrayResource(R.array.bcn_emulation_type_entries).toList(),
        sharpnessEffects = sharpnessEffects,
        sharpnessDisplayItems = if (sharpnessEffectLabels.size == sharpnessEffects.size) sharpnessEffectLabels else sharpnessEffects,
        renderingModes = stringArrayResource(R.array.offscreen_rendering_modes).toList(),
        videoMemSizes = stringArrayResource(R.array.video_memory_size_entries).toList(),
        mouseWarps = stringArrayResource(R.array.mouse_warp_override_entries).toList(),
        externalDisplayModes = listOf(
            stringResource(R.string.external_display_mode_off),
            stringResource(R.string.external_display_mode_touchpad),
            stringResource(R.string.external_display_mode_keyboard),
            stringResource(R.string.external_display_mode_hybrid),
        ),
        winCompOpts = stringArrayResource(R.array.win_component_entries).toList(),
        box64Versions = stringArrayResource(R.array.box64_version_entries).toList(),
        wowBox64VersionsBase = stringArrayResource(R.array.wowbox64_version_entries).toList(),
        box64BionicVersionsBase = stringArrayResource(R.array.box64_bionic_version_entries).toList(),
        box64Presets = Box86_64PresetManager.getPresets("box64", context),
        fexcoreVersionsBase = stringArrayResource(R.array.fexcore_version_entries).toList(),
        fexcorePresets = FEXCorePresetManager.getPresets(context),
        fexcoreTSOPresets = stringArrayResource(R.array.fexcore_preset_entries).toList(),
        fexcoreX87Presets = stringArrayResource(R.array.x87mode_preset_entries).toList(),
        fexcoreMultiblockValues = stringArrayResource(R.array.multiblock_values).toList(),
        startupSelectionEntries = stringArrayResource(R.array.startup_selection_entries).toList(),
        turnipVersions = stringArrayResource(R.array.turnip_version_entries).toList(),
        virglVersions = stringArrayResource(R.array.virgl_version_entries).toList(),
        zinkVersions = stringArrayResource(R.array.zink_version_entries).toList(),
        vortekVersions = stringArrayResource(R.array.vortek_version_entries).toList(),
        adrenoVersions = stringArrayResource(R.array.adreno_version_entries).toList(),
        sd8EliteVersions = stringArrayResource(R.array.sd8elite_version_entries).toList(),
        containerVariants = containerVariants,
        bionicWineEntriesBase = stringArrayResource(R.array.bionic_wine_entries).toList(),
        glibcWineEntriesBase = stringArrayResource(R.array.glibc_wine_entries).toList(),
        emulatorEntries = stringArrayResource(R.array.emulator_entries).toList(),
        bionicGraphicsDrivers = stringArrayResource(R.array.bionic_graphics_driver_entries).toList(),
        baseWrapperVersions = ManifestComponentHelper.bundledGraphicsDriverBase(
            stringArrayResource(R.array.wrapper_graphics_driver_version_entries).toList(),
        ),
        languages = listOf(
            "arabic", "bulgarian", "schinese", "tchinese", "czech", "danish", "dutch", "english",
            "finnish", "french", "german", "greek", "hungarian", "italian", "japanese", "koreana",
            "norwegian", "polish", "portuguese", "brazilian", "romanian", "russian", "spanish",
            "latam", "swedish", "thai", "turkish", "ukrainian", "vietnamese",
        ),
    )
}

class Html5DialogOptions(
    // resolves the WebViewContainer for the html5 controller tab.
    val appId: String,
    // the install fingerprints as html5 (Html5OptInService.isWebViewCapable). gates the html5 variant entry;
    // wine stays the default and nothing flips on its own.
    val available: Boolean,
    // html5 saves only (dialog opened on, or switching to, html5): async opt-in gate; onComplete resets the
    // spinner. non-suspend to dodge a Compose-compiler bytecode-verify regression; caller runs its own coroutine.
    val onSave: (ContainerData, onComplete: () -> Unit) -> Unit,
)

// an already-html5 container keeps the entry so it can still be shown and switched away from.
internal fun visibleContainerVariants(all: List<String>, html5Available: Boolean, initialVariant: String): List<String> =
    all.filter {
        it != Container.CONTAINER_VARIANT_HTML5 || html5Available || initialVariant == Container.CONTAINER_VARIANT_HTML5
    }

// both helpers below keep inline state/branch code out of ContainerConfigDialog's own method (verifier limit).
private fun visibleContainerVariants(all: List<String>, html5: Html5DialogOptions?, initialVariant: String): List<String> =
    visibleContainerVariants(all, html5?.available == true, initialVariant)

private fun ContainerData.withTabFields(other: ContainerData, tab: Int): ContainerData = when (tab) {
    0 -> copy(
        screenSize = other.screenSize,
        execArgs = other.execArgs,
        executablePath = other.executablePath,
        containerVariant = other.containerVariant,
        wineVersion = other.wineVersion,
        language = other.language,
        portraitMode = other.portraitMode,
        portraitBelowCutout = other.portraitBelowCutout,
        audioDriver = other.audioDriver,
        pulseaudioLowLatency = other.pulseaudioLowLatency,
        gnaudioLowLatency = other.gnaudioLowLatency,
        micEnabled = other.micEnabled,
        forceDlc = other.forceDlc,
        useLegacyDRM = other.useLegacyDRM,
        unpackFiles = other.unpackFiles,
        loadMods = other.loadMods,
        steamOfflineMode = other.steamOfflineMode,
        epicOfflineMode = other.epicOfflineMode,
        disableEpicOverlay = other.disableEpicOverlay,
        launchRealSteam = other.launchRealSteam,
        launchBionicSteam = other.launchBionicSteam,
        steamType = other.steamType,
        openKeyboardOnGameRequest = other.openKeyboardOnGameRequest,
        enableAnticheat = other.enableAnticheat,
        anticheatUserSet = other.anticheatUserSet,
        fasterExternalLoading = other.fasterExternalLoading,
        suspendPolicy = other.suspendPolicy,
    )
    1 -> copy(
        graphicsDriver = other.graphicsDriver,
        graphicsDriverVersion = other.graphicsDriverVersion,
        graphicsDriverConfig = other.graphicsDriverConfig,
        dxwrapper = other.dxwrapper,
        dxwrapperConfig = other.dxwrapperConfig,
        displayServer = other.displayServer,
        displayRenderer = other.displayRenderer,
        rendererPresentMode = other.rendererPresentMode,
        hdrEnabled = other.hdrEnabled,
        sfCompatMode = other.sfCompatMode,
        useDRI3 = other.useDRI3,
        xrRefreshRate = other.xrRefreshRate,
        xrRenderScale = other.xrRenderScale,
        renderScale = other.renderScale,
        gamescopeOutputResolution = other.gamescopeOutputResolution,
        gamescopeGuestGl = other.gamescopeGuestGl,
        neuralscaleBackend = other.neuralscaleBackend,
        neuralscaleSpoof = other.neuralscaleSpoof,
        neuralscaleSharpness = other.neuralscaleSharpness,
        neuralscalePower = other.neuralscalePower,
        neuralscaleUltraPerf = other.neuralscaleUltraPerf,
        sharpnessEffect = other.sharpnessEffect,
        sharpnessLevel = other.sharpnessLevel,
        sharpnessDenoise = other.sharpnessDenoise,
        lsfgEnabled = other.lsfgEnabled,
        openCompositeEnabled = other.openCompositeEnabled,
    )
    2 -> copy(
        fexcoreVersion = other.fexcoreVersion,
        fexcorePreset = other.fexcorePreset,
        emulator = other.emulator,
        box64Version = other.box64Version,
        box64Preset = other.box64Preset,
    )
    3 -> copy(
        sdlControllerAPI = other.sdlControllerAPI,
        useSteamInput = other.useSteamInput,
        enableXInput = other.enableXInput,
        enableDInput = other.enableDInput,
        dinputMapperType = other.dinputMapperType,
        vibrationIntensity = other.vibrationIntensity,
        externalDisplayMode = other.externalDisplayMode,
        externalDisplaySwap = other.externalDisplaySwap,
    )
    4 -> copy(
        videoPciDeviceID = other.videoPciDeviceID,
        offScreenRenderingMode = other.offScreenRenderingMode,
        videoMemorySize = other.videoMemorySize,
        csmt = other.csmt,
        strictShaderMath = other.strictShaderMath,
        mouseWarpOverride = other.mouseWarpOverride,
    )
    5 -> copy(wincomponents = other.wincomponents)
    6 -> copy(envVars = other.envVars)
    7 -> copy(drives = other.drives)
    8 -> copy(
        startupSelection = other.startupSelection,
        cpuList = other.cpuList,
        cpuListWoW64 = other.cpuListWoW64,
    )
    else -> this
}

// split out of ContainerConfigDialog, which sits at the dex verifier's register limit: anything it adds can fail
// verification at runtime (VerifyError on open). fingerprint runs async on IO; blocks re-entry while in flight.
@Composable
private fun Html5SaveAction(
    unsaved: Boolean,
    modifier: Modifier = Modifier,
    save: (onComplete: () -> Unit) -> Unit,
) {
    var saveInProgress by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val shape = PluviaTheme.shape(8.dp)
    Button(
        onClick = {
            if (saveInProgress) return@Button
            saveInProgress = true
            save { saveInProgress = false }
        },
        enabled = !saveInProgress,
        interactionSource = interactionSource,
        shape = shape,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        modifier = modifier.focusRing(interactionSource, shape, width = 2.dp),
    ) {
        if (saveInProgress) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text = stringResource(R.string.save) + if (unsaved) " *" else "", style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

// tab focus helpers, also kept out of ContainerConfigDialog for the verifier limit.
private class ConfigTabFocus {
    val selectedTab = FocusRequester()
    val content = FocusRequester()
}

private const val CONFIG_KEY_FOCUS_WINDOW_MS = 300L
private var lastConfigKeyDownAt = 0L

private fun configFocusCameFromKey(): Boolean =
    SystemClock.uptimeMillis() - lastConfigKeyDownAt < CONFIG_KEY_FOCUS_WINDOW_MS

// the selected tab holds the requester (open focus); right from any tab enters the content; left or up out of
// the content lands on the selected tab, not the geometrically nearest one. each tab sits in its own group.
private fun Modifier.configTabFocus(isSelected: Boolean, focus: ConfigTabFocus): Modifier =
    focusProperties { right = focus.content }
        .onFocusChanged { state ->
            if (state.hasFocus && !isSelected && !configFocusCameFromKey()) {
                runCatching { focus.selectedTab.requestFocus() }
            }
        }
        .focusGroup()
        .then(if (isSelected) Modifier.focusRequester(focus.selectedTab) else Modifier)

private fun Modifier.configTabContentFocus(focus: ConfigTabFocus): Modifier =
    focusRequester(focus.content)
        .focusProperties {
            onExit = {
                if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Left) {
                    runCatching { focus.selectedTab.requestFocus() }
                }
            }
        }
        .focusGroup()

@Composable
private fun Modifier.dialogRowFocusClip(): Modifier {
    val px = with(LocalDensity.current) { 6.dp.roundToPx() }
    return padding(horizontal = 6.dp)
        .clip(PluviaTheme.shape(8.dp))
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.offset(horizontal = 2 * px))
            layout(constraints.maxWidth, placeable.height) { placeable.place(-px, 0) }
        }
}

@Composable
private fun ConfigDialogActions(
    onClose: () -> Unit,
    html5: Html5DialogOptions?,
    html5Active: Boolean,
    unsaved: Boolean,
    config: ContainerData,
    onSave: (ContainerData) -> Unit,
    row: Boolean = false,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        val shape = PluviaTheme.shape(8.dp)
        val save: @Composable (Modifier) -> Unit = { buttonModifier ->
            if (html5 != null && html5Active) {
                Html5SaveAction(unsaved = unsaved, modifier = buttonModifier) { onComplete -> html5.onSave(config, onComplete) }
            } else {
                val saveInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = { onSave(config) },
                    interactionSource = saveInteraction,
                    shape = shape,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = buttonModifier.focusRing(saveInteraction, shape, width = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.save) + if (unsaved) " *" else "",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
        }
        val cancel: @Composable (Modifier) -> Unit = { buttonModifier ->
            val cancelInteraction = remember { MutableInteractionSource() }
            FilledTonalButton(
                onClick = onClose,
                interactionSource = cancelInteraction,
                shape = shape,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = buttonModifier.focusRing(cancelInteraction, shape, width = 2.dp),
            ) {
                Text(text = stringResource(R.string.cancel), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
        if (row) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                cancel(Modifier.weight(1f).height(40.dp))
                save(Modifier.weight(1f).height(40.dp))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                save(Modifier.fillMaxWidth().height(34.dp))
                cancel(Modifier.fillMaxWidth().height(34.dp))
            }
        }
    }
}

@Composable
private fun ConfigDialogBackdropDim(alpha: Float) {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
            ?: (view as? DialogWindowProvider)?.window
        val original = window?.attributes?.dimAmount
        if (window != null) {
            window.attributes = window.attributes.apply { dimAmount = alpha }
            val controller = WindowCompat.getInsetsController(window, view)
            if (PrefManager.hideStatusBarWhenNotInGame) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (window != null && original != null) {
                window.attributes = window.attributes.apply { dimAmount = original }
            }
        }
    }
}

@Composable
private fun ConfigTabItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    enabled: Boolean,
    interactionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
    iconOnly: Boolean = false,
    onClick: () -> Unit,
) {
    val contentColor = when {
        !enabled -> LocalContentColor.current.copy(alpha = 0.30f)
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> LocalContentColor.current
    }
    val shape = PluviaTheme.shape(8.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (iconOnly) 40.dp else 32.dp)
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .onFocusChanged { state ->
                if (state.isFocused && enabled && configFocusCameFromKey()) onClick()
            }
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = if (iconOnly) Alignment.Center else Alignment.CenterStart,
    ) {
        if (iconOnly) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
        } else {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(text = label, color = contentColor, fontSize = 13.sp, maxLines = 2)
            }
        }
    }
}

// opens on the selected tab. a tab change (L1/R1) moves focus to the new tab: the old tab's content, which may
// have held it, is gone.
@Composable
private fun ConfigTabFocusEffects(focus: ConfigTabFocus, selectedTab: MutableIntState) {
    FocusOnOpen(focus.selectedTab)
    val tab = selectedTab.intValue
    val inputModeManager = LocalInputModeManager.current
    val shownTab = remember { mutableIntStateOf(tab) }
    LaunchedEffect(tab) {
        if (tab == shownTab.intValue) return@LaunchedEffect
        shownTab.intValue = tab
        if (inputModeManager.inputMode == InputMode.Keyboard) focus.selectedTab.requestFocusAfterLayout()
    }
}

// controller shoulder buttons cycle the tabs: R1/R2 forward, L1/L2 back (both wrap). on the scaffold, so it
// fires wherever focus is in the dialog, top bar included.
private fun Modifier.tabBumpers(selectedTab: MutableIntState): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    lastConfigKeyDownAt = SystemClock.uptimeMillis()
    when (event.key) {
        Key.ButtonR1, Key.ButtonR2 -> {
            selectedTab.intValue = (selectedTab.intValue + 1) % CONFIG_TAB_COUNT
            true
        }
        Key.ButtonL1, Key.ButtonL2 -> {
            selectedTab.intValue = (selectedTab.intValue - 1 + CONFIG_TAB_COUNT) % CONFIG_TAB_COUNT
            true
        }
        else -> false
    }
}

// general, graphics, emulation, controller, wine, win components, environment, drives, advanced
private const val CONFIG_TAB_COUNT = 9

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContainerConfigDialog(
    visible: Boolean = true,
    default: Boolean = false,
    title: String,
    initialConfig: ContainerData = ContainerData(),
    onDismissRequest: () -> Unit,
    onSave: (ContainerData) -> Unit,
    // null (e.g. the default-config dialog) = wine only.
    html5: Html5DialogOptions? = null,
) {
    if (visible) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val installScope = remember {
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }
        DisposableEffect(Unit) {
            onDispose {
                installScope.cancel()
            }
        }

        val configState = rememberSaveable(stateSaver = ContainerData.Saver) {
            mutableStateOf(initialConfig)
        }
        var config by configState

        val staticData = rememberContainerConfigDialogStaticData()
        val screenSizes = staticData.screenSizes
        val baseGraphicsDrivers = staticData.baseGraphicsDrivers

        // the html5 controller tab saves to WebViewContainer, which the ContainerData dirty check can't see;
        // this drives the * indicator and unsaved-changes prompt instead.
        val graphicsDriversRef = remember { mutableStateOf(baseGraphicsDrivers.toMutableList()) }
        var graphicsDrivers by graphicsDriversRef
        val dxWrappers = staticData.dxWrappers
        val displayRenderers = staticData.displayRenderers
        // Start with defaults from resources (modern: un-greyed comes from on-disk + manifest)
        val dxvkVersionsBase = ManifestComponentHelper.bundledDxWrapperBase(staticData.dxvkVersionsBase)
        val vkd3dVersionsBase = ManifestComponentHelper.bundledDxWrapperBase(staticData.vkd3dVersionsBase)
        val audioDrivers = staticData.audioDrivers
        val gpuCards = staticData.gpuCards
        val presentModes = staticData.presentModes
        val rendererPresentModes = staticData.rendererPresentModes
        val resourceTypes = staticData.resourceTypes
        val bcnEmulationEntries = staticData.bcnEmulationEntries
        val bcnEmulationTypeEntries = staticData.bcnEmulationTypeEntries
        val sharpnessEffects = staticData.sharpnessEffects
        val sharpnessDisplayItems = staticData.sharpnessDisplayItems
        val renderingModes = staticData.renderingModes
        val videoMemSizes = staticData.videoMemSizes
        val mouseWarps = staticData.mouseWarps
        val externalDisplayModes = staticData.externalDisplayModes
        val winCompOpts = staticData.winCompOpts
        val box64Versions = staticData.box64Versions
        val wowBox64VersionsBase = staticData.wowBox64VersionsBase
        val box64BionicVersionsBase = staticData.box64BionicVersionsBase
        val box64Presets = staticData.box64Presets
        val fexcoreVersionsBase = staticData.fexcoreVersionsBase
        val fexcorePresets = staticData.fexcorePresets
        val fexcoreTSOPresets = staticData.fexcoreTSOPresets
        val fexcoreX87Presets = staticData.fexcoreX87Presets
        val fexcoreMultiblockValues = staticData.fexcoreMultiblockValues
        val startupSelectionEntries = staticData.startupSelectionEntries
        val turnipVersions = staticData.turnipVersions
        val virglVersions = staticData.virglVersions
        val zinkVersions = staticData.zinkVersions
        val vortekVersions = staticData.vortekVersions
        val adrenoVersions = staticData.adrenoVersions
        val sd8EliteVersions = staticData.sd8EliteVersions
        val containerVariants = visibleContainerVariants(staticData.containerVariants, html5, initialConfig.containerVariant)
        val bionicWineEntriesBase = staticData.bionicWineEntriesBase
        val glibcWineEntriesBase = staticData.glibcWineEntriesBase
        val bionicWineEntriesRef = remember { mutableStateOf(bionicWineEntriesBase) }
        var bionicWineEntries by bionicWineEntriesRef
        val glibcWineEntriesRef = remember { mutableStateOf(glibcWineEntriesBase) }
        var glibcWineEntries by glibcWineEntriesRef
        val emulatorEntries = staticData.emulatorEntries
        val bionicGraphicsDrivers = staticData.bionicGraphicsDrivers
        val baseWrapperVersions = staticData.baseWrapperVersions
        val wrapperVersionsRef = remember { mutableStateOf(baseWrapperVersions) }
        var wrapperVersions by wrapperVersionsRef
        val dxvkVersionsAllRef = remember { mutableStateOf(dxvkVersionsBase) }
        var dxvkVersionsAll by dxvkVersionsAllRef
        val componentAvailabilityRef = remember { mutableStateOf<ManifestComponentHelper.ComponentAvailability?>(null) }
        var componentAvailability by componentAvailabilityRef
        var manifestInstallInProgress by remember { mutableStateOf(false) }
        var showManifestDownloadDialog by remember { mutableStateOf(false) }
        var manifestDownloadProgress by remember { mutableStateOf(-1f) }
        var manifestDownloadLabel by remember { mutableStateOf("") }
        var versionsLoaded by remember { mutableStateOf(false) }
        val showCustomResolutionDialogRef = remember { mutableStateOf(false) }
        var showCustomResolutionDialog by showCustomResolutionDialogRef
        val customResolutionValidationErrorRef = remember { mutableStateOf<String?>(null) }
        var customResolutionValidationError by customResolutionValidationErrorRef

        LaunchedEffect(visible) {
            if (visible) {
                showCustomResolutionDialog = false
                customResolutionValidationError = null
            }
        }

        val languages = staticData.languages
        val availability = componentAvailability
        val manifestData = availability?.manifest ?: ManifestData.empty()
        val installedLists = availability?.installed

        val isBionicVariant = config.containerVariant.equals(Container.BIONIC, ignoreCase = true)
        val manifestDownloadMessage = if (manifestDownloadLabel.isNotEmpty()) {
            stringResource(R.string.manifest_downloading_item, manifestDownloadLabel)
        } else {
            stringResource(R.string.downloading)
        }

        val manifestDxvk = manifestData.items[ManifestContentTypes.DXVK].orEmpty()
        val manifestVkd3d = manifestData.items[ManifestContentTypes.VKD3D].orEmpty()
        val manifestBox64 = manifestData.items[ManifestContentTypes.BOX64].orEmpty()
        val manifestWowBox64 = manifestData.items[ManifestContentTypes.WOWBOX64].orEmpty()
        val manifestFexcore = manifestData.items[ManifestContentTypes.FEXCORE].orEmpty()
        val manifestDrivers = manifestData.items[ManifestContentTypes.DRIVER].orEmpty()
        val manifestWine = manifestData.items[ManifestContentTypes.WINE].orEmpty()
        val manifestProton = manifestData.items[ManifestContentTypes.PROTON].orEmpty()

        val installedDxvk = installedLists?.dxvk.orEmpty()
        val installedVkd3d = installedLists?.vkd3d.orEmpty()
        val installedBox64 = installedLists?.box64.orEmpty()
        val installedWowBox64 = installedLists?.wowBox64.orEmpty()
        val installedFexcore = installedLists?.fexcore.orEmpty()
        val installedWine = installedLists?.wine.orEmpty()
        val installedProton = installedLists?.proton.orEmpty()
        val installedWrapperDrivers = availability?.installedDrivers.orEmpty()
        val installedWrappers = installedLists?.wrapper.orEmpty()

        val bionicGraphicsDriversMerged = remember(bionicGraphicsDrivers, installedWrappers) {
            (bionicGraphicsDrivers + installedWrappers.map { "Wrapper-$it" }).distinct()
        }

        val dxvkOptions = remember(dxvkVersionsBase, installedDxvk, manifestDxvk, config.wineVersion) {
            ManifestComponentHelper.buildVersionOptionList(dxvkVersionsBase, installedDxvk, manifestDxvk, config.wineVersion)
        }
        val vkd3dOptions = remember(vkd3dVersionsBase, installedVkd3d, manifestVkd3d, config.wineVersion) {
            ManifestComponentHelper.buildVersionOptionList(vkd3dVersionsBase, installedVkd3d, manifestVkd3d, config.wineVersion)
        }
        val box64Options = remember(box64Versions, installedBox64, manifestBox64) {
            ManifestComponentHelper.buildVersionOptionList(box64Versions, installedBox64, manifestBox64)
        }
        val box64BionicOptions = remember(box64BionicVersionsBase, installedBox64, manifestBox64) {
            ManifestComponentHelper.buildVersionOptionList(box64BionicVersionsBase, installedBox64, manifestBox64)
        }
        val wowBox64Options = remember(wowBox64VersionsBase, installedWowBox64, manifestWowBox64) {
            ManifestComponentHelper.buildVersionOptionList(wowBox64VersionsBase, installedWowBox64, manifestWowBox64)
        }
        val fexcoreOptions = remember(fexcoreVersionsBase, installedFexcore, manifestFexcore) {
            ManifestComponentHelper.buildVersionOptionList(fexcoreVersionsBase, installedFexcore, manifestFexcore)
        }
        val gpuFamily = remember { ManifestComponentHelper.gpuFamily(GPUInformation.getRenderer(context)) }
        val savedWrapperVersion = KeyValueSet(config.graphicsDriverConfig).get("version", DefaultVersion.WRAPPER)
        val wrapperOptions = remember(baseWrapperVersions, installedWrapperDrivers, manifestDrivers, savedWrapperVersion) {
            val (base, manifest) = ManifestComponentHelper.graphicsDriversForGpu(
                baseWrapperVersions, manifestDrivers, gpuFamily, savedWrapperVersion,
            )
            ManifestComponentHelper.buildVersionOptionList(base, installedWrapperDrivers, manifest)
        }

        val bionicWineManifest = remember(manifestWine, manifestProton) {
            ManifestComponentHelper.filterManifestByVariant(manifestWine, "bionic") +
                ManifestComponentHelper.filterManifestByVariant(manifestProton, "bionic")
        }
        val glibcWineManifest = remember(manifestWine, manifestProton) {
            ManifestComponentHelper.filterManifestByVariant(manifestWine, "glibc") +
                ManifestComponentHelper.filterManifestByVariant(manifestProton, "glibc")
        }
        val bionicWineOptions = remember(bionicWineEntriesBase, installedWine, installedProton, bionicWineManifest) {
            ManifestComponentHelper.buildVersionOptionList(bionicWineEntriesBase, installedWine + installedProton, bionicWineManifest)
        }
        val glibcWineOptions = remember(glibcWineEntriesBase, glibcWineManifest) {
            ManifestComponentHelper.buildVersionOptionList(glibcWineEntriesBase, emptyList(), glibcWineManifest)
        }

        val dxvkManifestById = remember(manifestDxvk) {
            manifestDxvk.associateBy { it.id }
        }
        val vkd3dManifestById = remember(manifestVkd3d) {
            manifestVkd3d.associateBy { it.id }
        }
        val box64ManifestById = remember(manifestBox64) {
            manifestBox64.associateBy { it.id }
        }
        val wowBox64ManifestById = remember(manifestWowBox64) {
            manifestWowBox64.associateBy { it.id }
        }
        val fexcoreManifestById = remember(manifestFexcore) {
            manifestFexcore.associateBy { it.id }
        }
        val wrapperManifestById = remember(manifestDrivers) {
            manifestDrivers.associateBy { it.id }
        }
        val bionicWineManifestById = remember(bionicWineManifest) {
            bionicWineManifest.associateBy { it.id }
        }
        val glibcWineManifestById = remember(glibcWineManifest) {
            glibcWineManifest.associateBy { it.id }
        }

        suspend fun refreshInstalledLists() {
            val availabilityUpdated = ManifestComponentHelper.loadComponentAvailability(context)
            componentAvailability = availabilityUpdated

            val installed = availabilityUpdated.installed

            wrapperVersions = (baseWrapperVersions + availabilityUpdated.installedDrivers).distinct()
            bionicWineEntries = (bionicWineEntriesBase + installed.proton + installed.wine).distinct()
            glibcWineEntries = glibcWineEntriesBase
        }

        LaunchedEffect(Unit) {
            refreshInstalledLists()
            versionsLoaded = true
        }

        fun launchManifestInstall(
            entry: ManifestEntry,
            label: String,
            isDriver: Boolean,
            expectedType: ContentProfile.ContentType?,
            onInstalled: () -> Unit,
        ) {
            if (manifestInstallInProgress) return
            manifestInstallInProgress = true
            showManifestDownloadDialog = true
            manifestDownloadProgress = -1f
            manifestDownloadLabel = label
            SnackbarManager.show(context.getString(R.string.manifest_downloading_item, label))
            installScope.launch {
                try {
                    val result = ManifestInstaller.installManifestEntry(
                        context = context,
                        entry = entry,
                        isDriver = isDriver,
                        contentType = expectedType,
                        onProgress = { progress ->
                            val clamped = progress.coerceIn(0f, 1f)
                            installScope.launch(Dispatchers.Main.immediate) {
                                manifestDownloadProgress = clamped
                            }
                        },
                    )
                    if (result.success) {
                        refreshInstalledLists()
                        onInstalled()
                    }
                    SnackbarManager.show(result.message)
                } finally {
                    manifestInstallInProgress = false
                    showManifestDownloadDialog = false
                    manifestDownloadProgress = -1f
                    manifestDownloadLabel = ""
                }
            }
        }

        fun launchManifestContentInstall(
            entry: ManifestEntry,
            expectedType: ContentProfile.ContentType,
            onInstalled: () -> Unit,
        ) = launchManifestInstall(
            entry = entry,
            label = entry.id,
            isDriver = false,
            expectedType = expectedType,
            onInstalled = onInstalled,
        )

        fun launchManifestDriverInstall(entry: ManifestEntry, onInstalled: () -> Unit) =
            launchManifestInstall(
                entry = entry,
                label = entry.id,
                isDriver = true,
                expectedType = null,
                onInstalled = onInstalled,
            )

        fun launchSteamAppDownload(appId: Int, label: String, onDownloaded: () -> Unit) {
            if (manifestInstallInProgress) return
            val downloadInfo = SteamService.downloadApp(appId, SteamDownloadMode.UPDATE) ?: run {
                onDownloaded()
                return
            }
            manifestInstallInProgress = true
            showManifestDownloadDialog = true
            manifestDownloadProgress = downloadInfo.getProgress().coerceIn(0f, 1f)
            manifestDownloadLabel = label
            SnackbarManager.show(context.getString(R.string.manifest_downloading_item, label))

            val progressListener: (Float) -> Unit = { progress ->
                installScope.launch(Dispatchers.Main.immediate) {
                    manifestDownloadProgress = progress.coerceIn(0f, 1f)
                }
            }
            downloadInfo.addProgressListener(progressListener)

            installScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        downloadInfo.awaitCompletion(timeoutMs = 7L * 24L * 60L * 60L * 1000L)
                    }
                    onDownloaded()
                } finally {
                    downloadInfo.removeProgressListener(progressListener)
                    manifestInstallInProgress = false
                    showManifestDownloadDialog = false
                    manifestDownloadProgress = -1f
                    manifestDownloadLabel = ""
                }
            }
        }
        // Vortek/Adreno graphics driver config (vkMaxVersion, imageCacheSize, exposedDeviceExtensions)
        val vkMaxVersionIndexRef = rememberSaveable { mutableIntStateOf(3) }
        var vkMaxVersionIndex by vkMaxVersionIndexRef
        val imageCacheIndexRef = rememberSaveable { mutableIntStateOf(2) }
        var imageCacheIndex by imageCacheIndexRef
        // Exposed device extensions selection indices; populated dynamically when UI opens
        val exposedExtIndicesRef = rememberSaveable { mutableStateOf(listOf<Int>()) }
        var exposedExtIndices by exposedExtIndicesRef
        val inspectionMode = LocalInspectionMode.current
        val gpuExtensions = remember(inspectionMode, config.containerVariant) {
            val extensions = if (inspectionMode) {
                listOf(
                    "VK_KHR_swapchain",
                    "VK_KHR_maintenance1",
                    "VK_KHR_timeline_semaphore",
                )
            } else {
                GPUHelper.vkGetDeviceExtensions().toList()
            }
            if (config.containerVariant.equals(Container.BIONIC, ignoreCase = true)) {
                (extensions + "VK_KHR_win32_keyed_mutex").distinct()
            } else {
                extensions
            }
        }
        LaunchedEffect(config.graphicsDriverConfig, gpuExtensions) {
            val cfg = KeyValueSet(config.graphicsDriverConfig)
            // Sync Vulkan version index from config
            run {
                val options = listOf("1.0", "1.1", "1.2", "1.3")
                val current = cfg.get("vkMaxVersion", "1.3")
                vkMaxVersionIndex = options.indexOf(current).takeIf { it >= 0 } ?: 3
            }
            // Sync Image cache index from config
            run {
                val options = listOf("64", "128", "256", "512", "1024")
                val current = cfg.get("imageCacheSize", "256")
                imageCacheIndex = options.indexOf(current).let { if (it >= 0) it else 2 }
            }
            val valStr = cfg.get("exposedDeviceExtensions", "all")
            exposedExtIndices = if (valStr == "all" || valStr.isEmpty()) {
                gpuExtensions.indices.toList()
            } else {
                valStr.split("|").mapNotNull { ext -> gpuExtensions.indexOf(ext).takeIf { it >= 0 } }
            }
        }

        // Emulator selections (shown for bionic variant): 64-bit and 32-bit
        val emulator64IndexRef = rememberSaveable {
            val idx = when {
                config.wineVersion.contains("x86_64", true) -> 1
                config.wineVersion.contains("arm64ec", true) -> 0
                else -> 0
            }
            mutableIntStateOf(idx)
        }
        var emulator64Index by emulator64IndexRef
        val emulator32IndexRef = rememberSaveable {
            val current = config.emulator.ifEmpty { Container.DEFAULT_EMULATOR }
            val idx = emulatorEntries.indexOfFirst { it.equals(current, true) }.coerceAtLeast(0)
            mutableIntStateOf(idx)
        }
        var emulator32Index by emulator32IndexRef

        // Keep emulator defaults in sync when wineVersion changes
        LaunchedEffect(config.wineVersion) {
            if (config.wineVersion.contains("x86_64", true)) {
                emulator64Index = 1 // Box64
                emulator32Index = 1 // Box64
                // lock both later via enabled flags
            } else if (config.wineVersion.contains("arm64ec", true)) {
                emulator64Index = 0 // FEXCore
                if (emulator32Index !in 0..1) emulator32Index = 0
                // Leave 32-bit editable between FEXCore(0) and Box64(1)
            }
        }
        // Max Device Memory (MB) for Vortek/Adreno
        val maxDeviceMemoryIndexRef = rememberSaveable { mutableIntStateOf(4) } // default 4096
        var maxDeviceMemoryIndex by maxDeviceMemoryIndexRef
        LaunchedEffect(config.graphicsDriverConfig) {
            val cfg = KeyValueSet(config.graphicsDriverConfig)
            val options = listOf("0", "512", "1024", "2048", "4096")
            val current = cfg.get("maxDeviceMemory", "4096")
            val found = options.indexOf(current)
            maxDeviceMemoryIndex = if (found >= 0) found else 4
        }

        // Bionic-specific state
        val bionicDriverIndexRef = rememberSaveable {
            val idx = bionicGraphicsDriversMerged.indexOfFirst { StringUtils.parseIdentifier(it) == config.graphicsDriver }
            mutableIntStateOf(if (idx >= 0) idx else 0)
        }
        var bionicDriverIndex by bionicDriverIndexRef
        val wrapperVersionIndexRef = rememberSaveable { mutableIntStateOf(0) }
        var wrapperVersionIndex by wrapperVersionIndexRef
        val presentModeIndexRef = rememberSaveable { mutableIntStateOf(0) }
        var presentModeIndex by presentModeIndexRef
        val rendererPresentModeIndexRef = rememberSaveable { mutableIntStateOf(0) }
        var rendererPresentModeIndex by rendererPresentModeIndexRef
        val resourceTypeIndexRef = rememberSaveable { mutableIntStateOf(0) }
        var resourceTypeIndex by resourceTypeIndexRef
        val bcnEmulationIndexRef = rememberSaveable { mutableIntStateOf(0) }
        var bcnEmulationIndex by bcnEmulationIndexRef
        val bcnEmulationTypeIndexRef = rememberSaveable { mutableIntStateOf(0) }
        var bcnEmulationTypeIndex by bcnEmulationTypeIndexRef
        val bcnEmulationCacheEnabledRef = rememberSaveable { mutableStateOf(false) }
        var bcnEmulationCacheEnabled by bcnEmulationCacheEnabledRef
        val disablePresentWaitCheckedRef = rememberSaveable { mutableStateOf(false) }
        var disablePresentWaitChecked by disablePresentWaitCheckedRef
        val syncEveryFrameCheckedRef = rememberSaveable { mutableStateOf(false) }
        var syncEveryFrameChecked by syncEveryFrameCheckedRef
        val sharpnessEffectIndexRef = rememberSaveable {
            val idx = sharpnessEffects.indexOfFirst { it.equals(config.sharpnessEffect, true) }.coerceAtLeast(0)
            mutableIntStateOf(idx)
        }
        var sharpnessEffectIndex by sharpnessEffectIndexRef
        val sharpnessLevelRef = rememberSaveable { mutableIntStateOf(config.sharpnessLevel.coerceIn(0, 100)) }
        var sharpnessLevel by sharpnessLevelRef
        val sharpnessDenoiseRef = rememberSaveable { mutableIntStateOf(config.sharpnessDenoise.coerceIn(0, 100)) }
        var sharpnessDenoise by sharpnessDenoiseRef
        val vibrationIntensityRef = rememberSaveable { mutableIntStateOf(config.vibrationIntensity.coerceIn(0, 100)) }
        var vibrationIntensity by vibrationIntensityRef
        val adrenotoolsTurnipCheckedRef = rememberSaveable {
            val cfg = KeyValueSet(config.graphicsDriverConfig)
            mutableStateOf(cfg.get("adrenotoolsTurnip", "1") != "0")
        }
        var adrenotoolsTurnipChecked by adrenotoolsTurnipCheckedRef
        LaunchedEffect(config.graphicsDriverConfig, config.rendererPresentMode) {
            val cfg = KeyValueSet(config.graphicsDriverConfig)
            val presentMode = cfg.get("presentMode", "mailbox")
            val defaultPresentIdx = presentModes.indexOfFirst { it.equals("mailbox", true) }.takeIf { it >= 0 } ?: 0
            presentModeIndex =
                presentModes.indexOfFirst { it.equals(presentMode, true) }.let { if (it >= 0) it else defaultPresentIdx }

            val storedRendererPm = config.rendererPresentMode.ifEmpty { "fifo" }
            val defaultRendererPresentIdx = rendererPresentModes.indexOfFirst { it.equals("fifo", true) }.takeIf { it >= 0 } ?: 0
            rendererPresentModeIndex =
                rendererPresentModes.indexOfFirst { it.equals(storedRendererPm, true) }.let { if (it >= 0) it else defaultRendererPresentIdx }

            val resourceType = cfg.get("resourceType", "auto")
            val defaultResourceIdx = resourceTypes.indexOfFirst { it.equals("auto", true) }.takeIf { it >= 0 } ?: 0
            resourceTypeIndex =
                resourceTypes.indexOfFirst { it.equals(resourceType, true) }.let { if (it >= 0) it else defaultResourceIdx }

            val bcnMode = cfg.get("bcnEmulation", "auto")
            val defaultBcnIdx = bcnEmulationEntries.indexOfFirst { it.equals("auto", true) }.takeIf { it >= 0 } ?: 0
            bcnEmulationIndex =
                bcnEmulationEntries.indexOfFirst { it.equals(bcnMode, true) }.let { if (it >= 0) it else defaultBcnIdx }

            val bcnType = cfg.get("bcnEmulationType", bcnEmulationTypeEntries.firstOrNull().orEmpty())
            val defaultBcnTypeIdx = bcnEmulationTypeEntries.indexOfFirst { it.equals(bcnType, true) }.takeIf { it >= 0 } ?: 0
            bcnEmulationTypeIndex = defaultBcnTypeIdx

            bcnEmulationCacheEnabled = cfg.get("bcnEmulationCache", "1") == "1"
            disablePresentWaitChecked = cfg.get("disablePresentWait", "0") == "1"

            val syncRaw = cfg.get("syncFrame").ifEmpty { cfg.get("frameSync", "0") }
            syncEveryFrameChecked = syncRaw == "1" || syncRaw.equals("Always", true)

            adrenotoolsTurnipChecked = cfg.get("adrenotoolsTurnip", "1") != "0"
        }

        LaunchedEffect(config.sharpnessEffect, config.sharpnessLevel, config.sharpnessDenoise) {
            sharpnessEffectIndex = sharpnessEffects.indexOfFirst { it.equals(config.sharpnessEffect, true) }.coerceAtLeast(0)
            sharpnessLevel = config.sharpnessLevel.coerceIn(0, 100)
            sharpnessDenoise = config.sharpnessDenoise.coerceIn(0, 100)
        }

        LaunchedEffect(config.vibrationIntensity) {
            vibrationIntensity = config.vibrationIntensity.coerceIn(0, 100)
        }

        LaunchedEffect(versionsLoaded, wrapperOptions, config.graphicsDriverConfig) {
            if (!versionsLoaded) return@LaunchedEffect
            val cfg = KeyValueSet(config.graphicsDriverConfig)
            val ver = cfg.get("version", DefaultVersion.WRAPPER)
            val newIdx = wrapperOptions.ids.indexOfFirst { it.equals(ver, true) }.coerceAtLeast(0)
            if (wrapperVersionIndex != newIdx) wrapperVersionIndex = newIdx
        }

        LaunchedEffect(bionicGraphicsDriversMerged, config.graphicsDriver) {
            val newIdx = bionicGraphicsDriversMerged.indexOfFirst { StringUtils.parseIdentifier(it) == config.graphicsDriver }
            if (newIdx >= 0 && bionicDriverIndex != newIdx) bionicDriverIndex = newIdx
        }

        val screenSizeIndexRef = rememberSaveable {
            val searchIndex = screenSizes.indexOfFirst { it.contains(config.screenSize) }
            mutableIntStateOf(if (searchIndex > 0) searchIndex else 0)
        }
        var screenSizeIndex by screenSizeIndexRef
        val customScreenWidthRef = rememberSaveable {
            val searchIndex = screenSizes.indexOfFirst { it.contains(config.screenSize) }
            mutableStateOf(
                if (searchIndex <= 0) config.screenSize.split("x").getOrElse(0) { "1280" } else "1280"
            )
        }
        var customScreenWidth by customScreenWidthRef
        val customScreenHeightRef = rememberSaveable {
            val searchIndex = screenSizes.indexOfFirst { it.contains(config.screenSize) }
            mutableStateOf(
                if (searchIndex <= 0) config.screenSize.split("x").getOrElse(1) { "720" } else "720"
            )
        }
        var customScreenHeight by customScreenHeightRef
        val graphicsDriverIndexRef = rememberSaveable {
            val driverIndex = graphicsDrivers.indexOfFirst { StringUtils.parseIdentifier(it) == config.graphicsDriver }
            mutableIntStateOf(if (driverIndex >= 0) driverIndex else 0)
        }
        var graphicsDriverIndex by graphicsDriverIndexRef

        // Function to get the appropriate version list based on the selected graphics driver
        fun getVersionsForDriver(): List<String> {
            val driverType = StringUtils.parseIdentifier(graphicsDrivers[graphicsDriverIndex])
            return when (driverType) {
                "turnip" -> turnipVersions
                "virgl" -> virglVersions
                "vortek" -> vortekVersions
                "adreno" -> adrenoVersions
                "sd-8-elite" -> sd8EliteVersions
                else -> zinkVersions
            }
        }

        fun getVersionsForBox64(): VersionOptionList {
            return if (config.containerVariant.equals(Container.GLIBC, ignoreCase = true)) {
                box64Options
            } else if (config.wineVersion.contains("x86_64", true)) {
                box64BionicOptions
            } else if (config.wineVersion.contains("arm64ec", true)) {
                wowBox64Options
            } else {
                box64Options
            }
        }

        fun getStartupSelectionOptions(): List<String> {
            if (config.containerVariant.equals(Container.GLIBC)) {
                return startupSelectionEntries
            } else {
                return startupSelectionEntries.subList(0, 2)
            }
        }
        val dxWrapperIndexRef = rememberSaveable {
            val driverIndex = dxWrappers.indexOfFirst { StringUtils.parseIdentifier(it) == DxWrapperSelection.entryOf(config.dxwrapper) }
            mutableIntStateOf(if (driverIndex >= 0) driverIndex else 0)
        }
        val displayRendererIndexRef = rememberSaveable {
            val driverIndex = displayRenderers.indexOfFirst { StringUtils.parseIdentifier(it) == config.displayRenderer }
            mutableIntStateOf(if (driverIndex >= 0) driverIndex else 0)
        }
        var dxWrapperIndex by dxWrapperIndexRef

        val dxvkVersionIndexRef = rememberSaveable { mutableIntStateOf(0) }
        var dxvkVersionIndex by dxvkVersionIndexRef

        // VKD3D version control (forced depending on driver)
        fun vkd3dForcedVersion(): String {
            val driverType = StringUtils.parseIdentifier(graphicsDrivers[graphicsDriverIndex])
            val isVortekLike = config.containerVariant.equals(Container.GLIBC) && driverType == "vortek" || driverType == "adreno" || driverType == "sd-8-elite"
            return if (isVortekLike) "2.6" else if (isBionicVariant) DefaultVersion.VKD3D else DefaultVersion.VKD3D_BUNDLED
        }

        val graphicsDriverVersionIndexRef = rememberSaveable {
            val version = config.graphicsDriverVersion
            val driverIndex = if (version.isEmpty()) 0
            else getVersionsForDriver().indexOfFirst { it == version }.let { if (it >= 0) it else 0 }
            mutableIntStateOf(driverIndex)
        }
        var graphicsDriverVersionIndex by graphicsDriverVersionIndexRef
        fun currentDxvkContext(): ManifestComponentHelper.DxvkContext =
            ManifestComponentHelper.buildDxvkContext(
                containerVariant = config.containerVariant,
                graphicsDrivers = graphicsDrivers,
                graphicsDriverIndex = graphicsDriverIndex,
                inspectionMode = inspectionMode,
                isBionicVariant = isBionicVariant,
                dxvkVersionsBase = dxvkVersionsBase,
                dxvkOptions = dxvkOptions,
            )
        // Keep dxwrapperConfig in sync when VKD3D selected
        LaunchedEffect(graphicsDriverIndex, dxWrapperIndex) {
            if (config.dxwrapper == DxWrapperSelection.VKD3D) {
                val kvs = KeyValueSet(config.dxwrapperConfig)
                if (kvs.get("vkd3dVersion").isEmpty()) {
                    kvs.put("vkd3dVersion", vkd3dForcedVersion())
                }
                // Ensure a default VKD3D feature level is set
                if (kvs.get("vkd3dFeatureLevel").isEmpty()) {
                    kvs.put("vkd3dFeatureLevel", "12_1")
                }
                config = config.copy(dxwrapperConfig = kvs.toString())
            }
        }

        LaunchedEffect(versionsLoaded, dxvkOptions, dxvkVersionsBase, graphicsDriverIndex, dxWrapperIndex, config.dxwrapperConfig) {
            if (!versionsLoaded) return@LaunchedEffect
            val kvs = KeyValueSet(config.dxwrapperConfig)
            val configuredVersion = kvs.get("version")
            if (configuredVersion.isEmpty()) return@LaunchedEffect
            val context = currentDxvkContext()
            if (context.ids.isEmpty()) return@LaunchedEffect
            val normalizedConfiguredVersion = StringUtils.parseIdentifier(configuredVersion)
            val foundIndex = context.ids.indexOfFirst {
                it == configuredVersion || StringUtils.parseIdentifier(it) == normalizedConfiguredVersion
            }
            val defaultDxvk = if (isBionicVariant) DefaultVersion.DXVK else DefaultVersion.DXVK_BUNDLED
            val defaultIndex = context.ids.indexOfFirst {
                it == defaultDxvk || StringUtils.parseIdentifier(it) == StringUtils.parseIdentifier(defaultDxvk)
            }.coerceAtLeast(0)
            val newIdx = if (foundIndex >= 0) foundIndex else defaultIndex
            if (dxvkVersionIndex != newIdx) dxvkVersionIndex = newIdx
        }
        // When DXVK version defaults to an 'async' build, enable DXVK_ASYNC by default
        LaunchedEffect(versionsLoaded, dxvkVersionIndex, graphicsDriverIndex, dxWrapperIndex) {
            if (!versionsLoaded) return@LaunchedEffect
            val context = currentDxvkContext()
            if (context.ids.isEmpty()) return@LaunchedEffect
            if (dxvkVersionIndex !in context.ids.indices) dxvkVersionIndex = 0

            // Ensure index within range or default
            val selectedVersion = context.ids.getOrNull(dxvkVersionIndex).orEmpty()
            val version = if (selectedVersion.isEmpty()) {
                if (context.isVortekLike) "async-1.10.3" else if (isBionicVariant) DefaultVersion.DXVK else DefaultVersion.DXVK_BUNDLED
            } else selectedVersion
            val envSet = EnvVars(config.envVars)
            // Update dxwrapperConfig version regardless of wrapper type (allows DXVK config even when VKD3D is selected)
            val kvs = KeyValueSet(config.dxwrapperConfig)
            val currentVersion = kvs.get("version")
            // Always allow DXVK version updates (removed wrapper type restriction)
            // Check if we need to update - only if current version doesn't match selected version
            val needsUpdate = currentVersion.isEmpty() ||
                (currentVersion != version && StringUtils.parseIdentifier(currentVersion) != StringUtils.parseIdentifier(version))
            if (needsUpdate) {
                kvs.put("version", version)
            }
            ManifestComponentHelper.putAsyncFlags(kvs, version)
            config = config.copy(envVars = envSet.toString(), dxwrapperConfig = kvs.toString())
        }
        val audioDriverIndexRef = rememberSaveable {
            val driverIndex = audioDrivers.indexOfFirst { StringUtils.parseIdentifier(it) == config.audioDriver }
            mutableIntStateOf(if (driverIndex >= 0) driverIndex else 0)
        }
        var audioDriverIndex by audioDriverIndexRef
        val gpuNameIndexRef = rememberSaveable {
            val gpuInfoIndex = gpuCards.values.indexOfFirst { it.deviceId == config.videoPciDeviceID }
            mutableIntStateOf(if (gpuInfoIndex >= 0) gpuInfoIndex else 0)
        }
        var gpuNameIndex by gpuNameIndexRef
        val renderingModeIndexRef = rememberSaveable {
            val index = renderingModes.indexOfFirst { it.lowercase() == config.offScreenRenderingMode }
            mutableIntStateOf(if (index >= 0) index else 0)
        }
        var renderingModeIndex by renderingModeIndexRef
        val videoMemIndexRef = rememberSaveable {
            val index = videoMemSizes.indexOfFirst { StringUtils.parseNumber(it) == config.videoMemorySize }
            mutableIntStateOf(if (index >= 0) index else 0)
        }
        var videoMemIndex by videoMemIndexRef
        val mouseWarpIndexRef = rememberSaveable {
            val index = mouseWarps.indexOfFirst { it.lowercase() == config.mouseWarpOverride }
            mutableIntStateOf(if (index >= 0) index else 0)
        }
        var mouseWarpIndex by mouseWarpIndexRef
        val externalDisplayModeIndexRef = rememberSaveable {
            val index = when (config.externalDisplayMode.lowercase()) {
                Container.EXTERNAL_DISPLAY_MODE_TOUCHPAD -> 1
                Container.EXTERNAL_DISPLAY_MODE_KEYBOARD -> 2
                Container.EXTERNAL_DISPLAY_MODE_HYBRID -> 3
                else -> 0
            }
            mutableIntStateOf(index)
        }
        var externalDisplayModeIndex by externalDisplayModeIndexRef
        val languageIndexRef = rememberSaveable {
            val idx = languages.indexOfFirst { it == config.language.lowercase() }
            mutableIntStateOf(if (idx >= 0) idx else languages.indexOf("english"))
        }
        var languageIndex by languageIndexRef

        var dismissDialogState by rememberSaveable(stateSaver = MessageDialogState.Saver) {
            mutableStateOf(MessageDialogState(visible = false))
        }
        val showEnvVarCreateDialogRef = rememberSaveable { mutableStateOf(false) }
        var showEnvVarCreateDialog by showEnvVarCreateDialogRef
        val showAddDriveDialogRef = rememberSaveable { mutableStateOf(false) }
        val selectedDriveLetterRef = rememberSaveable { mutableStateOf("") }
        var selectedDriveLetter by selectedDriveLetterRef
        val pendingDriveLetterRef = rememberSaveable { mutableStateOf("") }
        var pendingDriveLetter by pendingDriveLetterRef
        val driveLetterMenuExpandedRef = rememberSaveable { mutableStateOf(false) }
        var driveLetterMenuExpanded by driveLetterMenuExpandedRef

        val reservedDriveLetters = setOf("C", "Z")
        val nonDeletableDriveLetters = setOf("A", "C", "D", "Z")
        val availableDriveLetters = remember(config.drives) {
            val usedDriveLetters = Container.drivesIterator(config.drives)
                .map { it[0].uppercase(Locale.ENGLISH) }
                .toSet()
            ('A'..'Z').map { it.toString() }
                .filter { it !in usedDriveLetters && it !in reservedDriveLetters }
        }

        val storagePermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions(),
        ) { }

        val folderPicker = rememberCustomGameFolderPicker(
            onPathSelected = { path ->
                SteamService.keepAlive = false
                val letter = pendingDriveLetter.uppercase(Locale.ENGLISH)
                if (letter.isBlank()) {
                    SnackbarManager.show(context.getString(R.string.container_config_drive_letter_missing))
                    return@rememberCustomGameFolderPicker
                }
                if (!availableDriveLetters.contains(letter)) {
                    SnackbarManager.show(context.getString(R.string.no_available_drive_letters))
                    pendingDriveLetter = ""
                    return@rememberCustomGameFolderPicker
                }
                if (path.isBlank() || path.contains(":")) {
                    SnackbarManager.show(context.getString(R.string.container_config_invalid_drive_path))
                    pendingDriveLetter = ""
                    return@rememberCustomGameFolderPicker
                }

                val folder = File(path)
                val canAccess = try {
                    folder.exists() && folder.isDirectory && folder.canRead()
                } catch (_: Exception) {
                    false
                }
                if (!canAccess && !CustomGameScanner.hasStoragePermission(context, path)) {
                    requestPermissionsForPath(context, path, storagePermissionLauncher)
                }

                config = config.copy(drives = "${config.drives}${letter}:${path}")
                pendingDriveLetter = ""
            },
            onFailure = { message ->
                SteamService.keepAlive = false
                SnackbarManager.show(message)
            },
            onCancel = {
                SteamService.keepAlive = false
            },
        )

        val applyScreenSizeToConfig: () -> Unit = {
            val screenSize = if (screenSizeIndex == 0) {
                if (customScreenWidth.isNotEmpty() && customScreenHeight.isNotEmpty()) {
                    "${customScreenWidth}x$customScreenHeight"
                } else {
                    config.screenSize
                }
            } else {
                screenSizes[screenSizeIndex].split(" ")[0]
            }
            config = config.copy(screenSize = screenSize)
        }

        val onDismissCheck: () -> Unit = {
            if (initialConfig != config) {
                dismissDialogState = MessageDialogState(
                    visible = true,
                    title = context.getString(R.string.container_config_unsaved_changes_title),
                    message = context.getString(R.string.container_config_unsaved_changes_message),
                    confirmBtnText = context.getString(R.string.discard),
                    dismissBtnText = context.getString(R.string.cancel),
                )
            } else {
                onDismissRequest()
            }
        }

        val nonzeroResolutionError = stringResource(
            R.string.container_config_custom_resolution_error_nonzero
        )

        val state = ContainerConfigState(
            config = configState,
            graphicsDrivers = graphicsDriversRef,
            bionicWineEntries = bionicWineEntriesRef,
            glibcWineEntries = glibcWineEntriesRef,
            wrapperVersions = wrapperVersionsRef,
            dxvkVersionsAll = dxvkVersionsAllRef,
            componentAvailability = componentAvailabilityRef,
            showCustomResolutionDialog = showCustomResolutionDialogRef,
            customResolutionValidationError = customResolutionValidationErrorRef,
            vkMaxVersionIndex = vkMaxVersionIndexRef,
            imageCacheIndex = imageCacheIndexRef,
            exposedExtIndices = exposedExtIndicesRef,
            maxDeviceMemoryIndex = maxDeviceMemoryIndexRef,
            bionicDriverIndex = bionicDriverIndexRef,
            wrapperVersionIndex = wrapperVersionIndexRef,
            presentModeIndex = presentModeIndexRef,
            rendererPresentModeIndex = rendererPresentModeIndexRef,
            resourceTypeIndex = resourceTypeIndexRef,
            bcnEmulationIndex = bcnEmulationIndexRef,
            bcnEmulationTypeIndex = bcnEmulationTypeIndexRef,
            bcnEmulationCacheEnabled = bcnEmulationCacheEnabledRef,
            disablePresentWaitChecked = disablePresentWaitCheckedRef,
            syncEveryFrameChecked = syncEveryFrameCheckedRef,
            sharpnessEffectIndex = sharpnessEffectIndexRef,
            sharpnessLevel = sharpnessLevelRef,
            sharpnessDenoise = sharpnessDenoiseRef,
            vibrationIntensity = vibrationIntensityRef,
            adrenotoolsTurnipChecked = adrenotoolsTurnipCheckedRef,
            emulator64Index = emulator64IndexRef,
            emulator32Index = emulator32IndexRef,
            screenSizeIndex = screenSizeIndexRef,
            customScreenWidth = customScreenWidthRef,
            customScreenHeight = customScreenHeightRef,
            graphicsDriverIndex = graphicsDriverIndexRef,
            dxWrapperIndex = dxWrapperIndexRef,
            displayRendererIndex = displayRendererIndexRef,
            dxvkVersionIndex = dxvkVersionIndexRef,
            graphicsDriverVersionIndex = graphicsDriverVersionIndexRef,
            audioDriverIndex = audioDriverIndexRef,
            gpuNameIndex = gpuNameIndexRef,
            renderingModeIndex = renderingModeIndexRef,
            videoMemIndex = videoMemIndexRef,
            mouseWarpIndex = mouseWarpIndexRef,
            externalDisplayModeIndex = externalDisplayModeIndexRef,
            languageIndex = languageIndexRef,
            showEnvVarCreateDialog = showEnvVarCreateDialogRef,
            showAddDriveDialog = showAddDriveDialogRef,
            selectedDriveLetter = selectedDriveLetterRef,
            pendingDriveLetter = pendingDriveLetterRef,
            driveLetterMenuExpanded = driveLetterMenuExpandedRef,
            screenSizes = screenSizes,
            baseGraphicsDrivers = baseGraphicsDrivers,
            dxWrappers = dxWrappers,
            displayRenderers = displayRenderers,
            dxvkVersionsBase = dxvkVersionsBase,
            vkd3dVersionsBase = vkd3dVersionsBase,
            audioDrivers = audioDrivers,
            presentModes = presentModes,
            rendererPresentModes = rendererPresentModes,
            resourceTypes = resourceTypes,
            bcnEmulationEntries = bcnEmulationEntries,
            bcnEmulationTypeEntries = bcnEmulationTypeEntries,
            sharpnessEffects = sharpnessEffects,
            sharpnessDisplayItems = sharpnessDisplayItems,
            renderingModes = renderingModes,
            videoMemSizes = videoMemSizes,
            mouseWarps = mouseWarps,
            externalDisplayModes = externalDisplayModes,
            winCompOpts = winCompOpts,
            box64Versions = box64Versions,
            wowBox64VersionsBase = wowBox64VersionsBase,
            box64BionicVersionsBase = box64BionicVersionsBase,
            fexcoreVersionsBase = fexcoreVersionsBase,
            fexcoreTSOPresets = fexcoreTSOPresets,
            fexcoreX87Presets = fexcoreX87Presets,
            fexcoreMultiblockValues = fexcoreMultiblockValues,
            startupSelectionEntries = startupSelectionEntries,
            turnipVersions = turnipVersions,
            virglVersions = virglVersions,
            zinkVersions = zinkVersions,
            vortekVersions = vortekVersions,
            adrenoVersions = adrenoVersions,
            sd8EliteVersions = sd8EliteVersions,
            containerVariants = containerVariants,
            bionicWineEntriesBase = bionicWineEntriesBase,
            glibcWineEntriesBase = glibcWineEntriesBase,
            emulatorEntries = emulatorEntries,
            bionicGraphicsDrivers = bionicGraphicsDriversMerged,
            baseWrapperVersions = baseWrapperVersions,
            languages = languages,
            dxvkOptions = dxvkOptions,
            vkd3dOptions = vkd3dOptions,
            box64Options = box64Options,
            box64BionicOptions = box64BionicOptions,
            wowBox64Options = wowBox64Options,
            fexcoreOptions = fexcoreOptions,
            wrapperOptions = wrapperOptions,
            bionicWineOptions = bionicWineOptions,
            glibcWineOptions = glibcWineOptions,
            dxvkManifestById = dxvkManifestById,
            vkd3dManifestById = vkd3dManifestById,
            box64ManifestById = box64ManifestById,
            wowBox64ManifestById = wowBox64ManifestById,
            fexcoreManifestById = fexcoreManifestById,
            wrapperManifestById = wrapperManifestById,
            bionicWineManifestById = bionicWineManifestById,
            glibcWineManifestById = glibcWineManifestById,
            gpuCards = gpuCards,
            box64Presets = box64Presets,
            fexcorePresets = fexcorePresets,
            gpuExtensions = gpuExtensions,
            inspectionMode = inspectionMode,
            isBionicVariant = isBionicVariant,
            nonDeletableDriveLetters = nonDeletableDriveLetters,
            availableDriveLetters = availableDriveLetters,
            launchManifestInstall = { entry, label, isDriver, expectedType, onInstalled ->
                launchManifestInstall(entry, label, isDriver, expectedType, onInstalled)
            },
            launchManifestContentInstall = { entry, expectedType, onInstalled ->
                launchManifestContentInstall(entry, expectedType, onInstalled)
            },
            launchManifestDriverInstall = { entry, onInstalled -> launchManifestDriverInstall(entry, onInstalled) },
            launchSteamAppDownload = { appId, label, onDownloaded -> launchSteamAppDownload(appId, label, onDownloaded) },
            getStartupSelectionOptions = { getStartupSelectionOptions() },
            launchFolderPicker = {
                showAddDriveDialogRef.value = false
                pendingDriveLetterRef.value = selectedDriveLetterRef.value
                SteamService.keepAlive = true
                folderPicker.launchPicker()
            },
            getVersionsForDriver = { getVersionsForDriver() },
            getVersionsForBox64 = { getVersionsForBox64() },
            applyScreenSizeToConfig = applyScreenSizeToConfig,
            vkd3dForcedVersion = { vkd3dForcedVersion() },
            currentDxvkContext = { currentDxvkContext() },
        )

        LoadingDialog(
            visible = showManifestDownloadDialog,
            progress = manifestDownloadProgress,
            message = manifestDownloadMessage,
        )

        MessageDialog(
            visible = dismissDialogState.visible,
            title = dismissDialogState.title,
            message = dismissDialogState.message,
            confirmBtnText = dismissDialogState.confirmBtnText,
            dismissBtnText = dismissDialogState.dismissBtnText,
            onDismissRequest = { dismissDialogState = MessageDialogState(visible = false) },
            onDismissClick = { dismissDialogState = MessageDialogState(visible = false) },
            onConfirmClick = onDismissRequest,
        )

        Dialog(
            onDismissRequest = onDismissCheck,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnClickOutside = false,
                decorFitsSystemWindows = false,
            ),
            content = {
                val scrollState = rememberScrollState()
                val selectedTabState = rememberSaveable { mutableIntStateOf(0) }
                ConfigDialogBackdropDim(0.15f)

                Scaffold(
                    modifier = Modifier.fillMaxSize().tabBumpers(selectedTabState),
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    var selectedTab by selectedTabState
                    val tabs = listOf(
                        stringResource(R.string.container_config_tab_general),
                        stringResource(R.string.container_config_tab_graphics),
                        stringResource(R.string.container_config_tab_emulation),
                        stringResource(R.string.container_config_tab_controller),
                        stringResource(R.string.container_config_tab_wine),
                        stringResource(R.string.container_config_tab_win_components),
                        stringResource(R.string.container_config_tab_environment),
                        stringResource(R.string.container_config_tab_drives),
                        stringResource(R.string.container_config_tab_advanced)
                    )
                    val tabIcons = listOf(
                        Icons.Outlined.Settings,
                        Icons.Outlined.Palette,
                        Icons.Outlined.Memory,
                        Icons.Outlined.SportsEsports,
                        Icons.Outlined.WineBar,
                        Icons.Outlined.Extension,
                        Icons.Outlined.Terminal,
                        Icons.Outlined.Storage,
                        Icons.Outlined.Tune,
                    )

                    // Seed focus onto the selected tab when the dialog opens under a controller so
                    // the gamepad can navigate immediately instead of needing a button press first.
                    val tabFocus = remember { ConfigTabFocus() }
                    ConfigTabFocusEffects(tabFocus, selectedTabState)

                    // wine-only tabs are greyed out, not hidden, for html5 containers.
                    val isHtml5Variant = config.containerVariant.equals(
                        Container.CONTAINER_VARIANT_HTML5,
                        ignoreCase = true,
                    )
                    val tabEnabled = listOf(
                        true,            // 0 General -- partial, controlled per-item inside
                        true,            // 1 Graphics -- partial, controlled per-item inside
                        !isHtml5Variant, // 2 Emulation
                        !isHtml5Variant, // 3 Controller -- hidden for html5; the in-game quick menu has its settings
                        !isHtml5Variant, // 4 Wine
                        !isHtml5Variant, // 5 Win Components
                        !isHtml5Variant, // 6 Environment
                        !isHtml5Variant, // 7 Drives
                        !isHtml5Variant, // 8 Advanced
                    )
                    // bounce off disabled tab if user flips variant while sitting on one
                    LaunchedEffect(isHtml5Variant) {
                        if (!tabEnabled[selectedTab]) selectedTab = 0
                    }
                    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
                    val gap = 12.dp
                    val topInset = bars.calculateTopPadding() + gap
                    val bottomInset = bars.calculateBottomPadding() + gap
                    val startInset = bars.calculateStartPadding(LayoutDirection.Ltr)
                    val endInset = bars.calculateEndPadding(LayoutDirection.Ltr)
                    val visibleTabs = tabs.indices.filter { !(isHtml5Variant && it == 3) }
                    val tabDirty = List(CONFIG_TAB_COUNT) { tab -> initialConfig.withTabFields(config, tab) != initialConfig }
                    val anyUnsaved = initialConfig != config
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val compact = maxHeight > maxWidth
                        val paneBackground = MaterialTheme.colorScheme.background.copy(alpha = 0.95f)
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                Column(
                                    modifier = Modifier
                                        .width(if (compact) 56.dp else 172.dp)
                                        .fillMaxHeight()
                                        .background(paneBackground)
                                        .padding(
                                            top = topInset,
                                            bottom = if (compact) 0.dp else bottomInset,
                                            start = startInset,
                                        ),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .verticalScroll(rememberScrollState())
                                            .padding(start = 4.dp, end = if (compact) 4.dp else 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        visibleTabs.forEach { index ->
                                            val tabInteraction = remember { MutableInteractionSource() }
                                            ConfigTabItem(
                                                label = tabs[index] + if (tabDirty[index]) " *" else "",
                                                icon = tabIcons[index],
                                                selected = selectedTab == index,
                                                enabled = tabEnabled[index],
                                                interactionSource = tabInteraction,
                                                iconOnly = compact,
                                                modifier = Modifier
                                                    .configTabFocus(index == selectedTab, tabFocus)
                                                    .focusRing(tabInteraction, PluviaTheme.shape(8.dp), width = 2.dp),
                                                onClick = { selectedTab = index },
                                            )
                                        }
                                    }
                                    if (!compact) {
                                        ConfigDialogActions(
                                            onClose = onDismissCheck,
                                            html5 = html5,
                                            html5Active = initialConfig.containerVariant == Container.CONTAINER_VARIANT_HTML5 ||
                                                config.containerVariant == Container.CONTAINER_VARIANT_HTML5,
                                            unsaved = anyUnsaved,
                                            config = config,
                                            onSave = onSave,
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .background(paneBackground)
                                        .padding(
                                            top = topInset,
                                            bottom = if (compact) 0.dp else bottomInset,
                                            end = endInset,
                                        ),
                                ) {
                                    Text(
                                        text = tabs[selectedTab],
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontSize = 20.sp,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.padding(start = if (compact) 12.dp else 16.dp, bottom = 10.dp),
                                    )
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .dialogRowFocusClip()
                                            .padding(top = 8.dp)
                                            .configTabContentFocus(tabFocus)
                                            .verticalScroll(scrollState),
                                    ) {
                                        if (selectedTab == 0) {
                                            GeneralTabContent(
                                                state,
                                                nonzeroResolutionError,
                                                isHtml5 = isHtml5Variant,
                                                isSteamGame = html5?.appId?.let { ContainerUtils.extractGameSourceFromContainerId(it) == GameSource.STEAM } == true,
                                                isEpicGame = html5?.appId?.let { ContainerUtils.extractGameSourceFromContainerId(it) == GameSource.EPIC } == true,
                                            )
                                        }
                                        if (selectedTab == 1) GraphicsTabContent(state, default, isHtml5Variant)
                                        if (selectedTab == 2) EmulationTabContent(state)
                                        if (selectedTab == 3 && !isHtml5Variant) ControllerTabContent(state, default)
                                        if (selectedTab == 4) WineTabContent(state)
                                        if (selectedTab == 5) WinComponentsTabContent(state)
                                        if (selectedTab == 6) EnvironmentTabContent(state)
                                        if (selectedTab == 7) DrivesTabContent(state)
                                        if (selectedTab == 8) AdvancedTabContent(state)
                                    }
                                }
                            }
                            if (compact) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(paneBackground)
                                        .padding(start = startInset, end = endInset, bottom = bottomInset),
                                ) {
                                    ConfigDialogActions(
                                        onClose = onDismissCheck,
                                        html5 = html5,
                                        html5Active = initialConfig.containerVariant == Container.CONTAINER_VARIANT_HTML5 ||
                                            config.containerVariant == Container.CONTAINER_VARIANT_HTML5,
                                        unsaved = anyUnsaved,
                                        config = config,
                                        onSave = onSave,
                                        row = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        )
    }
}

@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Composable
private fun Preview_ContainerConfigDialog() {
    PluviaTheme {
        val previewConfig = ContainerData(
            name = "Preview Container",
            screenSize = "854x480",
            envVars = "ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact",
            graphicsDriver = "vortek",
            graphicsDriverVersion = "",
            graphicsDriverConfig = "",
            dxwrapper = "dxvk",
            dxwrapperConfig = "",
            audioDriver = "alsa",
            wincomponents = "direct3d=1,directsound=1,directinput8=0,directinput=0,directmusic=0,directshow=0,directplay=0,vcrun2010=1,wmdecoder=1,opengl=0",
            drives = "",
            execArgs = "",
            executablePath = "",
            installPath = "",
            showFPS = false,
            launchRealSteam = false,
            launchBionicSteam = false,
            allowSteamUpdates = false,
            steamType = Container.STEAM_TYPE_HEADLESS,
            cpuList = "0,1,2,3",
            cpuListWoW64 = "0,1,2,3",
            wow64Mode = true,
            startupSelection = 1,
            box86Version = DefaultVersion.BOX86,
            box64Version = DefaultVersion.BOX64,
            box86Preset = Box86_64Preset.COMPATIBILITY,
            box64Preset = Box86_64Preset.COMPATIBILITY,
            desktopTheme = WineThemeManager.DEFAULT_DESKTOP_THEME,
            containerVariant = "glibc",
            wineVersion = MAIN_WINE_VERSION.identifier(),
            emulator = "FEXCore",
            fexcoreVersion = DefaultVersion.FEXCORE,
            fexcoreTSOMode = "Fast",
            fexcoreX87Mode = "Fast",
            fexcoreMultiBlock = "Disabled",
            language = "english",
        )
        ContainerConfigDialog(
            visible = true,
            default = false,
            title = stringResource(R.string.container_config_title),
            initialConfig = previewConfig,
            onDismissRequest = {},
            onSave = {},
        )
    }
}

/**
 * Editable dropdown for selecting executable paths from the container's A: drive
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExecutablePathDropdown(
    modifier: Modifier = Modifier,
    value: String,
    onValueChange: (String) -> Unit,
    containerData: ContainerData,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    var executables by remember { mutableStateOf<List<String>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var showCustomPathDialog by remember { mutableStateOf(false) }
    var customPathText by remember { mutableStateOf("") }
    val context = LocalContext.current

    // Load executables from A: drive when component is first created
    LaunchedEffect(containerData.drives) {
        isLoading = true
        executables = withContext(Dispatchers.IO) {
            ContainerUtils.scanExecutablesInADrive(containerData.drives)
        }
        isLoading = false
    }

    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = modifier
    ) {
        NoExtractOutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            readOnly = true,
            enabled = enabled,
            label = { Text(stringResource(R.string.container_config_executable_path)) },
            placeholder = { Text(stringResource(R.string.container_config_executable_path_placeholder)) },
            trailingIcon = {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = PluviaTheme.progressColor)
                } else {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                // A focused text field also swallows the center/enter (gamepad A) key,
                // so the anchor never opens via controller. Intercept it here and toggle
                // the menu. (Up/down focus-escape is handled in NoExtractOutlinedTextField.)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.ButtonA -> {
                            expanded = !expanded
                            true
                        }
                        else -> false
                    }
                },
            singleLine = true
        )

        if (!isLoading) {
            MenuColorScope {
            ThemedExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                executables.forEach { executable ->
                    ThemedDropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    text = executable.substringAfterLast('\\'),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (executable.contains('\\')) {
                                    Text(
                                        text = executable.substringBeforeLast('\\'),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (hasMenuFocusFill) {
                                            LocalContentColor.current.copy(alpha = 0.7f)
                                        } else {
                                            PluviaTheme.onMenuColor(MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    )
                                }
                            }
                        },
                        onClick = {
                            onValueChange(executable)
                            expanded = false
                        },
                        colors = PluviaTheme.menuItemColors()
                    )
                }
                ThemedDropdownMenuItem(
                    text = { Text(stringResource(R.string.container_config_executable_path_custom)) },
                    onClick = {
                        customPathText = value
                        showCustomPathDialog = true
                        expanded = false
                    },
                    colors = PluviaTheme.menuItemColors()
                )
            }
            }
        }
    }

    if (showCustomPathDialog) {
        ThemedAlertDialog(
            onDismissRequest = { showCustomPathDialog = false },
            title = { Text(stringResource(R.string.container_config_executable_path_custom)) },
            text = {
                NoExtractOutlinedTextField(
                    value = customPathText,
                    onValueChange = { customPathText = it },
                    placeholder = { Text(stringResource(R.string.container_config_executable_path_custom_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                val okInteraction = remember { MutableInteractionSource() }
                TextButton(
                    onClick = {
                        onValueChange(customPathText.trim())
                        showCustomPathDialog = false
                    },
                    interactionSource = okInteraction,
                    modifier = Modifier.focusRing(okInteraction, ButtonDefaults.textShape, width = 2.dp),
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                val cancelInteraction = remember { MutableInteractionSource() }
                TextButton(
                    onClick = { showCustomPathDialog = false },
                    interactionSource = cancelInteraction,
                    modifier = Modifier.focusRing(cancelInteraction, ButtonDefaults.textShape, width = 2.dp),
                ) { Text(stringResource(R.string.cancel)) }
            },
            containerColor = PluviaTheme.dialogContainerColor,
            titleContentColor = PluviaTheme.dialogTitleColor,
            textContentColor = PluviaTheme.dialogTextColor
        )
    }
}
