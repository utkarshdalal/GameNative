package app.gamenative.ui.screen.settings

import android.content.res.Configuration
import android.os.storage.StorageManager
import app.gamenative.ui.component.ThemedSlider
import java.io.File
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Rotate90DegreesCcw
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import app.gamenative.BuildConfig
import app.gamenative.R
import app.gamenative.PrefManager
import app.gamenative.enums.AppTheme
import app.gamenative.ui.component.dialog.SingleChoiceDialog
import app.gamenative.ui.theme.settingsTileColorsAlt
import com.alorma.compose.settings.ui.SettingsGroup
import app.gamenative.ui.component.settings.SettingsSwitch
import com.materialkolor.PaletteStyle
import kotlinx.serialization.json.Json
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.gamenative.ui.theme.PluviaTheme
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import app.gamenative.ui.component.settings.SettingsListDropdown
import app.gamenative.ui.component.settings.SettingsMultiListDropdown
import app.gamenative.ui.component.ACHIEVEMENT_NOTIFICATION_POSITION
import app.gamenative.ui.enums.LibraryTab
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.ImageView
import app.gamenative.utils.IconSwitcher
import app.gamenative.ui.component.settings.SettingsMenuLink
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import kotlin.math.roundToInt
import com.winlator.core.AppUtils
import app.gamenative.ui.component.dialog.MessageDialog
import app.gamenative.ui.component.dialog.LoadingDialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import app.gamenative.utils.LocaleHelper
import app.gamenative.service.epic.EpicAuthManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CoroutineScope
import timber.log.Timber
import app.gamenative.PluviaApp
import app.gamenative.events.AndroidEvent
import app.gamenative.ui.screen.auth.EpicOAuthActivity
import app.gamenative.ui.screen.auth.GOGOAuthActivity
import app.gamenative.ui.screen.auth.AmazonOAuthActivity
import app.gamenative.service.amazon.AmazonAuthManager
import app.gamenative.utils.PlatformOAuthHandlers
import app.gamenative.utils.StorageUtils
import app.gamenative.data.GameSource
import app.gamenative.data.TouchpadRotationMode
import app.gamenative.sync.FrontendSyncManager
import app.gamenative.ui.util.PlatformAuthUiHelpers
import app.gamenative.ui.util.SnackbarManager

/** Icon button that triggers [FrontendSyncManager.resyncAll] and shows a spinner while syncing. */
@Composable
private fun FrontendSyncResyncButton() {
    val isSyncing by FrontendSyncManager.isSyncing.collectAsState()
    val resyncLabel = stringResource(R.string.frontend_sync_resync_all)
    IconButton(
        onClick = { FrontendSyncManager.resyncAll() },
        modifier = Modifier.semantics { contentDescription = resyncLabel },
    ) {
        if (isSyncing) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp,
                color = PluviaTheme.progressColor,
            )
        } else {
            Icon(
                imageVector = Icons.Default.Sync,
                contentDescription = stringResource(R.string.frontend_sync_resync_all),
            )
        }
    }
}

