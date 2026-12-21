package app.gamenative.ui.screen.library

import app.gamenative.service.store.StoreAdapters
import app.gamenative.service.store.StoreGames
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.gamenative.ui.theme.ThemedAlertDialog
import app.gamenative.ui.util.SnackbarManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.PluviaApp
import app.gamenative.R
import app.gamenative.data.GameCompatibilityStatus
import app.gamenative.data.FavoritesManager
import app.gamenative.data.GameSource
import app.gamenative.data.LibraryItem
import app.gamenative.events.AndroidEvent
import app.gamenative.ui.component.GamepadAction
import app.gamenative.ui.component.GamepadActionBar
import app.gamenative.ui.component.GamepadButton
import app.gamenative.ui.component.LibraryActions
import app.gamenative.ui.component.LocalBarBlur
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.component.barBlurSource
import app.gamenative.ui.component.ringToggleable
import app.gamenative.ui.components.rememberCustomGameFolderPicker
import app.gamenative.ui.components.requestPermissionsForPath
import app.gamenative.ui.data.LibraryState
import app.gamenative.ui.enums.AppFilter
import app.gamenative.ui.enums.LibraryTab
import app.gamenative.ui.enums.PaneType
import app.gamenative.ui.enums.SortOption
import app.gamenative.ui.internal.fakeAppInfo
import app.gamenative.ui.model.LibraryViewModel
import app.gamenative.service.SteamService
import app.gamenative.ui.component.dialog.state.GameManagerDialogState
import app.gamenative.ui.screen.library.appscreen.SteamAppScreen
import app.gamenative.ui.screen.library.components.LibraryCarouselPane
import app.gamenative.ui.screen.library.components.LibraryDetailPane
import app.gamenative.ui.screen.library.components.LibraryListPane
import app.gamenative.ui.screen.library.components.LibraryFavoritesEmptyState
import app.gamenative.ui.screen.library.components.RecommendationDisclosureDialog
import app.gamenative.ui.screen.library.components.LibraryOptionsPanel
import app.gamenative.ui.screen.library.components.LibrarySearchBar
import app.gamenative.ui.screen.library.components.LibrarySourceNotLoggedInSplash
import app.gamenative.ui.screen.library.components.LibraryTabBar
import app.gamenative.ui.screen.library.components.shelfHomeIndex
import app.gamenative.ui.screen.library.components.shelfLeadsWithRecommendation
import app.gamenative.ui.screen.library.components.shelfScrollAnchor
import app.gamenative.ui.screen.library.components.toggleFavorite
import app.gamenative.ui.screen.auth.AmazonOAuthActivity
import app.gamenative.ui.screen.auth.EpicOAuthActivity
import app.gamenative.ui.screen.auth.GOGOAuthActivity
import app.gamenative.ui.screen.library.components.SystemMenu
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.util.PageSoundOnOpenChange
import app.gamenative.ui.util.PlatformAuthUiHelpers
import app.gamenative.ui.util.PlatformLogoutCallbacks
import app.gamenative.ui.util.TabSoundOnChange
import app.gamenative.service.amazon.AmazonService
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.utils.CustomGameScanner
import app.gamenative.utils.PlatformOAuthHandlers
import app.gamenative.utils.SteamUtils
import com.posthog.PostHog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.os.SystemClock

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeLibraryScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    onClickPlay: (String, Boolean) -> Unit,
    onTestGraphics: (String) -> Unit,
    onPlayWithDiagnostics: (String) -> Unit,
    onAiDebugRun: (String) -> Unit,
    onNavigateRoute: (String) -> Unit,
    onLogout: () -> Unit,
    onGoOnline: () -> Unit,
    onDownloadsClick: () -> Unit = {},
    isOffline: Boolean = false,
    isSteamConnected: Boolean = false,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LibraryScreenContent(
        state = state,
        importState = importState,
        onImportCustomGame = viewModel::importCustomGame,
        listState = viewModel.listState,
        sheetState = sheetState,
        onFilterChanged = viewModel::onFilterChanged,
        onPageChange = viewModel::onPageChange,
        onModalBottomSheet = viewModel::onModalBottomSheet,
        onIsSearching = viewModel::onIsSearching,
        onSearchQuery = viewModel::onSearchQuery,
        onRefresh = viewModel::onRefresh,
        onClickPlay = onClickPlay,
        onTestGraphics = onTestGraphics,
        onPlayWithDiagnostics = onPlayWithDiagnostics,
        onAiDebugRun = onAiDebugRun,
        onNavigateRoute = onNavigateRoute,
        onLogout = onLogout,
        onGoOnline = onGoOnline,
        onDownloadsClick = onDownloadsClick,
        onSourceToggle = viewModel::onSourceToggle,
        onAddCustomGameFolder = viewModel::addCustomGameFolder,
        onSortOptionChanged = viewModel::onSortOptionChanged,
        onShelfLayoutShown = viewModel::onShelfLayoutShown,
        onSteamCollectionToggle = viewModel::onSteamCollectionToggle,
        onClearSteamCollections = viewModel::onClearSteamCollections,
        onCuratedListToggle = viewModel::onCuratedListToggle,
        onClearCuratedLists = viewModel::onClearCuratedLists,
        onOptionsPanelToggle = viewModel::onOptionsPanelToggle,
        onTabChanged = viewModel::onTabChanged,
        onPreviousTab = viewModel::onPreviousTab,
        onNextTab = viewModel::onNextTab,
        isOffline = isOffline,
        isSteamConnected = isSteamConnected,
    )
    FirstGameHost()
    FirstGameMoreDialog(
        onShowCompatible = {
            if (!state.appInfoSortType.contains(AppFilter.COMPATIBLE)) viewModel.onFilterChanged(AppFilter.COMPATIBLE)
        },
    )
}

/** Carousel focus target meaning the layout's opening game rather than a picked one. */
private const val CAROUSEL_HOME_INDEX = -1