/** Settings group covering interface preferences: theme, downloads, frontend sync, language, and icons. */
@Composable
fun SettingsGroupInterface(
    appTheme: AppTheme,
    paletteStyle: PaletteStyle,
    onAppTheme: (AppTheme) -> Unit,
    onPaletteStyle: (PaletteStyle) -> Unit,
) {
    val context = LocalContext.current

    var openWebLinks by rememberSaveable { mutableStateOf(PrefManager.openWebLinksExternally) }
    var enableNetworkConnectivityNotification by rememberSaveable { mutableStateOf(PrefManager.enable_network_launcher_connectivity_notification) }

    var openAppThemeDialog by rememberSaveable { mutableStateOf(false) }
    var openAppPaletteDialog by rememberSaveable { mutableStateOf(false) }

    var openStartScreenDialog by rememberSaveable { mutableStateOf(false) }
    var startScreenOption by rememberSaveable(openStartScreenDialog) { mutableStateOf(PrefManager.startScreen) }

    // Status bar hide/show confirmation dialog
    var showStatusBarRestartDialog by rememberSaveable { mutableStateOf(false) }
    var pendingStatusBarValue by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var showStatusBarLoadingDialog by rememberSaveable { mutableStateOf(false) }
    var hideStatusBar by rememberSaveable { mutableStateOf(PrefManager.hideStatusBarWhenNotInGame) }
    var swapFaceButtons by rememberSaveable { mutableStateOf(PrefManager.swapFaceButtons) }
    var touchpadRotationMode by remember { mutableStateOf(PrefManager.touchpadRotationMode) }
    var openTouchpadRotationDialog by rememberSaveable { mutableStateOf(false) }

    // Controller/gamepad hints visibility
    var showGamepadHints by rememberSaveable { mutableStateOf(PrefManager.showGamepadHints) }
    var showRecommendations by rememberSaveable { mutableStateOf(PrefManager.showRecommendations) }
    var libraryTabs by remember { mutableStateOf(PrefManager.libraryTabs) }

    // Achievements
    var showAchievementNotifications by rememberSaveable { mutableStateOf(PrefManager.achievementShowNotification) }
    var playAchievementSound by rememberSaveable { mutableStateOf(PrefManager.achievementPlaySound) }

    // Language selection dialog
    var openLanguageDialog by rememberSaveable { mutableStateOf(false) }
    var showLanguageRestartDialog by rememberSaveable { mutableStateOf(false) }
    var pendingLanguageCode by rememberSaveable { mutableStateOf<String?>(null) }
    var showLanguageLoadingDialog by rememberSaveable { mutableStateOf(false) }
    val languageCodes = remember { LocaleHelper.getSupportedLanguageCodes() }
    val languageNames = remember { LocaleHelper.getSupportedLanguageNames() }
    var selectedLanguageIndex by rememberSaveable {
        mutableStateOf(
            languageCodes.indexOf(PrefManager.appLanguage).takeIf { it >= 0 } ?: 0,
        )
    }

    // Load Steam regions from assets
    val steamRegionsMap: Map<Int, String> = remember {
        val jsonString = context.assets.open("steam_regions.json").bufferedReader().use { it.readText() }
        Json.decodeFromString<Map<String, String>>(jsonString).mapKeys { it.key.toInt() }
    }
    val steamRegionsList = remember {
        // Always put 'Automatic' (id 0) first, then sort the rest alphabetically
        val entries = steamRegionsMap.toList()
        val (autoEntries, otherEntries) = entries.partition { it.first == 0 }
        autoEntries + otherEntries.sortedBy { it.second }
    }
    var openRegionDialog by rememberSaveable { mutableStateOf(false) }
    var selectedRegionIndex by rememberSaveable { mutableStateOf(
        steamRegionsList.indexOfFirst { it.first == PrefManager.cellId }.takeIf { it >= 0 } ?: 0
    ) }

    // GOG login state
    var gogLoginLoading by rememberSaveable { mutableStateOf(false) }

    // GOG library sync state
    var gogLibrarySyncing by rememberSaveable { mutableStateOf(false) }
    var gogLibrarySyncError by rememberSaveable { mutableStateOf<String?>(null) }
    var gogLibrarySyncSuccess by rememberSaveable { mutableStateOf(false) }
    var gogLibraryGameCount by rememberSaveable { mutableStateOf(0) }

    // Epic login state
    var epicLoginLoading by rememberSaveable { mutableStateOf(false) }

    // Amazon login state
    var amazonLoginLoading by rememberSaveable { mutableStateOf(false) }

    // Epic logout confirmation dialog state
    var showEpicLogoutDialog by rememberSaveable { mutableStateOf(false) }
    var epicLogoutLoading by rememberSaveable { mutableStateOf(false) }

    var showFrontendSyncDialog by rememberSaveable { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    // Use Activity lifecycle scope for the OAuth result callback so it stays valid after
    // returning from GOGOAuthActivity (composition may have been left → rememberCoroutineScope cancelled).
    val lifecycleScope = LocalLifecycleOwner.current.lifecycleScope

    // OAuth launchers are now provided by a parent composable so they can be
    // reused from both Settings and the System Menu. Settings continues to
    // derive its own loading state and toasts via callbacks in that parent.

    // Listen for GOG OAuth callback (e.g. from event)
    DisposableEffect(Unit) {
        Timber.d("[SettingsGOG]: Setting up GOG auth code event listener")
        val onGOGAuthCodeReceived: (AndroidEvent.GOGAuthCodeReceived) -> Unit = { event ->
            Timber.i("[SettingsGOG]: ✓ Received GOG auth code event")

            coroutineScope.launch {
                PlatformOAuthHandlers.handleGogAuthentication(
                    context = context,
                    authCode = event.authCode,
                    coroutineScope = coroutineScope,
                    onLoadingChange = { gogLoginLoading = it },
                    onError = { msg ->
                        if (msg != null) {
                            SnackbarManager.show(msg)
                        }
                    },
                    onSuccess = { count ->
                        gogLibraryGameCount = count
                        SnackbarManager.show(context.getString(R.string.gog_login_success_title))
                    },
                    onDialogClose = { }
                )
            }
        }

        PluviaApp.events.on<AndroidEvent.GOGAuthCodeReceived, Unit>(onGOGAuthCodeReceived)
        Timber.d("[SettingsGOG]: GOG auth code event listener registered")

        onDispose {
            PluviaApp.events.off<AndroidEvent.GOGAuthCodeReceived, Unit>(onGOGAuthCodeReceived)
            Timber.d("[SettingsGOG]: GOG auth code event listener unregistered")
        }
    }

    SettingsGroup(modifier = Modifier.background(Color.Transparent)) {
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_achievement_show_notification)) },
            state = showAchievementNotifications,
            onCheckedChange = {
                showAchievementNotifications = it
                PrefManager.achievementShowNotification = it
            },
        )
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_achievement_play_sound)) },
            state = playAchievementSound,
            onCheckedChange = {
                playAchievementSound = it
                PrefManager.achievementPlaySound = it
            },
        )
        // Achievement notification position
        val achPositionKeys = remember { ACHIEVEMENT_NOTIFICATION_POSITION.keys.toList() }
        val achPositionLabelResIds = remember { ACHIEVEMENT_NOTIFICATION_POSITION.values.toList() }
        val achPositionLabels = achPositionLabelResIds.map { stringResource(it) }
        var achPositionIndex by rememberSaveable {
            mutableStateOf(
                achPositionKeys.indexOf(PrefManager.achievementNotificationPosition).takeIf { it >= 0 } ?: achPositionKeys.indexOf("bottom_right")
            )
        }
        SettingsListDropdown(
            title = { Text(text = stringResource(R.string.settings_achievement_notification_position)) },
            items = achPositionLabels,
            value = achPositionIndex,
            onItemSelected = { idx ->
                achPositionIndex = idx
                PrefManager.achievementNotificationPosition = achPositionKeys[idx]
            },
            colors = settingsTileColorsAlt(),
        )

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_external_links_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_external_links_subtitle)) },
            state = openWebLinks,
            onCheckedChange = {
                openWebLinks = it
                PrefManager.openWebLinksExternally = it
            },
        )

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_network_connectivity_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_network_connectivity_subtitle)) },
            state = enableNetworkConnectivityNotification,
            onCheckedChange = {
                enableNetworkConnectivityNotification = it
                PrefManager.enable_network_launcher_connectivity_notification = it
            },
        )

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_hide_statusbar_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_hide_statusbar_subtitle)) },
            state = hideStatusBar,
            onCheckedChange = { newValue ->
                // Update UI immediately for responsive feel
                hideStatusBar = newValue
                // Store the pending value and show confirmation dialog
                pendingStatusBarValue = newValue
                showStatusBarRestartDialog = true
            },
        )

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_swap_face_buttons_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_swap_face_buttons_subtitle)) },
            state = swapFaceButtons,
            onCheckedChange = {
                swapFaceButtons = it
                PrefManager.swapFaceButtons = it
            },
        )

        SettingsMenuLink(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.touchpad_rotation_title)) },
            subtitle = {
                Text(
                    text = stringResource(
                        R.string.touchpad_rotation_summary_format,
                        stringResource(touchpadRotationMode.labelResId),
                        stringResource(R.string.touchpad_rotation_subtitle),
                    ),
                )
            },
            onClick = { openTouchpadRotationDialog = true },
        )

        // Steam Controller (2026 "Triton") support is opt-in: when on, every game launch connects to the controller
        // over BLE, which needs the runtime Bluetooth permissions (manifest entries alone don't grant them on API
        // 31+). Turning the switch on requests them and only sticks if they're granted — so the launch path can
        // never reach a Bluetooth call ungranted, and users without the hardware run exactly as before.
        // Shown as on only if the permissions are ALSO still granted: the user can revoke "Nearby devices" in
        // Android settings at any time, and the launch path refuses to start the transport without them — a switch
        // that still reads "on" would be claiming a feature that silently can't run.
        var steamControllerEnabled by rememberSaveable {
            mutableStateOf(
                PrefManager.steamControllerEnabled &&
                    app.gamenative.steamcontroller.TritonBle.hasPermissions(context),
            )
        }
        val setSteamControllerEnabled: (Boolean) -> Unit = { enabled ->
            steamControllerEnabled = enabled
            PrefManager.steamControllerEnabled = enabled
        }
        val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions(),
        ) { result ->
            // NOT result.values.all { it }: a cancelled request (dialog dismissed, activity interrupted)
            // comes back as an EMPTY map, and all{} on an empty collection is true — which would switch the
            // feature on with nothing granted, the same "switch claims a feature that can't run" state the
            // conjunction above exists to prevent. Ask the system what is actually held.
            val granted = app.gamenative.steamcontroller.TritonBle.hasPermissions(context)
            setSteamControllerEnabled(granted)
            if (!granted) {
                // Android stops showing the dialog once a permission is permanently denied — requestPermissions
                // then returns "denied" instantly and tapping the switch again looks like it does nothing. In that
                // state the only route left is the app's own settings page, so say so and go there.
                val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
                    .filterIsInstance<android.app.Activity>()
                    .firstOrNull()
                val canAskAgain = activity != null && app.gamenative.steamcontroller.TritonBle.REQUIRED_PERMISSIONS.any {
                    androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
                }
                if (canAskAgain) {
                    SnackbarManager.show(context.getString(R.string.settings_interface_steam_controller_denied))
                } else {
                    SnackbarManager.show(context.getString(R.string.settings_interface_steam_controller_denied_forever))
                    runCatching {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = android.net.Uri.parse("package:${context.packageName}")
                            },
                        )
                    }.onFailure { Timber.w(it, "Could not open app settings for the Bluetooth permission") }
                }
            }
        }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_steam_controller_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_steam_controller_subtitle)) },
            state = steamControllerEnabled,
            onCheckedChange = { enabled ->
                if (!enabled || app.gamenative.steamcontroller.TritonBle.hasPermissions(context)) {
                    setSteamControllerEnabled(enabled)
                } else {
                    bluetoothPermissionLauncher.launch(app.gamenative.steamcontroller.TritonBle.REQUIRED_PERMISSIONS)
                }
            },
        )

        var warnBeforeExit by rememberSaveable { mutableStateOf(PrefManager.warnBeforeExit) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_warn_before_exit_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_warn_before_exit_subtitle)) },
            state = warnBeforeExit,
            onCheckedChange = {
                warnBeforeExit = it
                PrefManager.warnBeforeExit = it
            },
        )

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_show_gamepad_hints_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_show_gamepad_hints_subtitle)) },
            state = showGamepadHints,
            onCheckedChange = { newValue ->
                showGamepadHints = newValue
                PrefManager.showGamepadHints = newValue
            },
        )

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_show_recommendations_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_show_recommendations_subtitle)) },
            state = showRecommendations,
            onCheckedChange = { enabled ->
                showRecommendations = enabled
                PrefManager.showRecommendations = enabled
                PluviaApp.events.emit(AndroidEvent.RecommendationToggleChanged)
                if (PrefManager.usageAnalyticsEnabled) {
                    com.posthog.PostHog.capture(
                        event = "\$set",
                        properties = mapOf("\$set" to mapOf("recommendation_enabled" to enabled)),
                    )
                    if (!enabled) {
                        com.posthog.PostHog.capture("recommendation_disabled")
                    }
                }
            },
        )

        var showHiddenGamesByDefault by rememberSaveable { mutableStateOf(PrefManager.showHiddenGamesByDefault) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_show_hidden_games_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_show_hidden_games_subtitle)) },
            state = showHiddenGamesByDefault,
            onCheckedChange = {
                showHiddenGamesByDefault = it
                PrefManager.showHiddenGamesByDefault = it
                PluviaApp.events.emit(AndroidEvent.HiddenGamesSettingChanged(showHiddenGamesByDefault = it))
            },
        )

        var hideAiFeatures by rememberSaveable { mutableStateOf(PrefManager.hideAiFeatures) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_hide_ai_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_hide_ai_subtitle)) },
            state = hideAiFeatures,
            onCheckedChange = {
                hideAiFeatures = it
                PrefManager.hideAiFeatures = it
            },
        )

        var bootScreenAds by rememberSaveable { mutableStateOf(PrefManager.bootScreenAdsEnabled) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_info_boot_ads_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_info_boot_ads_subtitle)) },
            state = bootScreenAds,
            onCheckedChange = {
                bootScreenAds = it
                PrefManager.bootScreenAdsEnabled = it
            },
        )

        var bootScreenRecs by rememberSaveable { mutableStateOf(PrefManager.bootScreenRecommendationsEnabled) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_info_boot_recs_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_info_boot_recs_subtitle)) },
            state = bootScreenRecs,
            onCheckedChange = {
                bootScreenRecs = it
                PrefManager.bootScreenRecommendationsEnabled = it
            },
        )

        var verboseBootProgress by rememberSaveable { mutableStateOf(PrefManager.verboseBootProgress) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_verbose_boot_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_verbose_boot_subtitle)) },
            state = verboseBootProgress,
            onCheckedChange = {
                verboseBootProgress = it
                PrefManager.verboseBootProgress = it
            },
        )

        val configurableLibraryTabs = LibraryTab.configurableEntries
        val selectedLibraryTabIndices = configurableLibraryTabs.mapIndexedNotNull { index, tab ->
            index.takeIf { tab in libraryTabs }
        }
        SettingsMultiListDropdown(
            colors = settingsTileColorsAlt(),
            values = selectedLibraryTabIndices,
            items = configurableLibraryTabs.map { stringResource(it.labelResId) },
            fallbackDisplay = stringResource(R.string.settings_interface_library_tabs_none),
            onItemSelected = { index ->
                val selectedTab = configurableLibraryTabs[index]
                val selectedTabs = libraryTabs.toMutableSet()
                if (!selectedTabs.add(selectedTab)) selectedTabs.remove(selectedTab)
                libraryTabs = LibraryTab.entries.filter {
                    it !in LibraryTab.configurableEntries || it in selectedTabs
                }
                PrefManager.libraryTabs = libraryTabs
                PluviaApp.events.emit(AndroidEvent.LibraryTabsChanged(libraryTabs))
            },
            title = { Text(text = stringResource(R.string.settings_interface_library_tabs_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_library_tabs_subtitle)) },
        )

        if (!BuildConfig.MODERN_ANDROID) {
            val anyFrontendSyncConfigured by FrontendSyncManager.anyConfigured.collectAsState()
            SettingsMenuLink(
                colors = settingsTileColorsAlt(),
                title = { Text(text = stringResource(R.string.settings_interface_frontend_sync_title)) },
                subtitle = { Text(text = stringResource(R.string.settings_interface_frontend_sync_subtitle)) },
                action = if (anyFrontendSyncConfigured) {
                    { FrontendSyncResyncButton() }
                } else null,
                onClick = { showFrontendSyncDialog = true },
            )
        }

        // Language selection
        SettingsMenuLink(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_language)) },
            subtitle = { Text(text = LocaleHelper.getLanguageDisplayName(PrefManager.appLanguage)) },
            onClick = { openLanguageDialog = true },
        )

        // Unified visual icon picker (affects app and notification icons)
        var selectedVariant by rememberSaveable { mutableStateOf(if (PrefManager.useAltLauncherIcon || PrefManager.useAltNotificationIcon) 1 else 0) }
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                text = stringResource(R.string.settings_interface_icon_style),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.size(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                IconVariantCard(
                    label = stringResource(R.string.settings_theme_default),
                    launcherIconRes = R.mipmap.ic_launcher,
                    notificationIconRes = R.drawable.ic_notification,
                    selected = selectedVariant == 0,
                    onClick = {
                        selectedVariant = 0
                        PrefManager.useAltLauncherIcon = false
                        PrefManager.useAltNotificationIcon = false
                        IconSwitcher.applyLauncherIcon(context, false)
                    },
                )
                IconVariantCard(
                    label = stringResource(R.string.settings_theme_alternate),
                    launcherIconRes = R.mipmap.ic_launcher_alt,
                    notificationIconRes = R.drawable.ic_notification_alt,
                    selected = selectedVariant == 1,
                    onClick = {
                        selectedVariant = 1
                        PrefManager.useAltLauncherIcon = true
                        PrefManager.useAltNotificationIcon = true
                        IconSwitcher.applyLauncherIcon(context, true)
                    },
                )
            }
        }
    }

    // Custom Game Settings
    SettingsGroup(
        modifier = Modifier.background(Color.Transparent),
        title = { Text(text = stringResource(R.string.settings_interface_custom_games)) },
    ) {
        var importCustomGameAsSteamGame by rememberSaveable { mutableStateOf(PrefManager.importCustomGameAsSteamGame) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_custom_game_import_as_steam)) },
            state = importCustomGameAsSteamGame,
            onCheckedChange = {
                importCustomGameAsSteamGame = it
                PrefManager.importCustomGameAsSteamGame = it
            },
        )
    }

    // Platform integrations now live in the System Menu. The detailed
    // integration tiles and logout flows have been removed from Settings
    // to avoid duplication.

    // Downloads settings
    SettingsGroup(
        modifier = Modifier.background(Color.Transparent),
        title = { Text(text = stringResource(R.string.settings_downloads_title)) },
    ) {
        var wifiOnlyDownload by rememberSaveable { mutableStateOf(PrefManager.downloadOnWifiOnly) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_wifi_only_title)) },
            subtitle = { Text(text = stringResource(R.string.settings_interface_wifi_only_subtitle)) },
            state = wifiOnlyDownload,
            onCheckedChange = {
                wifiOnlyDownload = it
                PrefManager.downloadOnWifiOnly = it
            },
        )

        // Download speed setting
        val downloadSpeedLabels = listOf(
            stringResource(R.string.settings_download_slow),
            stringResource(R.string.settings_download_medium),
            stringResource(R.string.settings_download_fast),
            stringResource(R.string.settings_download_blazing),
        )
        val downloadSpeedValues = remember { listOf(8, 16, 24, 32) }
        var downloadSpeedValue by rememberSaveable {
            mutableStateOf(
                downloadSpeedValues.indexOf(PrefManager.downloadSpeed).takeIf { it >= 0 }?.toFloat() ?: 2f
            )
        }
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_download_speed),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.size(4.dp))
            Text(
                text = stringResource(R.string.settings_download_heat_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.size(8.dp))
            ThemedSlider(
                value = downloadSpeedValue,
                onValueChange = { newIndex ->
                    downloadSpeedValue = newIndex
                    val index = newIndex.roundToInt().coerceIn(0, 3)
                    PrefManager.downloadSpeed = downloadSpeedValues[index]
                },
                valueRange = 0f..3f,
                steps = 2, // Creates exactly 4 positions: 0, 1, 2, 3
                colors = PluviaTheme.sliderColors()
            )
            // Labels below slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                downloadSpeedLabels.forEach { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(60.dp)
                    )
                }
            }
        }

        val ctx = LocalContext.current
        val sm = ctx.getSystemService(StorageManager::class.java)

        // All writable install target volumes (SD / USB / adopted primary storage).
        // getExternalFilesDirs misses USB OTG on most devices, so StorageUtils also
        // enumerates StorageManager.storageVolumes and synthesizes the per-app files dir.
        // Runs off the composition thread because synthesizing the USB candidate
        // may need mkdirs() on first plug-in.
        val externalStorageFallbackLabel = stringResource(R.string.storage_external)
        val dirs by produceState(initialValue = emptyList<File>(), ctx) {
            value = withContext(Dispatchers.IO) {
                StorageUtils.getExternalInstallTargets(ctx)
            }
        }

        // Labels the user sees
        val labels = remember(dirs) {
            dirs.map { dir ->
                StorageUtils.findStorageVolume(sm, dir)?.getDescription(ctx) ?: externalStorageFallbackLabel
            }
        }
        var useExternalStorage by rememberSaveable { mutableStateOf(PrefManager.useExternalStorage) }
        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            enabled = dirs.isNotEmpty(),
            title = { Text(text = stringResource(R.string.settings_interface_external_storage_title)) },
            subtitle = {
                if (dirs.isEmpty())
                    Text(stringResource(R.string.settings_interface_no_external_storage))
                else
                    Text(stringResource(R.string.settings_interface_external_storage_subtitle))
            },
            state = useExternalStorage,
            onCheckedChange = {
                useExternalStorage = it
                PrefManager.useExternalStorage = it
                if (it && dirs.isNotEmpty()) {
                    PrefManager.externalStoragePath = StorageUtils.preferredInstallRoot(dirs[0])
                }
            },
        )
        if (useExternalStorage) {
            // Currently selected item
            var selectedIndex by rememberSaveable(dirs) {
                mutableStateOf(
                    dirs.indexOfFirst { dir ->
                        dir.absolutePath == PrefManager.externalStoragePath ||
                            StorageUtils.publicInstallRoot(dir)?.absolutePath == PrefManager.externalStoragePath
                    }.takeIf { it >= 0 } ?: 0,
                )
            }
            SettingsListDropdown(
                title = { Text(text = stringResource(R.string.settings_interface_storage_volume_title)) },
                items = labels,
                value = selectedIndex,
                onItemSelected = { idx ->
                    selectedIndex = idx
                    PrefManager.externalStoragePath = StorageUtils.preferredInstallRoot(dirs[idx])
                },
                colors = settingsTileColorsAlt(),
            )
        }
        // Steam download server selection
        SettingsMenuLink(
            colors = settingsTileColorsAlt(),
            title = { Text(text = stringResource(R.string.settings_interface_download_server_title)) },
            subtitle = {
                Text(text = steamRegionsList.getOrNull(selectedRegionIndex)?.second ?: stringResource(R.string.settings_region_default))
            },
            onClick = { openRegionDialog = true },
        )
    }

    SettingsGroup(
        modifier = Modifier.background(Color.Transparent),
        title = { Text(text = stringResource(R.string.settings_group_cloud_saves)) },
    ) {
        val saveBackupValues = remember { listOf(0, 1, 3, 5, 10) }
        val saveBackupLabels = saveBackupValues.map {
            if (it == 0) stringResource(R.string.settings_save_backups_off) else it.toString()
        }
        var saveBackupIndex by rememberSaveable {
            mutableStateOf(saveBackupValues.indexOf(PrefManager.saveBackupsToKeep).takeIf { it >= 0 } ?: 2)
        }
        SettingsListDropdown(
            title = { Text(text = stringResource(R.string.settings_save_backups_to_keep)) },
            items = saveBackupLabels,
            value = saveBackupIndex,
            onItemSelected = { idx ->
                saveBackupIndex = idx
                PrefManager.saveBackupsToKeep = saveBackupValues[idx]
            },
            colors = settingsTileColorsAlt(),
        )
    }

    // Steam Download Server choice dialog
    SingleChoiceDialog(
        openDialog = openRegionDialog,
        icon = Icons.Default.Map,
        iconDescription = stringResource(R.string.settings_interface_download_server_title),
        title = stringResource(R.string.settings_interface_download_server_title),
        items = steamRegionsList.map { it.second },
        currentItem = selectedRegionIndex,
        onSelected = { index ->
            selectedRegionIndex = index
            val selectedId = steamRegionsList[index].first
            PrefManager.cellId = selectedId
            PrefManager.cellIdManuallySet = selectedId != 0
        },
        onDismiss = { openRegionDialog = false },
    )

    // Status bar restart confirmation dialog
    MessageDialog(
        visible = showStatusBarRestartDialog,
        title = stringResource(R.string.settings_interface_restart_required_title),
        message = stringResource(R.string.settings_language_restart_message),
        confirmBtnText = stringResource(R.string.settings_language_restart_confirm),
        dismissBtnText = stringResource(R.string.cancel),
        onConfirmClick = {
            showStatusBarRestartDialog = false
            val newValue = pendingStatusBarValue ?: return@MessageDialog
            // Save preference and show loading dialog
            PrefManager.hideStatusBarWhenNotInGame = newValue
            showStatusBarLoadingDialog = true
            pendingStatusBarValue = null
        },
        onDismissRequest = {
            showStatusBarRestartDialog = false
            // Revert toggle to original value
            hideStatusBar = PrefManager.hideStatusBarWhenNotInGame
            pendingStatusBarValue = null
        },
        onDismissClick = {
            showStatusBarRestartDialog = false
            // Revert toggle to original value
            hideStatusBar = PrefManager.hideStatusBarWhenNotInGame
            pendingStatusBarValue = null
        },
    )

    // Loading dialog while saving and restarting
    LaunchedEffect(showStatusBarLoadingDialog) {
        if (showStatusBarLoadingDialog) {
            // Wait a bit for the preference to be saved (DataStore operations are async)
            delay(300)
            // Verify the preference was saved by reading it back
            withContext(Dispatchers.IO) {
                // Small delay to ensure DataStore write completes
                delay(200)
            }
            // Restart the app
            AppUtils.restartApplication(context)
        }
    }

    LoadingDialog(
        visible = showStatusBarLoadingDialog,
        progress = -1f, // Indeterminate progress
        message = context.getString(R.string.settings_saving_restarting),
    )

    val touchpadRotationLabels = TouchpadRotationMode.entries.map { stringResource(it.labelResId) }
    SingleChoiceDialog(
        openDialog = openTouchpadRotationDialog,
        icon = Icons.Default.Rotate90DegreesCcw,
        iconDescription = stringResource(R.string.touchpad_rotation_title),
        title = stringResource(R.string.touchpad_rotation_title),
        items = touchpadRotationLabels,
        currentItem = touchpadRotationMode.ordinal,
        onSelected = { index ->
            val selectedMode = TouchpadRotationMode.entries[index]
            touchpadRotationMode = selectedMode
            PrefManager.touchpadRotationMode = selectedMode
            PluviaApp.touchpadView?.setTouchpadRotationMode(selectedMode)
            openTouchpadRotationDialog = false
        },
        onDismiss = { openTouchpadRotationDialog = false },
    )

    // Language selection dialog
    SingleChoiceDialog(
        openDialog = openLanguageDialog,
        icon = Icons.Default.Map,
        iconDescription = stringResource(R.string.settings_language),
        title = stringResource(R.string.settings_select_language),
        items = languageNames,
        currentItem = selectedLanguageIndex,
        onSelected = { index ->
            selectedLanguageIndex = index
            val selectedCode = languageCodes[index]
            // Check if language actually changed
            if (selectedCode != PrefManager.appLanguage) {
                pendingLanguageCode = selectedCode
                showLanguageRestartDialog = true
            }
            openLanguageDialog = false
        },
        onDismiss = { openLanguageDialog = false },
    )

    // Language change restart confirmation dialog
    MessageDialog(
        visible = showLanguageRestartDialog,
        title = stringResource(R.string.settings_language_restart_title),
        message = stringResource(R.string.settings_language_restart_message),
        confirmBtnText = stringResource(R.string.settings_language_restart_confirm),
        dismissBtnText = stringResource(R.string.cancel),
        onConfirmClick = {
            showLanguageRestartDialog = false
            val newLanguage = pendingLanguageCode ?: return@MessageDialog
            // Save preference and show loading dialog
            PrefManager.appLanguage = newLanguage
            showLanguageLoadingDialog = true
            pendingLanguageCode = null
        },
        onDismissRequest = {
            showLanguageRestartDialog = false
            // Revert selection to original value
            selectedLanguageIndex = languageCodes.indexOf(PrefManager.appLanguage).takeIf { it >= 0 } ?: 0
            pendingLanguageCode = null
        },
        onDismissClick = {
            showLanguageRestartDialog = false
            // Revert selection to original value
            selectedLanguageIndex = languageCodes.indexOf(PrefManager.appLanguage).takeIf { it >= 0 } ?: 0
            pendingLanguageCode = null
        },
    )

    // Loading dialog while saving and restarting for language change
    LaunchedEffect(showLanguageLoadingDialog) {
        if (showLanguageLoadingDialog) {
            // Wait a bit for the preference to be saved (DataStore operations are async)
            delay(300)
            // Verify the preference was saved by reading it back
            withContext(Dispatchers.IO) {
                // Small delay to ensure DataStore write completes
                delay(200)
            }
            // Restart the app
            AppUtils.restartApplication(context)
        }
    }

    LoadingDialog(
        visible = showLanguageLoadingDialog,
        progress = -1f, // Indeterminate progress
        message = stringResource(R.string.settings_language_changing),
    )

    if (showFrontendSyncDialog) {
        FrontendSyncDialog(onDismiss = { showFrontendSyncDialog = false })
    }

    // GOG/Epic/Amazon login and logout flows (including loading dialogs and
    // confirmations) are now owned by the System Menu and shared helpers.

}


@Composable
private fun IconVariantCard(
    label: String,
    launcherIconRes: Int,
    notificationIconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val border = if (selected) BorderStroke(2.dp, PluviaTheme.colors.accentPurple) else BorderStroke(
        1.dp,
        PluviaTheme.colors.borderDefault.copy(alpha = 0.5f),
    )
    Card(
        modifier = Modifier
            .clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        border = border,
        colors = CardDefaults.cardColors(),
    ) {
        Column(modifier = Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.BottomEnd) {
                AndroidView(
                    modifier = Modifier.matchParentSize(),
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            setImageResource(launcherIconRes)
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                    },
                )
                Image(
                    painter = painterResource(id = notificationIconRes),
                    contentDescription = "$label notification icon",
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.size(8.dp))
            Text(text = label)
        }
    }
}

@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Composable
private fun Preview_SettingsScreen() {
    val isPreview = LocalInspectionMode.current
    if (!isPreview) {
        val context = LocalContext.current
        PrefManager.init(context)
    }
    PluviaTheme {
        SettingsGroupInterface(
            appTheme = AppTheme.DAY,
            paletteStyle = PaletteStyle.TonalSpot,
            onAppTheme = { },
            onPaletteStyle = { },
        )
    }
}