private fun isGameControllerConnected(): Boolean =
    InputDevice.getDeviceIds().any { id ->
        val device = InputDevice.getDevice(id) ?: return@any false
        val sources = device.sources
        sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
    }

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun LibraryScreenContent(
    state: LibraryState,
    listState: LazyGridState,
    sheetState: SheetState,
    importState: LibraryViewModel.CustomGameImportState = LibraryViewModel.CustomGameImportState(),
    onImportCustomGame: (Uri, Boolean) -> Unit = { _, _ -> },
    onFilterChanged: (AppFilter) -> Unit,
    onPageChange: (Int) -> Unit,
    onModalBottomSheet: (Boolean) -> Unit,
    onIsSearching: (Boolean) -> Unit,
    onSearchQuery: (String) -> Unit,
    onClickPlay: (String, Boolean) -> Unit,
    onTestGraphics: (String) -> Unit,
    onPlayWithDiagnostics: (String) -> Unit,
    onAiDebugRun: (String) -> Unit,
    onRefresh: () -> Unit,
    onNavigateRoute: (String) -> Unit,
    onLogout: () -> Unit,
    onGoOnline: () -> Unit,
    onDownloadsClick: () -> Unit = {},
    onSourceToggle: (GameSource) -> Unit,
    onAddCustomGameFolder: (String) -> Unit,
    onSortOptionChanged: (SortOption) -> Unit,
    onShelfLayoutShown: (Boolean) -> Unit = {},
    onSteamCollectionToggle: (String) -> Unit,
    onClearSteamCollections: () -> Unit,
    onCuratedListToggle: (String) -> Unit,
    onClearCuratedLists: () -> Unit,
    onOptionsPanelToggle: (Boolean) -> Unit,
    onTabChanged: (LibraryTab) -> Unit,
    onPreviousTab: () -> Unit,
    onNextTab: () -> Unit,
    isOffline: Boolean = false,
    isSteamConnected: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleScope = LocalLifecycleOwner.current.lifecycleScope

    val gogOAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) {
            val message = result.data?.getStringExtra(GOGOAuthActivity.EXTRA_ERROR)
                ?: context.getString(R.string.gog_login_cancel)
            SnackbarManager.show(message)
            return@rememberLauncherForActivityResult
        }
        val code = result.data?.getStringExtra(GOGOAuthActivity.EXTRA_AUTH_CODE)
        if (code == null) {
            val message = result.data?.getStringExtra(GOGOAuthActivity.EXTRA_ERROR)
                ?: context.getString(R.string.gog_login_cancel)
            SnackbarManager.show(message)
            return@rememberLauncherForActivityResult
        }
        lifecycleScope.launch {
            PlatformOAuthHandlers.handleGogAuthentication(
                context = context,
                authCode = code,
                coroutineScope = lifecycleScope,
                onLoadingChange = { },
                onError = { msg ->
                    if (msg != null) {
                        SnackbarManager.show(msg)
                    }
                },
                onSuccess = {
                    SnackbarManager.show(context.getString(R.string.gog_login_success_title))
                },
                onDialogClose = { },
            )
        }
    }

    val epicOAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) {
            val message = result.data?.getStringExtra(EpicOAuthActivity.EXTRA_ERROR)
                ?: context.getString(R.string.epic_login_cancel)
            SnackbarManager.show(message)
            return@rememberLauncherForActivityResult
        }
        val code = result.data?.getStringExtra(EpicOAuthActivity.EXTRA_AUTH_CODE)
        if (code == null) {
            val message = result.data?.getStringExtra(EpicOAuthActivity.EXTRA_ERROR)
                ?: context.getString(R.string.epic_login_cancel)
            SnackbarManager.show(message)
            return@rememberLauncherForActivityResult
        }
        lifecycleScope.launch {
            PlatformOAuthHandlers.handleEpicAuthentication(
                context = context,
                authCode = code,
                coroutineScope = lifecycleScope,
                onLoadingChange = { },
                onError = { msg ->
                    if (msg != null) {
                        SnackbarManager.show(msg)
                    }
                },
                onSuccess = {
                    SnackbarManager.show(context.getString(R.string.epic_login_success_title))
                },
                onDialogClose = { },
            )
        }
    }

    val amazonOAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) {
            val message = result.data?.getStringExtra(AmazonOAuthActivity.EXTRA_ERROR)
                ?: context.getString(R.string.amazon_login_cancel)
            SnackbarManager.show(message)
            return@rememberLauncherForActivityResult
        }
        val code = result.data?.getStringExtra(AmazonOAuthActivity.EXTRA_AUTH_CODE)
        if (code == null) {
            val message = result.data?.getStringExtra(AmazonOAuthActivity.EXTRA_ERROR)
                ?: context.getString(R.string.amazon_login_cancel)
            SnackbarManager.show(message)
            return@rememberLauncherForActivityResult
        }
        lifecycleScope.launch {
            PlatformOAuthHandlers.handleAmazonAuthentication(
                context = context,
                authCode = code,
                coroutineScope = lifecycleScope,
                onLoadingChange = { },
                onError = { msg ->
                    if (msg != null) {
                        SnackbarManager.show(msg)
                    }
                },
                onSuccess = {
                    SnackbarManager.show(context.getString(R.string.amazon_login_success_title))
                },
                onDialogClose = { },
            )
        }
    }

    var selectedAppId by remember { mutableStateOf<String?>(null) }
    PageSoundOnOpenChange(selectedAppId != null)
    TabSoundOnChange(state.currentTab)
    val carouselListState = rememberLazyListState()
    val isViewWide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var savedPaneType by remember { mutableStateOf(PrefManager.libraryLayout) }
    // While a theme is on, a layout picked by hand wins over the theme's and is kept apart from the no-theme
    // preference; it is forgotten once no theme applies anything.
    val themeSpec = PluviaTheme.spec
    val themed = !themeSpec.isEmpty
    var themedPaneType by remember(themed) {
        mutableStateOf(if (themed) PrefManager.themedLibraryLayout else PaneType.UNDECIDED)
    }
    val currentPaneType = when {
        !themed -> savedPaneType
        themedPaneType != PaneType.UNDECIDED -> themedPaneType
        else -> themeSpec.layout?.libraryLayout.toThemePaneType() ?: savedPaneType
    }
    // The Shelf keeps a sort of its own, recently played until one is picked there.
    val shelfShown = currentPaneType == PaneType.ROW
    var recDisclosureShown by remember { mutableStateOf(PrefManager.recDisclosureShown) }
    var showRecTeaserDialog by remember { mutableStateOf(false) }
    val onRecTeaserTapped = {
        if (PrefManager.usageAnalyticsEnabled) PostHog.capture(event = "rec_teaser_tapped")
        showRecTeaserDialog = true
    }
    val recTeaserVisible = state.appInfoList.firstOrNull()?.isRecTeaser == true
    LaunchedEffect(recTeaserVisible) {
        if (recTeaserVisible && PrefManager.usageAnalyticsEnabled) {
            PostHog.capture(event = "rec_teaser_shown")
        }
    }

    // Initialize layout if undecided
    LaunchedEffect(Unit) {
        if (savedPaneType == PaneType.UNDECIDED) {
            savedPaneType = if (isViewWide) PaneType.GRID_HERO else PaneType.GRID_CAPSULE
            PrefManager.libraryLayout = savedPaneType
        }
    }

    val rootFocusRequester = remember { FocusRequester() }
    val gridFirstItemFocusRequester = remember { FocusRequester() }
    val carouselFocusRequester = remember { FocusRequester() }
    // Saved so focus comes back to the same card after another screen (settings, a game) replaced the library.
    var gridFocusTargetListIndex by rememberSaveable { mutableIntStateOf(0) }
    // CAROUSEL_HOME_INDEX until a game is picked: the layout's opening game, resolved against the current list.
    var carouselFocusTargetListIndex by rememberSaveable { mutableIntStateOf(CAROUSEL_HOME_INDEX) }
    // The game of the card focused or opened last; its index can move when the list changes.
    var lastFocusedAppId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingGridFocusRequest by remember { mutableStateOf(false) }
    var pendingCarouselFocusRequest by remember { mutableStateOf(false) }

    var shelfShownBefore by rememberSaveable { mutableStateOf(shelfShown) }
    LaunchedEffect(shelfShown) {
        onShelfLayoutShown(shelfShown)
        // The Shelf opens on its opening game with the row at its start; coming back to the library keeps both.
        if (shelfShown && !shelfShownBefore) {
            carouselFocusTargetListIndex = CAROUSEL_HOME_INDEX
            carouselListState.scrollToItem(0)
        }
        shelfShownBefore = shelfShown
    }

    var recommendationItemCount by remember { mutableIntStateOf(0) }

    var isSystemMenuOpen by remember { mutableStateOf(false) }
    // Track previous overlay states to detect when they close
    var wasSystemMenuOpen by remember { mutableStateOf(false) }
    var wasOptionsPanelOpen by remember { mutableStateOf(false) }
    // Keep a stable reference to the selected item so detail view doesn't disappear during list refresh/pagination.
    var selectedLibraryItem by remember { mutableStateOf<LibraryItem?>(null) }
    val favorites by FavoritesManager.favorites.collectAsStateWithLifecycle()
    val favoritesLoaded by FavoritesManager.loaded.collectAsStateWithLifecycle()
    val filterFabExpanded by remember(currentPaneType, listState, carouselListState) {
        derivedStateOf {
            if (currentPaneType.isCarouselPane) {
                carouselListState.firstVisibleItemIndex == 0
            } else {
                listState.firstVisibleItemIndex == 0
            }
        }
    }

    // Dialog state for add custom game prompt
    var showAddCustomGameDialog by remember { mutableStateOf(false) }
    var dontShowAgain by remember { mutableStateOf(false) }
    var previousAppCount by remember { mutableIntStateOf(state.appInfoList.size) }
    var controllerBootstrapNeeded by remember { mutableStateOf(true) }
    var rootHasFocus by remember { mutableStateOf(false) }
    // the bare root holding focus (empty tab, after a bumper) shows no ring
    var rootIsFocused by remember { mutableStateOf(false) }
    // True while focus lives in the top tab bar. The delayed focus-restoration effects below must
    // not yank focus back to the grid when the user has moved up into the tab bar (the action
    // buttons would otherwise light up for ~100ms and then lose focus).
    var tabBarHasFocus by remember { mutableStateOf(false) }
    var lastBootstrapAtMs by remember { mutableLongStateOf(0L) }

    fun getContentLastIndex(): Int {
        return if (state.currentTab == LibraryTab.RECOMMENDED) {
            (recommendationItemCount - 1).coerceAtLeast(0)
        } else {
            state.appInfoList.lastIndex.coerceAtLeast(0)
        }
    }

    fun firstVisibleContentIndex(): Int {
        val lastIndex = getContentLastIndex()
        if (lastIndex < 0) return 0

        return if (currentPaneType.isCarouselPane) {
            carouselListState.firstVisibleItemIndex.coerceIn(0, lastIndex)
        } else {
            listState.firstVisibleItemIndex.coerceIn(0, lastIndex)
        }
    }

    fun shelfLeadsWithRec(): Boolean =
        shelfShown && state.currentTab != LibraryTab.RECOMMENDED &&
            shelfLeadsWithRecommendation(state.appInfoList.size) { state.appInfoList[it].isRecommended }

    fun currentCarouselFocusTargetIndex(): Int {
        val lastIndex = getContentLastIndex()
        if (lastIndex < 0) return 0

        // The Shelf opens on the most recently played game, after a recommendation leading the list.
        val index = if (carouselFocusTargetListIndex == CAROUSEL_HOME_INDEX) {
            shelfHomeIndex(shelfLeadsWithRec())
        } else {
            carouselFocusTargetListIndex
        }
        return index.coerceIn(0, lastIndex)
    }

    // Carousels pass the raw target, so the opening game stays unresolved until a game is picked.
    fun isGridCardInView(listIndex: Int): Boolean =
        listState.layoutInfo.visibleItemsInfo.any { it.index == listIndex }

    // The grid keeps the card focused last while it is in view, so a request lands on it at once.
    fun preferredContentFocusIndex(): Int = when {
        currentPaneType.isCarouselPane -> carouselFocusTargetListIndex
        state.currentTab != LibraryTab.RECOMMENDED && isGridCardInView(gridFocusTargetListIndex) -> gridFocusTargetListIndex
        else -> firstVisibleContentIndex()
    }

    val inputModeManager = LocalInputModeManager.current

    // The card focused last while its game is still in the list, else the preferred one. Recommended tab cards
    // are not in the app list, so that tab keeps the preferred one.
    fun restoreContentFocusIndex(): Int {
        if (state.currentTab == LibraryTab.RECOMMENDED) return preferredContentFocusIndex()
        val savedIndex = if (currentPaneType.isCarouselPane) carouselFocusTargetListIndex else gridFocusTargetListIndex
        val appId = lastFocusedAppId ?: return preferredContentFocusIndex()
        val index = if (state.appInfoList.getOrNull(savedIndex)?.appId == appId) {
            savedIndex
        } else {
            state.appInfoList.indexOfFirst { it.appId == appId }
        }
        if (index < 0) return preferredContentFocusIndex()
        // touch input keeps its scroll position: a card scrolled out of view comes back only under controller input
        if (!currentPaneType.isCarouselPane &&
            inputModeManager.inputMode != InputMode.Keyboard &&
            !isGridCardInView(index)
        ) {
            return preferredContentFocusIndex()
        }
        return index
    }

    fun onContentFocused(listIndex: Int) {
        state.appInfoList.getOrNull(listIndex)?.let { lastFocusedAppId = it.appId }
    }

    fun ensureKeyboardInputMode() {
        if (isGameControllerConnected()) {
            if (inputModeManager.inputMode != InputMode.Keyboard) {
                inputModeManager.requestInputMode(InputMode.Keyboard)
            }
        }
    }

    // Moved all state.appInfoList.isNotEmpty() checking to this function
    fun isListFocusable(): Boolean = state.appInfoList.isNotEmpty() || state.currentTab == LibraryTab.RECOMMENDED

    fun requestGridFocusOrDefer() {
        if (!isListFocusable()) return
        ensureKeyboardInputMode()
        try {
            gridFirstItemFocusRequester.requestFocus()
            pendingGridFocusRequest = false
            lastBootstrapAtMs = SystemClock.uptimeMillis()
        } catch (_: IllegalStateException) {
            pendingGridFocusRequest = true
        }
    }

    fun requestCarouselFocusOrDefer(targetListIndex: Int = carouselFocusTargetListIndex) {
        if (!isListFocusable()) return
        ensureKeyboardInputMode()
        val attachedIndex = currentCarouselFocusTargetIndex()
        carouselFocusTargetListIndex = if (targetListIndex == CAROUSEL_HOME_INDEX) {
            CAROUSEL_HOME_INDEX
        } else {
            targetListIndex.coerceIn(0, getContentLastIndex())
        }
        // the requester follows the target card, so a new target is requested once it has moved
        if (currentCarouselFocusTargetIndex() != attachedIndex) {
            pendingCarouselFocusRequest = true
            lastBootstrapAtMs = SystemClock.uptimeMillis()
            return
        }
        try {
            carouselFocusRequester.requestFocus()
            pendingCarouselFocusRequest = false
            lastBootstrapAtMs = SystemClock.uptimeMillis()
        } catch (_: IllegalStateException) {
            pendingCarouselFocusRequest = true
        }
    }

    fun requestContentFocusOrDefer(targetListIndex: Int = preferredContentFocusIndex()) {
        if (!isListFocusable()) return
        if (currentPaneType.isCarouselPane) {
            requestCarouselFocusOrDefer(targetListIndex)
        } else if (targetListIndex != gridFocusTargetListIndex) {
            // the requester follows the target card, so a new target is requested once it has moved
            ensureKeyboardInputMode()
            gridFocusTargetListIndex = targetListIndex
            pendingGridFocusRequest = true
            lastBootstrapAtMs = SystemClock.uptimeMillis()
        } else {
            requestGridFocusOrDefer()
        }
    }

    fun requestRootFocusSafe() {
        ensureKeyboardInputMode()
        try {
            rootFocusRequester.requestFocus()
        } catch (_: IllegalStateException) {}
    }

    // D-pad down from the search field. The deferred requests above wait out the search, so this one retries itself.
    val searchFocusScope = rememberCoroutineScope()
    suspend fun focusFirstSearchResult() {
        ensureKeyboardInputMode()
        val carousel = currentPaneType.isCarouselPane
        val moved = if (carousel) currentCarouselFocusTargetIndex() != 0 else gridFocusTargetListIndex != 0
        if (carousel) carouselFocusTargetListIndex = 0 else gridFocusTargetListIndex = 0
        if (carousel) carouselListState.scrollToItem(0) else listState.scrollToItem(0)
        val requester = if (carousel) carouselFocusRequester else gridFirstItemFocusRequester
        // the requester follows the target card, which takes a recomposition to move
        if (moved) repeat(2) { withFrameNanos { } }
        repeat(8) {
            val focused = try {
                requester.requestFocus(FocusDirection.Down)
            } catch (_: IllegalStateException) {
                false
            }
            if (focused) return
            withFrameNanos { }
        }
    }

    fun focusedLibraryItem(): LibraryItem? {
        if (state.currentTab == LibraryTab.RECOMMENDED) return null
        val focusedIndex = if (currentPaneType.isCarouselPane) {
            currentCarouselFocusTargetIndex()
        } else {
            gridFocusTargetListIndex
        }
        return state.appInfoList.getOrNull(focusedIndex)?.takeUnless { it.isRecommended }
    }

    fun toggleFocusedFavorite(): Boolean {
        val item = focusedLibraryItem() ?: return false
        toggleFavorite(context, item.appId, item.name)
        return true
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { }

    val folderPicker = rememberCustomGameFolderPicker(
        onPathSelected = { path ->
            // When a folder is selected via OpenDocumentTree, the user has already granted
            // URI permissions for that specific folder. We should verify we can access it
            // rather than checking for broad storage permissions.
            val folder = java.io.File(path)
            val canAccess = try {
                folder.exists() && (folder.isDirectory && folder.canRead())
            } catch (e: Exception) {
                false
            }

            // Only request permissions if we can't access the folder AND it's outside the sandbox
            // (folders selected via OpenDocumentTree should already be accessible)
            if (!canAccess && !CustomGameScanner.hasStoragePermission(context, path)) {
                requestPermissionsForPath(context, path, storagePermissionLauncher)
            }
            onAddCustomGameFolder(path)
        },
        onFailure = {
            SnackbarManager.show(context.getString(R.string.custom_game_folder_add_failed))
        },
    )

    // Modern add path: import the picked folder into app-owned storage via the SAF grant,
    // since the map-in-place flow needs MANAGE_EXTERNAL_STORAGE
    var showModernImportDialog by remember { mutableStateOf(false) }
    var importRemoveOriginal by rememberSaveable { mutableStateOf(false) }
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            onImportCustomGame(uri, importRemoveOriginal)
        }
    }

    // Handle opening folder picker (with dialog check)
    val onAddCustomGameClick = {
        if (BuildConfig.MODERN_ANDROID) {
            showModernImportDialog = true
        } else if (PrefManager.showAddCustomGameDialog) {
            showAddCustomGameDialog = true
        } else {
            folderPicker.launchPicker()
        }
    }

    BackHandler(enabled = isSystemMenuOpen) {
        isSystemMenuOpen = false
    }

    BackHandler(enabled = state.isOptionsPanelOpen) {
        onOptionsPanelToggle(false)
    }

    BackHandler(enabled = state.isSearching && selectedAppId == null) {
        onIsSearching(false)
        onSearchQuery("")
    }

    BackHandler(selectedLibraryItem != null) {
        selectedAppId = null
        selectedLibraryItem = null
    }

    // Focus back on the card focused last, from the latest state: the waits below can outlast a recomposition.
    val restoreFocus by rememberUpdatedState {
        if (selectedAppId == null && !isSystemMenuOpen && !state.isOptionsPanelOpen && !tabBarHasFocus) {
            if (isListFocusable()) {
                requestContentFocusOrDefer(restoreContentFocusIndex())
            } else {
                // Empty list - focus root so bumpers still work
                requestRootFocusSafe()
            }
        }
    }
    val windowInfo = LocalWindowInfo.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Restore focus when returning from game detail (without reloading list). Entering the library is handled by
    // the tab effect below; a page closed by touch leaves the list without a ring.
    var detailWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(selectedAppId) {
        if (selectedAppId != null) {
            controllerBootstrapNeeded = true
            detailWasOpen = true
            return@LaunchedEffect
        }
        if (!detailWasOpen) return@LaunchedEffect
        detailWasOpen = false
        // Brief delay to let the UI settle after transition
        kotlinx.coroutines.delay(100)
        if (inputModeManager.inputMode == InputMode.Keyboard) restoreFocus()
    }


    // Padding for the library *list* view (tab bar, grid, search bar) so content
    // never draws behind the display cutout. The window now opts in to
    // LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES via Theme.Pluvia, so:
    //   * Status bar visible (portrait):   statusBars insets already cover the top notch.
    //   * Status bar hidden (portrait):    statusBars insets are 0; displayCutout supplies
    //                                       the notch height so content isn't behind the notch.
    //   * Landscape (cutout on a side):    statusBars is top-only; displayCutout supplies
    //                                       the side inset so the tab bar isn't clipped.
    //   * Navigation buttons on a side:    navigationBars supplies the side inset so the
    //                                       menu button isn't under the system buttons.
    // Bottom is intentionally excluded so scroll content can reach the bottom edge.
    //
    // The detail (game) page deliberately does NOT use this — the hero image is meant
    // to bleed through the cutout, so AppScreenContent insets only the elements that
    // need to stay tappable (e.g. the back button) instead.
    val safePaddingModifier = if (selectedLibraryItem == null) {
        Modifier.windowInsetsPadding(
            WindowInsets.statusBars
                .union(WindowInsets.displayCutout)
                .union(WindowInsets.navigationBars)
                .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        )
    } else {
        Modifier
    }

    // Restore focus after tab change - handles both empty and populated tabs. This also runs whenever the library
    // is composed again (app start, back from settings or a game), which keeps the card focused last.
    var focusedTab by rememberSaveable { mutableStateOf<LibraryTab?>(null) }
    LaunchedEffect(state.currentTab) {
        val tabChanged = focusedTab != null && focusedTab != state.currentTab
        focusedTab = state.currentTab
        // the last card belongs to the tab left behind
        if (tabChanged) lastFocusedAppId = null
        // Brief delay to let list populate after tab change
        kotlinx.coroutines.delay(150)

        // The user may have moved focus up into the tab bar during the delay; don't yank it back.
        if (tabBarHasFocus) return@LaunchedEffect
        if (selectedAppId != null || isSystemMenuOpen || state.isOptionsPanelOpen) return@LaunchedEffect

        if (!isListFocusable()) {
            // Empty tab - focus root so bumpers still work
            requestRootFocusSafe()
        } else if (tabChanged) {
            // Tab has content - focus its first item, or the carousel's opening game
            requestContentFocusOrDefer(if (currentPaneType.isCarouselPane) CAROUSEL_HOME_INDEX else 0)
        } else {
            requestContentFocusOrDefer(restoreContentFocusIndex())
        }
    }

    LaunchedEffect(
        pendingGridFocusRequest,
        gridFocusTargetListIndex,
        state.appInfoList.size,
        selectedAppId,
        isSystemMenuOpen,
        state.isOptionsPanelOpen,
        state.isSearching,
    ) {
        if (pendingGridFocusRequest && isListFocusable()) {
            if (selectedAppId == null && !isSystemMenuOpen && !state.isOptionsPanelOpen && !state.isSearching) {
                // a card scrolled out of view has no requester attached; touch input keeps its scroll position
                val targetIndex = gridFocusTargetListIndex
                if (inputModeManager.inputMode == InputMode.Keyboard &&
                    state.currentTab != LibraryTab.RECOMMENDED &&
                    targetIndex in state.appInfoList.indices &&
                    listState.layoutInfo.visibleItemsInfo.none { it.index == targetIndex }
                ) {
                    listState.scrollToItem(targetIndex)
                }
                // let the requester move onto the target card first
                repeat(2) { withFrameNanos { } }
                var retries = 0
                while (pendingGridFocusRequest && retries < 8) {
                    try {
                        gridFirstItemFocusRequester.requestFocus()
                        pendingGridFocusRequest = false
                    } catch (_: IllegalStateException) {
                        retries++
                        // FocusRequester can be temporarily detached during recomposition.
                        kotlinx.coroutines.delay(32)
                    }
                }
            }
        }
    }

    LaunchedEffect(
        pendingCarouselFocusRequest,
        carouselFocusTargetListIndex,
        state.appInfoList.size,
        selectedAppId,
        isSystemMenuOpen,
        state.isOptionsPanelOpen,
        state.isSearching,
    ) {
        if (pendingCarouselFocusRequest && isListFocusable()) {
            if (selectedAppId == null && !isSystemMenuOpen && !state.isOptionsPanelOpen && !state.isSearching) {
                val targetIndex = currentCarouselFocusTargetIndex()
                if (carouselListState.layoutInfo.visibleItemsInfo.none { it.index == targetIndex }) {
                    carouselListState.scrollToItem(
                        if (shelfShown) shelfScrollAnchor(targetIndex, shelfLeadsWithRec()) else targetIndex,
                    )
                }
                // let the requester move onto the target card first
                repeat(2) { withFrameNanos { } }
                var retries = 0
                while (pendingCarouselFocusRequest && retries < 8) {
                    try {
                        carouselFocusRequester.requestFocus()
                        pendingCarouselFocusRequest = false
                    } catch (_: IllegalStateException) {
                        retries++
                        kotlinx.coroutines.delay(32)
                    }
                }
            }
        }
    }

    // If the app list starts empty and populates later, bootstrap controller focus once content is ready.
    LaunchedEffect(
        state.appInfoList.size,
        selectedAppId,
        isSystemMenuOpen,
        state.isOptionsPanelOpen,
        state.isSearching,
    ) {
        val currentCount = state.appInfoList.size
        val listBecameNonEmpty = previousAppCount == 0 && currentCount > 0
        val listBecameEmpty = previousAppCount > 0 && currentCount == 0

        if (listBecameNonEmpty && selectedAppId == null && !isSystemMenuOpen && !state.isOptionsPanelOpen && !state.isSearching && !tabBarHasFocus) {
            requestContentFocusOrDefer(restoreContentFocusIndex())
        }
        if (listBecameEmpty && selectedAppId == null && !isSystemMenuOpen && !state.isOptionsPanelOpen && !state.isSearching && !tabBarHasFocus) {
            // Empty tabs can drop focused children; re-anchor focus at the root so bumper nav keeps working.
            requestRootFocusSafe()
        }

        previousAppCount = currentCount
    }

    // Restore focus when System Menu or Options Panel closes
    LaunchedEffect(isSystemMenuOpen, state.isOptionsPanelOpen) {
        val systemMenuJustClosed = wasSystemMenuOpen && !isSystemMenuOpen
        val optionsPanelJustClosed = wasOptionsPanelOpen && !state.isOptionsPanelOpen

        // Update previous state trackers
        wasSystemMenuOpen = isSystemMenuOpen
        wasOptionsPanelOpen = state.isOptionsPanelOpen

        if ((systemMenuJustClosed || optionsPanelJustClosed) && !state.isSearching) {
            // Give a brief moment for the overlay to animate out
            kotlinx.coroutines.delay(50)
            // a dialog opened from the menu (Themes) is its own window and drops requests made while it has
            // focus, so wait until the library window is focused again
            snapshotFlow { windowInfo.isWindowFocused }.first { it }
            if (inputModeManager.inputMode == InputMode.Keyboard) restoreFocus()
        }
    }

    // Restore focus when search closes. The search bar takes its focused node with it, and clearing the query
    // re-filters the list, so this waits for the list to settle. A result that kept focus is requested again: in the
    // full list it can sit out of view.
    var wasSearching by remember { mutableStateOf(state.isSearching) }
    var focusAfterSearch by remember { mutableStateOf(false) }
    val currentState by rememberUpdatedState(state)
    LaunchedEffect(state.isSearching) {
        if (wasSearching && !state.isSearching) focusAfterSearch = true
        wasSearching = state.isSearching
    }
    LaunchedEffect(focusAfterSearch) {
        if (!focusAfterSearch) return@LaunchedEffect
        kotlinx.coroutines.delay(50)
        // the full list may arrive after the search closed; wait a little for the card focused last to be back in it
        val appId = lastFocusedAppId
        if (appId != null) {
            withTimeoutOrNull(1000L) {
                snapshotFlow { currentState.appInfoList.any { it.appId == appId } }.first { it }
            }
            kotlinx.coroutines.delay(50)
        }
        focusAfterSearch = false
        if (currentState.isSearching) return@LaunchedEffect
        if (inputModeManager.inputMode == InputMode.Keyboard) restoreFocus()
    }

    // A dialog over the library (update, crash, themes) is its own window and drops focus requests made while it is
    // open. Once the library window has focus again, refocus only if nothing on the page kept it, and only while the
    // library is the current screen (not while a game or another screen is taking over).
    var windowLostFocus by remember { mutableStateOf(false) }
    LaunchedEffect(windowInfo.isWindowFocused) {
        if (!windowInfo.isWindowFocused) {
            windowLostFocus = true
            return@LaunchedEffect
        }
        if (!windowLostFocus) return@LaunchedEffect
        windowLostFocus = false
        kotlinx.coroutines.delay(100)
        if (inputModeManager.inputMode == InputMode.Keyboard &&
            !state.isSearching &&
            (!rootHasFocus || rootIsFocused) &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) {
            restoreFocus()
        }
    }

    // Global key/motion bootstrap path for cases where Compose focus was lost by touch mode.
    // This runs at the app event bus layer, independent of current Compose focus target.
    // Helper functions defined in composable scope to capture latest state on each recomposition.
    val canBootstrapContentFocus: () -> Boolean = {
        val now = SystemClock.uptimeMillis()
        selectedAppId == null &&
            !isSystemMenuOpen &&
            !state.isOptionsPanelOpen &&
            !state.isSearching &&
            isListFocusable() &&
            controllerBootstrapNeeded &&
            !rootHasFocus &&
            !tabBarHasFocus &&
            (now - lastBootstrapAtMs) > 250L
    }
    val canNavigateTabsWithoutFocus: () -> Boolean = {
        selectedAppId == null &&
            !isSystemMenuOpen &&
            !state.isOptionsPanelOpen &&
            !state.isSearching &&
            !rootHasFocus
    }

    DisposableEffect(Unit) {
        val onGlobalKeyEvent: (AndroidEvent.KeyEvent) -> Boolean = { androidEvent ->
            val event = androidEvent.event
            if (event.action != KeyEvent.ACTION_DOWN) {
                false
            } else {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L1 -> {
                        if (canNavigateTabsWithoutFocus()) {
                            onPreviousTab()
                            requestRootFocusSafe()
                            true
                        } else {
                            false
                        }
                    }

                    KeyEvent.KEYCODE_BUTTON_R1 -> {
                        if (canNavigateTabsWithoutFocus()) {
                            onNextTab()
                            requestRootFocusSafe()
                            true
                        } else {
                            false
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_BUTTON_L2,
                    KeyEvent.KEYCODE_BUTTON_R2,
                    KeyEvent.KEYCODE_BUTTON_THUMBL,
                    KeyEvent.KEYCODE_BUTTON_THUMBR,
                    -> {
                        if (canBootstrapContentFocus()) {
                            requestContentFocusOrDefer()
                            // Do not consume: let normal key routing continue after bootstrap.
                            false
                        } else {
                            false
                        }
                    }

                    else -> false
                }
            }
        }

        val onGlobalMotionEvent: (AndroidEvent.MotionEvent) -> Boolean = { androidEvent ->
            val event = androidEvent.event
            if (event == null || !canBootstrapContentFocus()) {
                false
            } else {
                val isMoveLike = event.actionMasked == MotionEvent.ACTION_MOVE
                val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
                val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
                val leftX = event.getAxisValue(MotionEvent.AXIS_X)
                val leftY = event.getAxisValue(MotionEvent.AXIS_Y)
                val hasDirectionalAxis = kotlin.math.abs(hatX) >= 0.5f ||
                    kotlin.math.abs(hatY) >= 0.5f ||
                    kotlin.math.abs(leftX) >= 0.6f ||
                    kotlin.math.abs(leftY) >= 0.6f

                if (isMoveLike && hasDirectionalAxis) {
                    requestContentFocusOrDefer()
                    // Do not consume: allow normal movement handling after bootstrap.
                    false
                } else {
                    false
                }
            }
        }

        PluviaApp.events.on<AndroidEvent.KeyEvent, Boolean>(onGlobalKeyEvent)
        PluviaApp.events.on<AndroidEvent.MotionEvent, Boolean>(onGlobalMotionEvent)

        onDispose {
            PluviaApp.events.off<AndroidEvent.KeyEvent, Boolean>(onGlobalKeyEvent)
            PluviaApp.events.off<AndroidEvent.MotionEvent, Boolean>(onGlobalMotionEvent)
        }
    }

    // Opens a Steam game's page from outside the library, e.g. a base game an add-on needs. The game may be
    // hidden by the current filter, so its card is built from the app row then.
    val openAppScope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val onOpenLibraryApp: (AndroidEvent.OpenLibraryApp) -> Unit = { event ->
            openAppScope.launch {
                val gameId = event.steamAppId
                val appId = "${GameSource.STEAM.name}_$gameId"
                val item = currentState.appInfoList.find { it.appId == appId }
                    ?: withContext(Dispatchers.IO) { SteamService.getAppInfoOf(gameId) }?.let { app ->
                        LibraryItem(
                            appId = appId,
                            name = app.name,
                            iconHash = app.clientIconHash,
                            capsuleImageUrl = app.getCapsuleUrl(),
                            headerImageUrl = app.headerUrl,
                            heroImageUrl = app.getHeroUrl(),
                            gameSource = GameSource.STEAM,
                        )
                    }
                    ?: return@launch
                val canInstall = withContext(Dispatchers.IO) {
                    !SteamService.isAppInstalled(gameId) &&
                        SteamService.getAppDownloadInfo(gameId) == null &&
                        !SteamService.hasPartialDownload(gameId)
                }
                lastFocusedAppId = appId
                selectedAppId = appId
                selectedLibraryItem = item
                if (canInstall && event.showInstallDialog) SteamAppScreen.showGameManagerDialog(gameId, GameManagerDialogState(visible = true))
            }
        }
        PluviaApp.events.on<AndroidEvent.OpenLibraryApp, Unit>(onOpenLibraryApp)
        onDispose {
            PluviaApp.events.off<AndroidEvent.OpenLibraryApp, Unit>(onOpenLibraryApp)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(PluviaTheme.screenBackground)
            .then(safePaddingModifier)
            .focusRequester(rootFocusRequester)
            .onFocusChanged { rootIsFocused = it.isFocused }
            .focusable()
            .onFocusChanged { focusState ->
                rootHasFocus = focusState.hasFocus
                if (focusState.hasFocus) {
                    controllerBootstrapNeeded = false
                } else {
                    controllerBootstrapNeeded = true
                }
            }
            .onPreviewKeyEvent { keyEvent ->
                // TODO: consider abstracting this
                // Handle gamepad buttons
                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    val keyCode = keyEvent.nativeKeyEvent.keyCode
                    val canBootstrapContentFocus = selectedAppId == null &&
                        !state.isOptionsPanelOpen &&
                        !isSystemMenuOpen &&
                        !state.isSearching &&
                        isListFocusable() &&
                        controllerBootstrapNeeded &&
                        // Don't pull focus to the grid while the user is on the tab bar (D-pad
                        // up/left/right and analog nudges aren't consumed by the bar otherwise).
                        !tabBarHasFocus

                    when (keyCode) {
                        // Navigation keys should bootstrap focus even before any item is selected.
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_LEFT,
                        KeyEvent.KEYCODE_DPAD_RIGHT,
                        KeyEvent.KEYCODE_BUTTON_L2,
                        KeyEvent.KEYCODE_BUTTON_R2,
                        KeyEvent.KEYCODE_BUTTON_THUMBL,
                        KeyEvent.KEYCODE_BUTTON_THUMBR,
                        -> {
                            if (canBootstrapContentFocus) {
                                requestContentFocusOrDefer()
                                false
                            } else {
                                false
                            }
                        }

                        // L1 button - previous tab
                        KeyEvent.KEYCODE_BUTTON_L1 -> {
                            if (selectedAppId == null && !state.isOptionsPanelOpen && !isSystemMenuOpen) {
                                if (canBootstrapContentFocus) {
                                    requestContentFocusOrDefer()
                                }
                                onPreviousTab()
                                true
                            } else {
                                false
                            }
                        }

                        // R1 button - next tab
                        KeyEvent.KEYCODE_BUTTON_R1 -> {
                            if (selectedAppId == null && !state.isOptionsPanelOpen && !isSystemMenuOpen) {
                                if (canBootstrapContentFocus) {
                                    requestContentFocusOrDefer()
                                }
                                onNextTab()
                                true
                            } else {
                                false
                            }
                        }

                        // SELECT button - toggle options panel (library filters/sort)
                        KeyEvent.KEYCODE_BUTTON_SELECT -> {
                            if (selectedAppId == null && !isSystemMenuOpen) {
                                onOptionsPanelToggle(!state.isOptionsPanelOpen)
                                true
                            } else {
                                false
                            }
                        }

                        // START button - toggle system menu (profile/settings)
                        KeyEvent.KEYCODE_BUTTON_START,
                        KeyEvent.KEYCODE_MENU,
                        -> {
                            if (selectedAppId == null && !state.isOptionsPanelOpen) {
                                isSystemMenuOpen = !isSystemMenuOpen
                                true
                            } else {
                                false
                            }
                        }

                        // Y button - toggle search
                        KeyEvent.KEYCODE_BUTTON_Y -> {
                            if (selectedAppId == null && !state.isOptionsPanelOpen && !isSystemMenuOpen) {
                                // typing on the soft keyboard by touch leaves touch mode on, which would hide the rings
                                ensureKeyboardInputMode()
                                onIsSearching(!state.isSearching)
                                true
                            } else {
                                false
                            }
                        }

                        // X button - toggle favorite for the focused game
                        KeyEvent.KEYCODE_BUTTON_X -> {
                            if (selectedAppId == null &&
                                !state.isSearching &&
                                !state.isOptionsPanelOpen &&
                                !isSystemMenuOpen &&
                                !tabBarHasFocus
                            ) {
                                toggleFocusedFavorite()
                            } else {
                                false
                            }
                        }

                        // B button - contextual back / open system menu
                        KeyEvent.KEYCODE_BUTTON_B -> {
                            if (selectedAppId != null) {
                                // Let LibraryAppScreen handle its own B-button
                                false
                            } else if (isSystemMenuOpen) {
                                isSystemMenuOpen = false
                                true
                            } else if (state.isOptionsPanelOpen) {
                                onOptionsPanelToggle(false)
                                true
                            } else if (state.isSearching) {
                                ensureKeyboardInputMode()
                                onIsSearching(false)
                                onSearchQuery("")
                                true
                            } else {
                                // Root library view: open system menu
                                isSystemMenuOpen = true
                                true
                            }
                        }

                        else -> false
                    }
                } else {
                    false
                }
            }
    ) {
        if (selectedAppId == null) {
            val barBlur = LocalBarBlur.current
            // Use Box to allow content to scroll behind the tab bar
            Box(modifier = Modifier.fillMaxSize()) {
                if (showRecTeaserDialog) {
                    RecommendationDisclosureDialog(
                        onContinue = {
                            PrefManager.recDisclosureShown = true
                            recDisclosureShown = true
                            showRecTeaserDialog = false
                            PluviaApp.events.emit(AndroidEvent.RecommendationToggleChanged)
                        },
                        onDismiss = {
                            PrefManager.recTeaserDismissedDay = System.currentTimeMillis() / (24L * 60 * 60 * 1000)
                            showRecTeaserDialog = false
                        },
                        source = "hero",
                    )
                }
                // When on Steam/GOG/Epic/Amazon tab and not logged in, or LOCAL tab with no custom games, show splash
                if (state.currentTab == LibraryTab.RECOMMENDED) {
                    if (recDisclosureShown) {
                        RecommendedTabPane(
                            currentPaneType = currentPaneType,
                            onNavigate = { item ->
                                selectedAppId = item.appId
                                selectedLibraryItem = item
                            },
                            modifier = Modifier.fillMaxSize().barBlurSource(barBlur, zIndex = 1f),
                            firstCarouselItemFocusRequester = carouselFocusRequester,
                            firstGridItemFocusRequester = gridFirstItemFocusRequester,
                            focusTargetListIndex = if (currentPaneType.isCarouselPane) currentCarouselFocusTargetIndex() else gridFocusTargetListIndex,
                            onFocusedIndexChanged = { carouselFocusTargetListIndex = it },
                            onItemCountChanged = { recommendationItemCount = it },
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize())
                        RecommendationDisclosureDialog(
                            onContinue = {
                                PrefManager.recDisclosureShown = true
                                recDisclosureShown = true
                                PluviaApp.events.emit(AndroidEvent.RecommendationToggleChanged)
                            },
                            onDismiss = { onTabChanged(LibraryTab.ALL) },
                        )
                    }
                } else {
                val storeHelperFailures by StoreGames.helperFailures.collectAsStateWithLifecycle()
                val showEmptyStateSplash = when (state.currentTab) {
                    LibraryTab.STEAM -> !SteamUtils.hasStoredCredentials() && !state.isLoading
                    LibraryTab.GOG -> !GOGService.hasStoredCredentials(context)
                    LibraryTab.EPIC -> !EpicService.hasStoredCredentials(context)
                    LibraryTab.AMAZON -> !AmazonService.hasStoredCredentials(context)
                    LibraryTab.LOCAL -> PrefManager.customGamesCount == 0
                    else -> state.currentTab.store?.let {
                        !StoreGames.isSignedIn(context, it) || it in storeHelperFailures ||
                            StoreGames.availability(context, it) == StoreGames.Availability.UNAVAILABLE
                    } ?: false
                }
                // Favorites tab has its own empty state. Only show it once favorites have loaded and
                // the list has settled, so a genuinely empty tab is explained instead of flashing a
                // blank screen (or the empty message before stored favorites arrive).
                val showFavoritesEmptyState = state.currentTab == LibraryTab.FAVORITES &&
                    favoritesLoaded && !state.isLoading && state.appInfoList.isEmpty()
                if (showEmptyStateSplash) {
                    val (messageResId, buttonResId, onAction) = sourceSplashAction(
                        tab = state.currentTab,
                        context = context,
                        onGoOnline = onGoOnline,
                        onAddCustomGameClick = onAddCustomGameClick,
                        launchGogOAuth = { gogOAuthLauncher.launch(Intent(context, GOGOAuthActivity::class.java)) },
                        launchEpicOAuth = { epicOAuthLauncher.launch(Intent(context, EpicOAuthActivity::class.java)) },
                        launchAmazonOAuth = { amazonOAuthLauncher.launch(Intent(context, AmazonOAuthActivity::class.java)) },
                    )
                    LibrarySourceNotLoggedInSplash(
                        messageResId = messageResId,
                        signInButtonLabelResId = buttonResId,
                        onSignInClick = onAction,
                        messageArgs = state.currentTab.store?.let { arrayOf<Any>(StoreAdapters.displayName(it)) } ?: emptyArray(),
                        modifier = Modifier.fillMaxSize().barBlurSource(barBlur, zIndex = 1f),
                    )
                } else if (showFavoritesEmptyState) {
                    if (favorites.isEmpty()) {
                        LibraryFavoritesEmptyState(
                            titleResId = R.string.favorites_empty_title,
                            messageResId = R.string.favorites_empty_message,
                            actionLabelResId = R.string.favorites_empty_action,
                            onAction = { onTabChanged(LibraryTab.ALL) },
                            modifier = Modifier.fillMaxSize().barBlurSource(barBlur, zIndex = 1f),
                        )
                    } else {
                        // Favorites exist but none are visible — filtered out by the current search
                        // or unavailable (source logged out / game removed).
                        LibraryFavoritesEmptyState(
                            titleResId = R.string.favorites_empty_filtered_title,
                            messageResId = R.string.favorites_empty_filtered_message,
                            modifier = Modifier.fillMaxSize().barBlurSource(barBlur, zIndex = 1f),
                        )
                    }
                } else {
                    // Library list (content scrolls behind tab bar)
                    if (currentPaneType.isCarouselPane) {
                        LibraryCarouselPane(
                            state = state,
                            listState = carouselListState,
                            onPageChange = onPageChange,
                            onNavigate = { appId ->
                                val item = state.appInfoList.find { it.appId == appId }
                                if (item?.isRecTeaser == true) {
                                    if (!item.isRecLoading && !recDisclosureShown) {
                                        onRecTeaserTapped()
                                    }
                                } else {
                                    // a tap opens a game without focusing its card
                                    lastFocusedAppId = appId
                                    selectedAppId = appId
                                    selectedLibraryItem = item
                                }
                            },
                            onRefresh = onRefresh,
                            modifier = Modifier.fillMaxSize().barBlurSource(barBlur, zIndex = 1f),
                            firstCarouselItemFocusRequester = carouselFocusRequester,
                            focusTargetListIndex = currentCarouselFocusTargetIndex(),
                            // Focus landing on the opening game keeps it the opening one while the list settles.
                            onFocusedIndexChanged = {
                                if (it != currentCarouselFocusTargetIndex()) carouselFocusTargetListIndex = it
                                onContentFocused(it)
                            },
                            shelf = currentPaneType == PaneType.ROW,
                        )
                    } else {
                        LibraryListPane(
                            state = state,
                            listState = listState,
                            currentLayout = currentPaneType,
                            firstGridItemFocusRequester = gridFirstItemFocusRequester,
                            focusTargetListIndex = gridFocusTargetListIndex,
                            onPageChange = onPageChange,
                            onNavigate = { appId ->
                                val item = state.appInfoList.find { it.appId == appId }
                                if (item?.isRecTeaser == true) {
                                    if (!item.isRecLoading && !recDisclosureShown) {
                                        onRecTeaserTapped()
                                    }
                                } else {
                                    lastFocusedAppId = appId
                                    selectedAppId = appId
                                    selectedLibraryItem = item
                                }
                            },
                            onRefresh = onRefresh,
                            modifier = Modifier.fillMaxSize().barBlurSource(barBlur, zIndex = 1f),
                            onFocusedIndexChanged = {
                                gridFocusTargetListIndex = it
                                onContentFocused(it)
                            },
                        )
                    }
                }
                }

                // Top overlay: Tab bar OR Search bar
                if (state.isSearching) {
                    // Search overlay replaces tab bar when searching
                    // TODO: Gamepad focus is a bit wonky whenever we show the search bar
                    LibrarySearchBar(
                        isVisible = true,
                        searchQuery = state.searchQuery,
                        resultCount = state.totalAppsInFilter,
                        onScrollToTop = {
                            if (currentPaneType.isCarouselPane) {
                                carouselFocusTargetListIndex = 0
                                carouselListState.scrollToItem(0)
                            } else {
                                // moves the first-item requester onto the first result for D-pad Down
                                gridFocusTargetListIndex = 0
                                listState.scrollToItem(0)
                            }
                        },
                        onSearchQuery = onSearchQuery,
                        onDismiss = { onIsSearching(false) },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth(),
                        onNavigateDown = {
                            if (isListFocusable()) searchFocusScope.launch { focusFirstSearchResult() }
                        },
                    )
                } else {
                    // Tab bar when not searching
                    LibraryTabBar(
                        currentTab = state.currentTab,
                        tabs = state.visibleLibraryTabs,
                        tabCounts = libraryTabCounts(state),
                        onTabSelected = onTabChanged,
                        onOptionsClick = { onOptionsPanelToggle(true) },
                        onSearchClick = { onIsSearching(true) },
                        onAddGameClick = onAddCustomGameClick,
                        onMenuClick = { isSystemMenuOpen = true },
                        onNavigateDownToGrid = {
                            if (isListFocusable()) {
                                requestContentFocusOrDefer()
                            }
                        },
                        onPreviousTab = onPreviousTab,
                        onNextTab = onNextTab,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .onFocusChanged { focusState ->
                                tabBarHasFocus = focusState.hasFocus
                                // Cancel any deferred grid-focus so the retry loop can't pull focus
                                // back off a tab-bar button the user just landed on.
                                if (focusState.hasFocus) {
                                    pendingGridFocusRequest = false
                                    pendingCarouselFocusRequest = false
                                }
                            },
                    )
                }
            }
        } else {
            LibraryDetailPane(
                libraryItem = selectedLibraryItem,
                onBack = {
                    selectedAppId = null
                    selectedLibraryItem = null
                },
                onClickPlay = {
                    selectedLibraryItem?.let { libraryItem ->
                        onClickPlay(libraryItem.appId, it)
                    }
                },
                onTestGraphics = {
                    selectedLibraryItem?.let { libraryItem ->
                        onTestGraphics(libraryItem.appId)
                    }
                },
                onPlayWithDiagnostics = {
                    selectedLibraryItem?.let { libraryItem ->
                        onPlayWithDiagnostics(libraryItem.appId)
                    }
                },
                onAiDebugRun = {
                    selectedLibraryItem?.let { libraryItem ->
                        onAiDebugRun(libraryItem.appId)
                    }
                },
            )
        }

        // Bottom action bar
        if (selectedAppId == null && !state.isOptionsPanelOpen && !isSystemMenuOpen) {
            val libraryActions = libraryGamepadActions(
                searching = state.isSearching,
                favorites = favorites,
                focusedItem = focusedLibraryItem(),
                onIsSearching = onIsSearching,
                onSearchQuery = onSearchQuery,
                onOptionsPanelToggle = onOptionsPanelToggle,
                onOpenSystemMenu = { isSystemMenuOpen = true },
                onToggleFavorite = { toggleFocusedFavorite() },
            )

            GamepadActionBar(
                actions = libraryActions,
                modifier = Modifier.align(Alignment.BottomCenter),
                visible = true,
            )
        }

        // Options panel (SELECT) - renders on top of everything
        if (selectedAppId == null) {
            LibraryOptionsPanel(
                isOpen = state.isOptionsPanelOpen,
                onDismiss = { onOptionsPanelToggle(false) },
                selectedFilters = state.appInfoSortType,
                onFilterChanged = onFilterChanged,
                currentSortOption = state.currentSortOption,
                onSortOptionChanged = onSortOptionChanged,
                currentView = currentPaneType,
                onViewChanged = { newPaneType ->
                    if (themed) {
                        PrefManager.themedLibraryLayout = newPaneType
                        themedPaneType = newPaneType
                    } else {
                        PrefManager.libraryLayout = newPaneType
                        savedPaneType = newPaneType
                    }
                },
                steamCollections = state.steamCollections,
                selectedSteamCollectionIds = state.selectedSteamCollectionIds,
                steamCollectionCounts = state.steamCollectionCounts,
                skippedDynamicCollections = state.skippedDynamicCollections,
                isSteamConnected = isSteamConnected,
                hasSteamCredentials = SteamUtils.hasStoredCredentials(),
                isOffline = isOffline,
                onSteamCollectionToggle = onSteamCollectionToggle,
                onClearSteamCollections = onClearSteamCollections,
                curatedLists = state.curatedLists,
                selectedCuratedListIds = state.selectedCuratedListIds,
                curatedListCounts = state.curatedListCounts,
                onCuratedListToggle = onCuratedListToggle,
                onClearCuratedLists = onClearCuratedLists,
            )

            // System menu (START) - renders on top of everything
            val context = LocalContext.current
            val gogLoggedIn = app.gamenative.service.gog.GOGAuthManager.hasStoredCredentials(context)
            val epicLoggedIn = app.gamenative.service.epic.EpicAuthManager.hasStoredCredentials(context)
            val amazonLoggedIn = app.gamenative.service.amazon.AmazonAuthManager.hasStoredCredentials(context)

            SystemMenu(
                isOpen = isSystemMenuOpen,
                onDismiss = { isSystemMenuOpen = false },
                onNavigateRoute = onNavigateRoute,
                onDownloadsClick = onDownloadsClick,
                onLogout = onLogout,
                onGoOnline = onGoOnline,
                isOffline = isOffline,
                gogLoggedIn = gogLoggedIn,
                epicLoggedIn = epicLoggedIn,
                amazonLoggedIn = amazonLoggedIn,
                onGogLoginClick = {
                    gogOAuthLauncher.launch(Intent(context, GOGOAuthActivity::class.java))
                },
                onGogLogoutClick = {
                    PlatformAuthUiHelpers.logoutGog(
                        context = context,
                        scope = lifecycleScope,
                        callbacks = PlatformLogoutCallbacks(),
                    )
                },
                onEpicLoginClick = {
                    epicOAuthLauncher.launch(Intent(context, EpicOAuthActivity::class.java))
                },
                onEpicLogoutClick = {
                    PlatformAuthUiHelpers.logoutEpic(
                        context = context,
                        scope = lifecycleScope,
                        callbacks = PlatformLogoutCallbacks(),
                    )
                },
                onAmazonLoginClick = {
                    amazonOAuthLauncher.launch(Intent(context, AmazonOAuthActivity::class.java))
                },
                onAmazonLogoutClick = {
                    PlatformAuthUiHelpers.logoutAmazon(
                        context = context,
                        scope = lifecycleScope,
                        callbacks = PlatformLogoutCallbacks(),
                    )
                },
            )

        }

        // Pre-import dialog (modern add path)
        if (showModernImportDialog) {
            ThemedAlertDialog(
                onDismissRequest = { showModernImportDialog = false },
                title = { Text(stringResource(R.string.add_custom_game_dialog_title)) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(stringResource(R.string.custom_game_import_dialog_message))
                        Spacer(modifier = Modifier.height(8.dp))
                        FocusCheckboxRow(
                            checked = importRemoveOriginal,
                            onCheckedChange = { importRemoveOriginal = it },
                        ) {
                            Text(stringResource(R.string.custom_game_import_remove_original))
                        }
                    }
                },
                confirmButton = {
                    RingTextButton(
                        onClick = {
                            showModernImportDialog = false
                            importLauncher.launch(null)
                        },
                    ) {
                        Text(stringResource(R.string.continue_action))
                    }
                },
                dismissButton = {
                    RingTextButton(onClick = { showModernImportDialog = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
                containerColor = PluviaTheme.dialogContainerColor,
                titleContentColor = PluviaTheme.dialogTitleColor,
                textContentColor = PluviaTheme.dialogTextColor,
            )
        }

        // Import progress dialog (modern add path)
        if (importState.isImporting) {
            ThemedAlertDialog(
                onDismissRequest = { },
                title = { Text(stringResource(R.string.custom_game_importing)) },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = PluviaTheme.progressColor)
                        Spacer(modifier = Modifier.width(16.dp))
                        Column {
                            val mb = (importState.progress?.copiedBytes ?: 0L) / 1_000_000L
                            Text("$mb MB")
                            importState.progress?.currentFile?.let {
                                Text(text = it, maxLines = 1)
                            }
                        }
                    }
                },
                confirmButton = { },
                containerColor = PluviaTheme.dialogContainerColor,
                titleContentColor = PluviaTheme.dialogTitleColor,
                textContentColor = PluviaTheme.dialogTextColor,
            )
        }

        // Add custom game dialog
        if (showAddCustomGameDialog) {
            ThemedAlertDialog(
                onDismissRequest = { showAddCustomGameDialog = false },
                title = { Text(stringResource(R.string.add_custom_game_dialog_title)) },
                text = {
                    Column {
                        Text(
                            text = stringResource(R.string.add_custom_game_dialog_message),
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        FocusCheckboxRow(
                            checked = dontShowAgain,
                            onCheckedChange = { dontShowAgain = it },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.add_custom_game_dont_show_again),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                },
                confirmButton = {
                    RingTextButton(
                        onClick = {
                            if (dontShowAgain) {
                                PrefManager.showAddCustomGameDialog = false
                            }
                            showAddCustomGameDialog = false
                            folderPicker.launchPicker()
                        },
                    ) {
                        Text(stringResource(android.R.string.ok))
                    }
                },
                dismissButton = {
                    RingTextButton(
                        onClick = { showAddCustomGameDialog = false },
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
                containerColor = PluviaTheme.dialogContainerColor,
                titleContentColor = PluviaTheme.dialogTitleColor,
                textContentColor = PluviaTheme.dialogTextColor,
            )
        }
    }
}

private fun sourceSplashAction(
    tab: LibraryTab,
    context: Context,
    onGoOnline: () -> Unit,
    onAddCustomGameClick: () -> Unit,
    launchGogOAuth: () -> Unit,
    launchEpicOAuth: () -> Unit,
    launchAmazonOAuth: () -> Unit,
): Triple<Int, Int?, () -> Unit> = when (tab) {
    LibraryTab.STEAM -> Triple(R.string.library_source_not_logged_in_steam, R.string.steam_sign_in, onGoOnline)
    LibraryTab.GOG -> Triple(R.string.library_source_not_logged_in_gog, R.string.gog_settings_login_title, launchGogOAuth)
    LibraryTab.EPIC -> Triple(R.string.library_source_not_logged_in_epic, R.string.epic_settings_login_title, launchEpicOAuth)
    LibraryTab.AMAZON -> Triple(R.string.library_source_not_logged_in_amazon, R.string.amazon_settings_login_title, launchAmazonOAuth)
    LibraryTab.LOCAL -> Triple(R.string.library_source_no_custom_games, R.string.add_custom_game_dialog_title, onAddCustomGameClick)
    else -> {
        val store = checkNotNull(tab.store) { "showEmptyStateSplash is true only for sign-in tabs" }
        if (StoreGames.availability(context, store) == StoreGames.Availability.UNAVAILABLE) {
            Triple(R.string.store_unavailable, null, {})
        } else {
            Triple(R.string.store_library_signed_out, R.string.store_sign_in, { StoreGames.startSignIn(context, store) })
        }
    }
}

private fun libraryTabCounts(state: LibraryState): Map<LibraryTab, Int> =
    mapOf(
        LibraryTab.ALL to state.allCount,
        LibraryTab.FAVORITES to state.favoritesCount,
        LibraryTab.STEAM to state.steamCount,
        LibraryTab.GOG to state.gogCount,
        LibraryTab.EPIC to state.epicCount,
        LibraryTab.AMAZON to state.amazonCount,
        LibraryTab.LOCAL to state.localCount,
    ) + LibraryTab.entries.mapNotNull { tab -> tab.store?.let { tab to (state.storeCounts[it] ?: 0) } }

private fun libraryGamepadActions(
    searching: Boolean,
    favorites: Set<String>,
    focusedItem: LibraryItem?,
    onIsSearching: (Boolean) -> Unit,
    onSearchQuery: (String) -> Unit,
    onOptionsPanelToggle: (Boolean) -> Unit,
    onOpenSystemMenu: () -> Unit,
    onToggleFavorite: () -> Unit,
): List<GamepadAction> = if (searching) {
    listOf(
        LibraryActions.select,
        GamepadAction(
            button = GamepadButton.B,
            labelResId = R.string.back,
            onClick = {
                onIsSearching(false)
                onSearchQuery("")
            },
        ),
    )
} else {
    listOf(
        LibraryActions.select,
        GamepadAction(
            button = GamepadButton.SELECT,
            labelResId = R.string.options,
            onClick = { onOptionsPanelToggle(true) },
        ),
        GamepadAction(
            button = GamepadButton.START,
            labelResId = R.string.action_system,
            onClick = onOpenSystemMenu,
        ),
        GamepadAction(
            button = GamepadButton.B,
            labelResId = R.string.menu,
            onClick = onOpenSystemMenu,
        ),
        GamepadAction(
            button = GamepadButton.Y,
            labelResId = R.string.search,
            onClick = { onIsSearching(true) },
        ),
    ) + listOfNotNull(
        focusedItem?.let { item ->
            GamepadAction(
                button = GamepadButton.X,
                labelResId = if (item.appId in favorites) {
                    R.string.option_remove_from_favorites
                } else {
                    R.string.option_add_to_favorites
                },
                onClick = onToggleFavorite,
            )
        },
    )
}


/** A checkbox and its label as one D-pad stop: the whole row toggles and rings. */
@Composable
private fun FocusCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = PluviaTheme.shape(8.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .ringToggleable(value = checked, role = Role.Checkbox, shape = shape, onValueChange = onCheckedChange)
            // the bare checkbox drops its 48dp touch size, so the row keeps it
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        content()
    }
}

/***********
 * PREVIEW *
 ***********/

@OptIn(ExperimentalMaterial3Api::class)
@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
    device = "spec:width=1080px,height=1920px,dpi=440,orientation=landscape",
)
@Preview(
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
    device = "id:pixel_tablet",
)
@Composable
private fun Preview_LibraryScreenContent() {
    val sheetState = rememberModalBottomSheetState()
    val context = LocalContext.current
    PrefManager.init(context)
    var state by remember {
        mutableStateOf(
            LibraryState(
                appInfoList = List(15) { idx ->
                    val item = fakeAppInfo(idx)
                    LibraryItem(
                        index = idx,
                        appId = "${GameSource.STEAM.name}_${item.id}",
                        name = item.name,
                        iconHash = item.iconHash,
                    )
                },
                // Add compatibility map for preview
                compatibilityMap = mapOf(
                    "Game 0" to GameCompatibilityStatus.COMPATIBLE,
                    "Game 1" to GameCompatibilityStatus.GPU_COMPATIBLE,
                    "Game 2" to GameCompatibilityStatus.NOT_COMPATIBLE,
                    "Game 3" to GameCompatibilityStatus.UNKNOWN,
                ),
            ),
        )
    }
    PluviaTheme {
        LibraryScreenContent(
            listState = rememberLazyGridState(),
            state = state,
            sheetState = sheetState,
            onIsSearching = {},
            onSearchQuery = {},
            onFilterChanged = { },
            onPageChange = { },
            onModalBottomSheet = {
                val currentState = state.modalBottomSheet
                println("State: $currentState")
                state = state.copy(modalBottomSheet = !currentState)
            },
            onClickPlay = { _, _ -> },
            onTestGraphics = { },
            onPlayWithDiagnostics = { },
            onAiDebugRun = { },
            onRefresh = { },
            onNavigateRoute = {},
            onLogout = {},
            onGoOnline = {},
            onSourceToggle = {},
            onAddCustomGameFolder = {},
            onSortOptionChanged = {},
            onSteamCollectionToggle = {},
            onClearSteamCollections = {},
            onCuratedListToggle = {},
            onClearCuratedLists = {},
            onOptionsPanelToggle = { isOpen ->
                state = state.copy(isOptionsPanelOpen = isOpen)
            },
            onTabChanged = { tab ->
                state = state.copy(currentTab = tab)
            },
            onPreviousTab = {},
            onNextTab = {},
        )
    }
}

/** A theme's library layout; its "grid" is Steam's library grid of portrait covers. */
private fun String?.toThemePaneType(): PaneType? = when (this?.lowercase()) {
    "grid" -> PaneType.GRID_CAPSULE
    "list" -> PaneType.LIST
    "carousel" -> PaneType.CAROUSEL
    "row" -> PaneType.ROW
    else -> null
}
