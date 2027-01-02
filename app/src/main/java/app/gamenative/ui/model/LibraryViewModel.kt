package app.gamenative.ui.model

import app.gamenative.service.store.StoreAdapters
import app.gamenative.service.store.StoreGames
import app.gamenative.db.dao.StoreGameDao
import app.gamenative.data.libraryAppId
import app.gamenative.data.gameSource
import app.gamenative.data.StoreGame
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.gamenative.BuildConfig
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.data.FavoritesManager
import app.gamenative.data.FavoritesUtils
import app.gamenative.data.CommunityCompatibilityClassifier
import app.gamenative.data.CommunityCompatibilitySummary
import app.gamenative.data.GameCompatibilityStatus
import app.gamenative.data.GameSource
import app.gamenative.data.HiddenGameFilter
import app.gamenative.data.LibraryItem
import app.gamenative.data.gog.GogRecommendationsRepository
import app.gamenative.data.gog.GogSeedCollector
import app.gamenative.service.gog.GOGAuthManager
import app.gamenative.data.LibraryPlayHistory
import app.gamenative.data.SteamApp
import app.gamenative.data.SteamCollection
import app.gamenative.data.SteamCollectionRepository
import app.gamenative.events.AndroidEvent
import app.gamenative.data.GOGGame
import app.gamenative.data.EpicGame
import app.gamenative.data.AmazonGame
import app.gamenative.db.dao.LibraryPlayHistoryDao
import app.gamenative.db.dao.SteamAppDao
import app.gamenative.db.dao.GOGGameDao
import app.gamenative.db.dao.EpicGameDao
import app.gamenative.db.dao.AmazonGameDao
import app.gamenative.service.DownloadService
import app.gamenative.service.SteamService
import app.gamenative.service.amazon.AmazonArtwork
import app.gamenative.service.amazon.AmazonService
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.steam.SteamCollectionFilter
import app.gamenative.steam.curated.CuratedListDescriptor
import app.gamenative.steam.curated.CuratedListRepository
import app.gamenative.ui.data.LibraryState
import app.gamenative.ui.data.LibraryCounts
import app.gamenative.ui.data.statsFor
import app.gamenative.ui.enums.AppFilter
import app.gamenative.ui.enums.LibraryTab
import app.gamenative.ui.enums.LibraryTab.Companion.next
import app.gamenative.ui.enums.LibraryTab.Companion.previous
import app.gamenative.ui.enums.SortOption
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.CustomGameImporter
import app.gamenative.utils.CustomGameScanner
import app.gamenative.data.RecommendationRepository
import app.gamenative.data.RecommendedGame
import app.gamenative.utils.DeviceGameStatsCache
import app.gamenative.utils.GpuGameStatsCache
import app.gamenative.utils.GameCompatibilityCache
import app.gamenative.utils.GameCompatibilityService
import app.gamenative.utils.HardwareUtils
import app.gamenative.utils.unaccent
import com.winlator.core.GPUInformation
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.EnumSet
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicLong

private const val PLAYABLE_FPS_THRESHOLD = 30
private const val PROVEN_RUNS_THRESHOLD = 5

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val libraryPlayHistoryDao: LibraryPlayHistoryDao,
    private val steamAppDao: SteamAppDao,
    private val gogGameDao: GOGGameDao,
    private val epicGameDao: EpicGameDao,
    private val amazonGameDao: AmazonGameDao,
    private val storeGameDao: StoreGameDao,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(LibraryState(isLoading = true))
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    // Keep the library scroll state. This will last longer as the VM will stay alive.
    var listState: LazyGridState by mutableStateOf(LazyGridState(0, 0))

    private val onInstallStatusChanged: (AndroidEvent.LibraryInstallStatusChanged) -> Unit = {
        onFilterApps(paginationCurrentPage)
    }

    private val onAllowedAppsLoaded: (AndroidEvent.AllowedAppsLoaded) -> Unit = {
        onFilterApps(paginationCurrentPage)
    }

    private val onPreferredCopyChanged: (AndroidEvent.PreferredCopyChanged) -> Unit = { event ->
        viewModelScope.launch(Dispatchers.IO) {
            val updated = steamAppDao.findApp(event.appId) ?: return@launch
            if (appList.any { it.id == updated.id }) {
                appList = appList.map { if (it.id == updated.id) updated else it }
                onFilterApps(paginationCurrentPage)
            }
        }
    }

    private val onCustomGameImagesFetched: (AndroidEvent.CustomGameImagesFetched) -> Unit = {
        // Increment refresh counter and refresh the library list to pick up newly fetched images
        _state.update { it.copy(imageRefreshCounter = it.imageRefreshCounter + 1) }
        onFilterApps(paginationCurrentPage)
    }

    private val onRecommendationToggleChanged: (AndroidEvent.RecommendationToggleChanged) -> Unit = {
        // Consent granted from the frosted teaser: show a loading spinner on the card
        // until the refresh below swaps in the personalized pick.
        if (cachedRecTeaser && PrefManager.recDisclosureShown) {
            cachedRecLoading = true
            onFilterApps(paginationCurrentPage)
        }
        refreshRecommendationHero()
    }

    private val onHiddenGamesSettingChanged: (AndroidEvent.HiddenGamesSettingChanged) -> Unit = { event ->
        // Use the value from the event rather than re-reading PrefManager: its DataStore write is
        // asynchronous, so reading it here can race and re-filter with the old value.
        showHiddenGamesByDefault = event.showHiddenGamesByDefault
        onFilterApps(paginationCurrentPage)
    }

    private val onLibraryTabsChanged: (AndroidEvent.LibraryTabsChanged) -> Unit = { event ->
        updateVisibleLibraryTabs(event.visibleTabs)
    }

    // How many items loaded on one page of results
    @Volatile private var paginationCurrentPage: Int = 0
    @Volatile private var lastPageInCurrentFilter: Int = 0

    // App ids across every source the Favorites tab shows, cached from the last filter pass so a
    // favorite toggle can update the badge count without rebuilding the whole library list when
    // the user isn't on the Favorites tab.
    @Volatile private var favoriteEligibleAppIds: Set<String> = emptySet()

    // Complete and unfiltered app list
    private var appList: List<SteamApp> = emptyList()
    private var gogGameList: List<GOGGame> = emptyList()
    private var epicGameList: List<EpicGame> = emptyList()
    private var amazonGameList: List<AmazonGame> = emptyList()
    private var storeGameList: List<StoreGame> = emptyList()
    private var playHistoryByAppId: Map<String, Long> = emptyMap()

    @Volatile private var steamCollections: List<SteamCollection>? = null

    // Mirrors PrefManager.showHiddenGamesByDefault without the async DataStore write race.
    @Volatile private var showHiddenGamesByDefault: Boolean = PrefManager.showHiddenGamesByDefault

    @Volatile private var curatedLists: List<SteamCollection>? = null
    private val curatedSelectionLock = Any()

    // Track if this is the first load to apply minimum load time
    private var isFirstLoad = true

    // Cached recommendation (fetched once at startup)
    @Volatile private var cachedRecommendation: RecommendedGame? = null
    @Volatile private var cachedFeatured: app.gamenative.data.FeaturedItem? = null
    @Volatile private var cachedRecTeaser: Boolean = false
    @Volatile private var cachedRecLoading: Boolean = false

    // True once this session's hero fetch resolved; until then the slot as last shown stands in.
    @Volatile private var heroResolved: Boolean = false
    @Volatile private var lastHeroSlot: app.gamenative.data.LibraryHeroSlot? = null
    @Volatile private var lastHeroSlotRead: Boolean = false

    // The first list waits for every local source's first read (or a short timeout) so it is
    // published whole instead of growing and reordering source by source.
    private val initialSourcesPending = java.util.Collections.synchronizedSet(
        mutableSetOf("steam", "playHistory", "gog", "epic", "amazon", "store"),
    )
    @Volatile private var initialSourcesReady: Boolean = false

    private fun onInitialSourceLoaded(source: String) {
        if (initialSourcesReady) return
        val nowReady = synchronized(initialSourcesPending) {
            initialSourcesPending.remove(source) && initialSourcesPending.isEmpty()
        }
        if (nowReady) {
            initialSourcesReady = true
            onFilterApps(paginationCurrentPage)
        }
    }

    // Track debounce job for search
    private var searchDebounceJob: Job? = null
    private val SEARCH_DEBOUNCE_MS = 500L // 500ms debounce
    private var filterJob: Job? = null
    private val filterGeneration = AtomicLong(0L)

    private class FilterResult(val generation: Long, val items: List<LibraryItem>, val hero: LibraryItem?)
    @Volatile private var lastFilterResult: FilterResult? = null
    @Volatile private var requestedPage: Int = 0
    private val pageLock = Any()

    // Cache GPU name to avoid repeated calls
    private val gpuName: String by lazy {
        try {
            val gpu = GPUInformation.getRenderer(context)
            if (gpu.isNullOrEmpty()) {
                Timber.tag("LibraryViewModel").w("GPU name is null or empty")
                "Unknown GPU"
            } else {
                Timber.tag("LibraryViewModel").d("Retrieved GPU name: $gpu")
                gpu
            }
        } catch (e: Exception) {
            Timber.tag("LibraryViewModel").e(e, "Failed to get GPU name")
            "Unknown GPU"
        }
    }

    init {
        // A source that never reports must not hold the first list back.
        viewModelScope.launch(Dispatchers.IO) {
            delay(1_500L)
            if (!initialSourcesReady) {
                initialSourcesReady = true
                onFilterApps(paginationCurrentPage)
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            if (gpuName != "Unknown GPU") {
                DeviceGameStatsCache.refreshIfStale(
                    deviceModel = HardwareUtils.getMachineName(),
                    gpuName = gpuName,
                    modernBuild = BuildConfig.MODERN_ANDROID,
                )
                GpuGameStatsCache.refreshIfStale(
                    gpuName = gpuName,
                    modernBuild = BuildConfig.MODERN_ANDROID,
                )
            } else {
                Timber.tag("LibraryViewModel").w("Skipping device/GPU game stats fetch - GPU name is unknown")
            }
            _state.update {
                it.copy(
                    deviceGameStats = DeviceGameStatsCache.getAll(),
                    gpuGameStats = GpuGameStatsCache.getAll(),
                )
            }
            // Re-run filtering/sorting now that stats are available, if anything depends on them.
            if (usesStats(_state.value)) {
                onFilterApps(paginationCurrentPage)
            }
        }

        // Keep the Favorites tab and its badge in sync as the user stars or unstars games. When the
        // user is actually viewing the Favorites tab we rebuild the list so its contents change;
        // otherwise only the badge count can change, so we update that cheaply instead of running a
        // full (and visibly loading) re-filter of the entire library.
        viewModelScope.launch(Dispatchers.IO) {
            FavoritesManager.favorites
                .drop(1)
                .collectLatest { favorites ->
                    if (_state.value.currentTab == LibraryTab.FAVORITES) {
                        onFilterApps(paginationCurrentPage).join()
                    } else {
                        val count = FavoritesUtils.countPresent(favorites, favoriteEligibleAppIds)
                        _state.update { it.copy(favoritesCount = count) }
                    }
                }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        viewModelScope.launch(Dispatchers.IO) {
            // Re-create the underlying DAO Flow whenever the EXPIRED filter is toggled,
            // so apps with Expired or missing licenses are surfaced/hidden accordingly.
            _state
                .map { it.appInfoSortType.contains(AppFilter.EXPIRED) }
                .distinctUntilChanged()
                .flatMapLatest { includeExpired ->
                    steamAppDao.getAllOwnedApps(includeExpired = includeExpired)
                }
                .collect { apps ->
                    Timber.tag("LibraryViewModel").d("Collecting ${apps.size} apps")
                    // Check if the list has actually changed before triggering a re-filter
                    if (appList != apps) {
                        appList = apps
                        onFilterApps(paginationCurrentPage)
                    }
                    onInitialSourceLoaded("steam")
                }
        }

        viewModelScope.launch(Dispatchers.IO) {
            libraryPlayHistoryDao.getAll().collect { entries ->
                val playHistory = entries.associate { it.appId to it.lastPlayed }
                if (playHistoryByAppId != playHistory) {
                    playHistoryByAppId = playHistory
                    onFilterApps(paginationCurrentPage)
                }
                onInitialSourceLoaded("playHistory")
            }
        }

        // Collect GOG games
        viewModelScope.launch(Dispatchers.IO) {
            gogGameDao.getAll().collect { games ->
                Timber.tag("LibraryViewModel").d("Collecting ${games.size} GOG games")
                // Check if the list has actually changed before triggering a re-filter
                if (gogGameList != games) {
                    gogGameList = games
                    onFilterApps(paginationCurrentPage)
                }
                onInitialSourceLoaded("gog")
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            epicGameDao.getAll().collect { games ->
                Timber.tag("LibraryViewModel").d("Collecting ${games.size} Epic games")

                val hasChanges = epicGameList.size != games.size || epicGameList != games
                epicGameList = games

                if (hasChanges) {
                    onFilterApps(paginationCurrentPage)
                }
                onInitialSourceLoaded("epic")
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            amazonGameDao.getAll().collect { games ->
                Timber.tag("LibraryViewModel").d("Collecting ${games.size} Amazon games")
                val hasChanges = amazonGameList.size != games.size || amazonGameList != games
                amazonGameList = games
                if (hasChanges) {
                    onFilterApps(paginationCurrentPage)
                }
                onInitialSourceLoaded("amazon")
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            storeGameDao.observeAll().collect { games ->
                val hasChanges = storeGameList != games
                storeGameList = games
                if (hasChanges) onFilterApps(paginationCurrentPage)
                onInitialSourceLoaded("store")
                loadEmptyStoreTab()
            }
        }

        // Load any cached collections immediately, then observe live updates.
        SteamCollectionRepository.loadFromCache()
        viewModelScope.launch(Dispatchers.IO) {
            SteamCollectionRepository.collections.collect { collections ->
                steamCollections = collections
                // Reconcile the persisted selection against freshly-loaded collections.
                val current = _state.value.selectedSteamCollectionIds
                val recon = SteamCollectionFilter.reconcile(current, collections)
                if (recon.removedAny) {
                    PrefManager.librarySteamCollections = recon.cleaned
                }
                _state.update {
                    it.copy(
                        steamCollections = collections,
                        selectedSteamCollectionIds = recon.cleaned,
                    )
                }
                if (recon.removedAny) {
                    SnackbarManager.show(context.getString(R.string.steam_collections_removed))
                }
                onFilterApps(paginationCurrentPage)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            SteamCollectionRepository.skippedDynamic.collect { skipped ->
                _state.update { it.copy(skippedDynamicCollections = skipped) }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            CuratedListRepository.curatedLists.filterNotNull().collect { raw ->
                val resolved = buildCuratedCollections(raw)
                curatedLists = resolved
                synchronized(curatedSelectionLock) {
                    var cleanedSelection: Set<String>? = null
                    _state.update { currentState ->
                        val recon = SteamCollectionFilter.reconcile(
                            currentState.selectedCuratedListIds,
                            resolved,
                        )
                        cleanedSelection = if (recon.removedAny) recon.cleaned else null
                        currentState.copy(
                            curatedLists = resolved,
                            selectedCuratedListIds = recon.cleaned,
                        )
                    }
                    cleanedSelection?.let { PrefManager.libraryCuratedLists = it }
                }
                onFilterApps(paginationCurrentPage)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            CuratedListRepository.loadFromCache()
            CuratedListRepository.refreshFourThreeIfNeeded()
        }

        PluviaApp.events.on<AndroidEvent.LibraryInstallStatusChanged, Unit>(onInstallStatusChanged)
        PluviaApp.events.on<AndroidEvent.PreferredCopyChanged, Unit>(onPreferredCopyChanged)
        PluviaApp.events.on<AndroidEvent.CustomGameImagesFetched, Unit>(onCustomGameImagesFetched)
        PluviaApp.events.on<AndroidEvent.RecommendationToggleChanged, Unit>(onRecommendationToggleChanged)
        PluviaApp.events.on<AndroidEvent.HiddenGamesSettingChanged, Unit>(onHiddenGamesSettingChanged)
        PluviaApp.events.on<AndroidEvent.LibraryTabsChanged, Unit>(onLibraryTabsChanged)
        PluviaApp.events.on<AndroidEvent.AllowedAppsLoaded, Unit>(onAllowedAppsLoaded)

        refreshRecommendationHero()
    }

    private fun buildCuratedCollections(raw: Map<String, Set<Int>>): List<SteamCollection> {
        return CuratedListDescriptor.entries.mapNotNull { descriptor ->
            val appIds = raw[descriptor.id] ?: return@mapNotNull null
            SteamCollection(
                id = descriptor.id,
                name = context.getString(descriptor.nameRes),
                appIds = appIds,
            )
        }
    }

    private fun isTeaserDayNow(hasFeatured: Boolean, daySeed: Long): Boolean = LibraryLoadPolicy.isTeaserDay(
        hasFeatured = hasFeatured,
        showRecommendations = PrefManager.showRecommendations,
        disclosureShown = PrefManager.recDisclosureShown,
        dismissedDay = PrefManager.recTeaserDismissedDay,
        daySeed = daySeed,
    )

    private fun refreshRecommendationHero() {
        viewModelScope.launch(Dispatchers.IO) {
            val hero = RecommendationRepository.getHero(context)
            val daySeed = System.currentTimeMillis() / (24L * 60 * 60 * 1000)
            cachedFeatured = hero.featured
            val personalized = PrefManager.showRecommendations && PrefManager.recDisclosureShown
            val recommendation = when {
                personalized -> runCatching {
                    val owned = GogSeedCollector.collect(
                        context,
                        libraryPlayHistoryDao,
                        gogGameDao,
                        epicGameDao,
                        amazonGameDao,
                    )
                    val userId = GOGAuthManager.getStoredCredentials(context).getOrNull()?.userId
                    RecommendationRepository.setRecommendationPool(
                        GogRecommendationsRepository.getRecommendations(context, owned, userId, daySeed),
                    )
                    GogRecommendationsRepository.getDailyHero(context, owned, userId, daySeed)
                }.getOrNull() ?: hero.recommendation
                else -> hero.recommendation
            }
            if (!personalized) RecommendationRepository.setRecommendationPool(emptyList())
            RecommendationRepository.setCurrentHeroRecommendation(recommendation)
            // A live featured takes the slot (still gated by the showRecommendations
            // toggle at display time), regardless of GOG consent.
            cachedRecommendation = if (hero.featured != null) null else recommendation
            // Frosted teaser: pre-consent only, never over a featured slot. Shows every day
            // until the first "Not now", then one day in three. A frosted day stays frosted
            // all day, dismissed or not.
            cachedRecTeaser = isTeaserDayNow(hasFeatured = hero.featured != null, daySeed = daySeed)
            cachedRecLoading = false
            heroResolved = true
            RecommendationRepository.saveLastHeroSlot(context, hero.featured, cachedRecommendation)
            onFilterApps(paginationCurrentPage)
        }
    }

    override fun onCleared() {
        searchDebounceJob?.cancel()
        PluviaApp.events.off<AndroidEvent.LibraryInstallStatusChanged, Unit>(onInstallStatusChanged)
        PluviaApp.events.off<AndroidEvent.PreferredCopyChanged, Unit>(onPreferredCopyChanged)
        PluviaApp.events.off<AndroidEvent.CustomGameImagesFetched, Unit>(onCustomGameImagesFetched)
        PluviaApp.events.off<AndroidEvent.RecommendationToggleChanged, Unit>(onRecommendationToggleChanged)
        PluviaApp.events.off<AndroidEvent.HiddenGamesSettingChanged, Unit>(onHiddenGamesSettingChanged)
        PluviaApp.events.off<AndroidEvent.LibraryTabsChanged, Unit>(onLibraryTabsChanged)
        PluviaApp.events.off<AndroidEvent.AllowedAppsLoaded, Unit>(onAllowedAppsLoaded)
        super.onCleared()
    }

    fun onModalBottomSheet(value: Boolean) {
        _state.update { it.copy(modalBottomSheet = value) }
    }

    fun onIsSearching(value: Boolean) {
        _state.update { it.copy(isSearching = value) }
        if (!value) {
            onSearchQuery("")
        }
    }

    fun onSourceToggle(source: GameSource) {
        val current = _state.value
        when (source) {
            GameSource.STEAM -> {
                val newValue = !current.showSteamInLibrary
                PrefManager.showSteamInLibrary = newValue
                _state.update { it.copy(showSteamInLibrary = newValue) }
            }

            GameSource.CUSTOM_GAME -> {
                val newValue = !current.showCustomGamesInLibrary
                PrefManager.showCustomGamesInLibrary = newValue
                _state.update { it.copy(showCustomGamesInLibrary = newValue) }
            }
            GameSource.GOG -> {
                val newValue = !current.showGOGInLibrary
                PrefManager.showGOGInLibrary = newValue
                _state.update { it.copy(showGOGInLibrary = newValue) }
            }
            GameSource.EPIC -> {
                val newValue = !current.showEpicInLibrary
                PrefManager.showEpicInLibrary = newValue
                _state.update { it.copy(showEpicInLibrary = newValue) }
            }
            GameSource.AMAZON -> {
                val newValue = !current.showAmazonInLibrary
                PrefManager.showAmazonInLibrary = newValue
                _state.update { it.copy(showAmazonInLibrary = newValue) }
            }
            else -> if (StoreGames.isStore(source)) {
                val show = source in current.storesHiddenInLibrary
                PrefManager.setShowStoreInLibrary(source, show)
                _state.update { it.copy(storesHiddenInLibrary = if (show) it.storesHiddenInLibrary - source else it.storesHiddenInLibrary + source) }
            }
        }
        onFilterApps(paginationCurrentPage)
    }

    /** Whether the library is shown as the Shelf, which keeps a sort of its own. */
    private var shelfLayoutShown = false

    fun onSortOptionChanged(sortOption: SortOption) {
        if (shelfLayoutShown) {
            PrefManager.shelfLibrarySortOption = sortOption
        } else {
            PrefManager.librarySortOption = sortOption
        }
        _state.update { it.copy(currentSortOption = sortOption) }
        onFilterApps()
    }

    fun onShelfLayoutShown(shown: Boolean) {
        if (shown == shelfLayoutShown) return
        shelfLayoutShown = shown
        val sort = LibrarySortUtils.effectiveSortOption(
            shelf = shown,
            userSort = PrefManager.librarySortOption,
            shelfSort = if (shown) PrefManager.shelfLibrarySortOption else null,
        )
        if (sort == _state.value.currentSortOption) return
        _state.update { it.copy(currentSortOption = sort) }
        onFilterApps()
    }

    fun onOptionsPanelToggle(isOpen: Boolean) {
        _state.update { it.copy(isOptionsPanelOpen = isOpen) }
    }

    fun onTabChanged(tab: LibraryTab) {
        if (tab !in _state.value.visibleLibraryTabs) return
        _state.update { it.copy(currentTab = tab) }
        onFilterApps(0) // Reset to first page and refresh
        loadEmptyStoreTab()
    }

    private val storeLibrariesRequested = java.util.Collections.synchronizedSet(mutableSetOf<GameSource>())

    /**
     * An account signed in before its store had a library (or on another screen) has no rows, and an
     * empty tab cannot be pulled to refresh; opening the tab loads that store's library once per run.
     */
    private fun loadEmptyStoreTab() {
        val store = _state.value.currentTab.store ?: return
        if (storeGameList.any { it.source == store.name } || !StoreGames.isSignedIn(context, store)) return
        if (!storeLibrariesRequested.add(store)) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isRefreshing = true) }
            try {
                StoreGames.refreshLibrary(context, store)
            } finally {
                _state.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun onNextTab() {
        _state.update { currentState ->
            val nextTab = currentState.currentTab.next(currentState.visibleLibraryTabs)
            Timber.tag("LibraryViewModel").d("Tab next via bumper: ${currentState.currentTab} -> $nextTab")
            currentState.copy(currentTab = nextTab)
        }
        onFilterApps(0)
        loadEmptyStoreTab()
    }

    fun onPreviousTab() {
        _state.update { currentState ->
            val previousTab = currentState.currentTab.previous(currentState.visibleLibraryTabs)
            Timber.tag("LibraryViewModel").d("Tab previous via bumper: ${currentState.currentTab} -> $previousTab")
            currentState.copy(currentTab = previousTab)
        }
        onFilterApps(0)
        loadEmptyStoreTab()
    }

    private fun updateVisibleLibraryTabs(visibleTabs: List<LibraryTab>) {
        var tabChanged = false
        _state.update { currentState ->
            val currentTab = if (currentState.currentTab in visibleTabs) {
                currentState.currentTab
            } else {
                tabChanged = true
                LibraryTab.ALL
            }
            currentState.copy(
                currentTab = currentTab,
                visibleLibraryTabs = visibleTabs,
            )
        }
        if (tabChanged) onFilterApps(0)
    }

    fun onSearchQuery(value: String) {
        // Update UI immediately for responsive typing
        _state.update { it.copy(searchQuery = value) }

        // Cancel previous debounce job
        searchDebounceJob?.cancel()

        // Start new debounce job
        searchDebounceJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            // Only trigger filter after user stops typing
            onFilterApps()
        }
    }

    // TODO: include other sort types
    fun onFilterChanged(value: AppFilter) {
        _state.update { currentState ->
            val updatedFilter = EnumSet.copyOf(currentState.appInfoSortType)

            if (updatedFilter.contains(value)) {
                updatedFilter.remove(value)
            } else {
                updatedFilter.add(value)
            }

            PrefManager.libraryFilter = updatedFilter

            currentState.copy(appInfoSortType = updatedFilter)
        }

        onFilterApps()
    }

    fun onSteamCollectionToggle(id: String) {
        _state.update { currentState ->
            val updated = currentState.selectedSteamCollectionIds.toMutableSet()
            if (!updated.add(id)) updated.remove(id)
            PrefManager.librarySteamCollections = updated
            currentState.copy(selectedSteamCollectionIds = updated)
        }
        onFilterApps()
    }

    fun onClearSteamCollections() {
        _state.update { currentState ->
            PrefManager.librarySteamCollections = emptySet()
            currentState.copy(selectedSteamCollectionIds = emptySet())
        }
        onFilterApps()
    }

    fun onCuratedListToggle(id: String) {
        synchronized(curatedSelectionLock) {
            var updatedSelection: Set<String> = emptySet()
            _state.update { currentState ->
                val updated = currentState.selectedCuratedListIds.toMutableSet()
                if (!updated.add(id)) updated.remove(id)
                updatedSelection = updated
                currentState.copy(selectedCuratedListIds = updated)
            }
            PrefManager.libraryCuratedLists = updatedSelection
        }
        onFilterApps()
    }

    fun onClearCuratedLists() {
        synchronized(curatedSelectionLock) {
            PrefManager.libraryCuratedLists = emptySet()
            _state.update { currentState ->
                currentState.copy(selectedCuratedListIds = emptySet())
            }
        }
        onFilterApps()
    }

    fun onPageChange(pageIncrement: Int) {
        // Amount to change by
        var toPage = max(0, paginationCurrentPage + pageIncrement)
        toPage = min(toPage, lastPageInCurrentFilter)
        synchronized(pageLock) {
            val result = lastFilterResult
            if (result != null && result.generation == filterGeneration.get()) {
                showPage(result, toPage)
                return
            }
            if (filterJob?.isActive == true) {
                requestedPage = toPage
                return
            }
        }
        onFilterApps(toPage)
    }

    private fun showPage(result: FilterResult, page: Int) {
        paginationCurrentPage = page
        val pagedList = loadedItems(result.items, result.hero, page)
        fetchCompatibilityForPage(pagedList.map { it.name })
        _state.update { it.copy(appInfoList = pagedList, currentPaginationPage = page + 1) }
    }

    private fun loadedItems(items: List<LibraryItem>, hero: LibraryItem?, page: Int): List<LibraryItem> {
        return LibraryLoadPolicy.loadedItems(items, hero, page, PrefManager.itemsPerPage) { it.copy(index = it.index + 1) }
    }

    fun onRefresh() {
        viewModelScope.launch {
            _state.update { it.copy(isRefreshing = true) }

            // Clear compatibility cache on manual refresh to get fresh data
            GameCompatibilityCache.clear()
            DeviceGameStatsCache.clear()
            GpuGameStatsCache.clear()

            try {
                val newApps = SteamService.refreshOwnedGamesFromServer()
                if (newApps > 0) {
                    Timber.tag("LibraryViewModel").i("Queued $newApps newly owned games for PICS sync")
                } else {
                    Timber.tag("LibraryViewModel").d("No newly owned games discovered during refresh")
                }
                if (app.gamenative.service.gog.GOGService.hasStoredCredentials(context)) {
                    Timber.tag("LibraryViewModel").i("Triggering GOG library refresh")
                    app.gamenative.service.gog.GOGService.triggerLibrarySync(context)
                }
                if (AmazonService.hasStoredCredentials(context)) {
                    Timber.tag("LibraryViewModel").i("Triggering Amazon library refresh")
                    AmazonService.triggerLibrarySync(context)
                }
                StoreGames.refreshSignedIn(context)
            } catch (e: Exception) {
                Timber.tag("LibraryViewModel").e(e, "Failed to refresh owned games from server")
            } finally {
                // Keep the loaded pages so the list refreshes in place without losing scroll.
                onFilterApps(paginationCurrentPage).join()
                // Fetch compatibility for current page after refresh
                val currentPageGames = _state.value.appInfoList.map { it.name }
                if (currentPageGames.isNotEmpty()) {
                    fetchCompatibilityForPage(currentPageGames)
                }
                if (gpuName != "Unknown GPU") {
                    DeviceGameStatsCache.refreshIfStale(
                        deviceModel = HardwareUtils.getMachineName(),
                        gpuName = gpuName,
                        modernBuild = BuildConfig.MODERN_ANDROID,
                    )
                    GpuGameStatsCache.refreshIfStale(
                        gpuName = gpuName,
                        modernBuild = BuildConfig.MODERN_ANDROID,
                    )
                }
                _state.update {
                    it.copy(
                        isRefreshing = false,
                        deviceGameStats = DeviceGameStatsCache.getAll(),
                        gpuGameStats = GpuGameStatsCache.getAll(),
                    )
                }
                if (usesStats(_state.value)) {
                    onFilterApps(paginationCurrentPage)
                }
            }
        }
    }

    data class CustomGameImportState(
        val isImporting: Boolean = false,
        val progress: CustomGameImporter.Progress? = null,
    )

    private val _importState = MutableStateFlow(CustomGameImportState())
    val importState: StateFlow<CustomGameImportState> = _importState.asStateFlow()

    // Runs in viewModelScope so the copy survives configuration changes; a scope tied to the
    // composition would abort a "remove original" import partway through the move
    fun importCustomGame(uri: Uri, removeOriginal: Boolean) {
        if (_importState.value.isImporting) return
        _importState.value = CustomGameImportState(isImporting = true)
        viewModelScope.launch(Dispatchers.IO) {
            var lastShown = 0L
            val result = CustomGameImporter.importFromTreeUri(context, uri, removeOriginal) { progress ->
                if (progress.copiedBytes - lastShown > 8_000_000L) {
                    lastShown = progress.copiedBytes
                    _importState.value = CustomGameImportState(isImporting = true, progress = progress)
                }
            }
            _importState.value = CustomGameImportState()
            result.onSuccess { path ->
                addCustomGameFolder(path)
                SnackbarManager.show(context.getString(R.string.custom_game_import_success))
            }.onFailure {
                SnackbarManager.show(context.getString(R.string.custom_game_import_failed))
            }
        }
    }

    fun addCustomGameFolder(path: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalizedPath = File(path).absolutePath
            val libraryItem = CustomGameScanner.createLibraryItemFromFolder(normalizedPath)
            if (libraryItem == null) {
                Timber.tag("LibraryViewModel").w("Selected folder is not a valid custom game: $normalizedPath")
                // without storage access the access request is already on screen
                if (CustomGameScanner.hasStoragePermission(context, normalizedPath)) {
                    SnackbarManager.show(context.getString(R.string.custom_game_folder_add_failed))
                }
                return@launch
            }

            val manualFolders = PrefManager.customGameManualFolders.toMutableSet()
            if (!manualFolders.contains(normalizedPath)) {
                manualFolders.add(normalizedPath)
                PrefManager.customGameManualFolders = manualFolders
            }

            CustomGameScanner.invalidateCache()
            onFilterApps(paginationCurrentPage)
        }
    }

    /** Whether the current sort or any active filter depends on per-game stats. */
    private fun usesStats(state: LibraryState): Boolean {
        val statSorts = setOf(
            SortOption.FPS_HIGH,
            SortOption.RUNS_HIGH,
            SortOption.REVIEWS_HIGH,
            SortOption.REVIEWS_GPU_HIGH,
        )
        if (state.currentSortOption in statSorts) return true
        return state.appInfoSortType.any {
            it == AppFilter.PLAYABLE || it == AppFilter.FIVE_STAR ||
                it == AppFilter.FIVE_STAR_GPU || it == AppFilter.PROVEN_GPU
        }
    }

    /**
     * Returns true if a game satisfies all active stat filters. Applied per-source (like
     * [GameCompatibilityCache]'s compatible filter) so the per-source tab counts stay accurate.
     * Games with no stats data are hidden whenever a stat filter is active.
     */
    private fun passesStatsFilters(state: LibraryState, source: GameSource, name: String): Boolean {
        val filters = state.appInfoSortType
        val playable = filters.contains(AppFilter.PLAYABLE)
        val fiveStar = filters.contains(AppFilter.FIVE_STAR)
        val fiveStarGpu = filters.contains(AppFilter.FIVE_STAR_GPU)
        val proven = filters.contains(AppFilter.PROVEN_GPU)
        if (!playable && !fiveStar && !fiveStarGpu && !proven) return true

        val stats = state.statsFor(source, name)
        if (playable && (stats?.fps ?: 0) < PLAYABLE_FPS_THRESHOLD) return false
        if (fiveStar && (stats?.reviewsDevice ?: 0) < 1) return false
        if (fiveStarGpu && (stats?.reviewsGpu ?: 0) < 1) return false
        if (proven && (stats?.runsGpu ?: 0) < PROVEN_RUNS_THRESHOLD) return false
        return true
    }

    private fun onFilterApps(paginationPage: Int = 0): Job {
        val generation = filterGeneration.incrementAndGet()
        requestedPage = paginationPage
        Timber.tag("LibraryViewModel").d("onFilterApps - appList.size: ${appList.size}, isFirstLoad: $isFirstLoad")
        filterJob?.cancel()
        val job = viewModelScope.launch(Dispatchers.IO) {
            if (generation != filterGeneration.get()) return@launch
            // Until every local source has been read once, a pass would publish a partial list
            // that then grows and reorders; the pass that completes the set publishes it whole.
            if (!initialSourcesReady) return@launch
            // Loading (skeletons) only while nothing is shown; a refresh keeps the current list
            // on screen and replaces it in place when this pass publishes.
            _state.update { it.copy(isLoading = LibraryLoadPolicy.showLoading(it.appInfoList.size)) }
            if (!lastHeroSlotRead) {
                lastHeroSlot = RecommendationRepository.loadLastHeroSlot(context)
                lastHeroSlotRead = true
            }

            val currentState = _state.value
            val currentFilter = AppFilter.getAppType(currentState.appInfoSortType)

            // Fetch download directory apps once on IO thread and cache as a HashSet for O(1) lookups
            val downloadDirectoryApps = DownloadService.getDownloadDirectoryApps() + SteamService.getImportedAppDirs()
            val downloadDirectorySet = downloadDirectoryApps.toHashSet()

            fun passesCompatibleFilter(gameName: String): Boolean {
                if (!currentState.appInfoSortType.contains(AppFilter.COMPATIBLE)) {
                    return true
                }
                val cached = GameCompatibilityCache.getCached(gameName) ?: return true
                val status = compatibilityStatusFor(cached)
                return status == GameCompatibilityStatus.COMPATIBLE || status == GameCompatibilityStatus.GPU_COMPATIBLE
            }

            val allowedApps = SteamService.parentalControlState.resolveAllowedAppIds { PrefManager.parentalAllowedAppIds }

            val steamOwnerTypeFiltered: List<SteamApp> = appList
                .asSequence()
                .filter { item ->
                    SteamService.familyMembers.ifEmpty {
                        // Handle the case where userSteamId might be null
                        SteamService.userSteamId?.let { steamId ->
                            listOf(steamId.accountID.toInt())
                        } ?: emptyList()
                    }.let { owners ->
                        if (owners.isEmpty()) {
                            true // no owner info ⇒ don't filter the item out
                        } else {
                            owners.any { item.ownerAccountId.contains(it) }
                        }
                    }
                }
                .filter { item ->
                    allowedApps?.contains(item.id) ?: true
                }
                .filter { item ->
                    val inTypeBucket = !item.isVrOnly && currentFilter.any { item.type == it }
                    val inVrBucket = item.isVrGame && currentState.appInfoSortType.contains(AppFilter.VR)
                    inTypeBucket || inVrBucket
                }
                .filter { item ->
                    if (currentState.appInfoSortType.contains(AppFilter.SHARED)) {
                        true
                    } else {
                        item.ownerAccountId.contains(PrefManager.steamUserAccountId) || PrefManager.steamUserAccountId == 0
                    }
                }
                .filter { item ->
                    if (currentState.searchQuery.isNotEmpty()) {
                        matches(item.name, currentState.searchQuery)
                    } else {
                        true
                    }
                }
                .filter { item ->
                    val installedOnly = currentState.currentTab.installedOnly ||
                        currentState.appInfoSortType.contains(AppFilter.INSTALLED)
                    if (installedOnly) {
                        downloadDirectorySet.contains(SteamService.getAppDirName(item))
                    } else {
                        true
                    }
                }
                .toList()

            // Apply the Steam collection filter — union/OR, fail-open (see SteamCollectionFilter).
            // Curated-list selections use the same rules, then passesAll intersects the sections.
            // Resolve the allowed app-id set once for the whole pass instead of per app.
            val allowedSteamAppIds = SteamCollectionFilter.allowedAppIds(
                selectedIds = currentState.selectedSteamCollectionIds,
                collections = steamCollections,
            )
            // Default hidden filtering: hidden Steam games stay out unless the setting is on or the
            // Hidden collection is explicitly selected. Unloaded collections fail open (empty set).
            val hiddenSteamAppIds = steamCollections
                ?.firstOrNull { it.id == SteamCollection.ID_HIDDEN }
                ?.appIds
                ?: emptySet()
            val hiddenCollectionSelected = currentState.selectedSteamCollectionIds.contains(SteamCollection.ID_HIDDEN)

            // Per-collection counts: the Hidden collection keeps its full pre-hidden count (so it
            // stays discoverable), while every other collection counts only visible games so its
            // badge matches what is rendered when selected.
            val preHiddenAppIds = steamOwnerTypeFiltered.map { it.id }
            val visibleAppIds = preHiddenAppIds.filter { appId ->
                HiddenGameFilter.passesSteam(
                    appId = appId,
                    hiddenAppIds = hiddenSteamAppIds,
                    showHiddenByDefault = showHiddenGamesByDefault,
                    hiddenCollectionSelected = hiddenCollectionSelected,
                )
            }
            val steamCollectionCounts: Map<String, Int> = SteamCollectionFilter.visibleCollectionCounts(
                collections = steamCollections,
                visibleAppIds = visibleAppIds,
                preHiddenAppIds = preHiddenAppIds,
            )

            // Curated-list counts use the same visible set as the rendered library. Unlike the
            // built-in Hidden collection, curated lists do not need a full pre-hidden count.
            val curatedListCounts: Map<String, Int> = curatedLists?.associate { collection ->
                collection.id to visibleAppIds.count { it in collection.appIds }
            } ?: emptyMap()

            val allowedCuratedAppIds = SteamCollectionFilter.allowedAppIds(
                selectedIds = currentState.selectedCuratedListIds,
                collections = curatedLists,
            )
            val steamFilteredBeforeCompatibility: List<SteamApp> = steamOwnerTypeFiltered
                .filter { app ->
                    SteamCollectionFilter.passesAll(app.id, allowedSteamAppIds, allowedCuratedAppIds)
                }
                .filter { item ->
                    HiddenGameFilter.passesSteam(
                        appId = item.id,
                        hiddenAppIds = hiddenSteamAppIds,
                        showHiddenByDefault = showHiddenGamesByDefault,
                        hiddenCollectionSelected = hiddenCollectionSelected,
                    )
                }

            // Filter Steam apps first (no pagination yet)
            // Note: Don't sort individual lists - we'll sort the combined list for consistent ordering
            val filteredSteamApps: List<SteamApp> = steamFilteredBeforeCompatibility
                .asSequence()
                .filter { item -> passesCompatibleFilter(item.name) }
                .filter { item -> passesStatsFilters(currentState, GameSource.STEAM, item.name) }
                .sortedWith(
                    compareByDescending<SteamApp> {
                        downloadDirectorySet.contains(SteamService.getAppDirName(it))
                    }.thenBy { it.name.lowercase() },
                )
                .toList()

            // Map Steam apps to UI items
            data class LibraryEntry(val item: LibraryItem, val isInstalled: Boolean, val lastPlayed: Long = 0L)

            fun lastPlayedFor(appId: String): Long = playHistoryByAppId[appId] ?: 0L


            val licensedDepotMap = SteamService.buildLicensedDepotMap(filteredSteamApps)

            // Added this to avoid duplicate from custom imported steam game
            val steamEntriesAppIds = mutableSetOf<String>()

            val steamEntries: List<LibraryEntry> = filteredSteamApps.map { item ->
                val isInstalled = downloadDirectorySet.contains(SteamService.getAppDirName(item))
                val installedBranch = if (isInstalled) {
                    SteamService.getInstalledApp(item.id)?.branch ?: "public"
                } else {
                    "public"
                }
                // base-game size: ownedDlc=emptyMap excludes DLC depots
                val licensedDepots = licensedDepotMap[item.id]
                val resolved = SteamService.resolveDownloadableDepots(item.depots, "", emptyMap(), licensedDepots)
                val totalSizeBytes = resolved.values.sumOf { depot ->
                    depot.manifests[installedBranch]?.size ?: depot.manifests.values.firstOrNull()?.size ?: 0L
                }

                // Move appId here
                val appId = "${GameSource.STEAM.name}_${item.id}"
                steamEntriesAppIds.add(appId)

                LibraryEntry(
                    item = LibraryItem(
                        index = 0, // temporary, will be re-indexed after combining and paginating
                        appId = appId,
                        name = item.name,
                        iconHash = item.clientIconHash,
                        capsuleImageUrl = item.getCapsuleUrl(),
                        headerImageUrl = item.headerUrl,
                        heroImageUrl = item.getHeroUrl(),
                        isShared = (PrefManager.steamUserAccountId != 0 && !item.ownerAccountId.contains(PrefManager.steamUserAccountId)),
                        sizeBytes = totalSizeBytes,
                    ),
                    isInstalled = isInstalled,
                    lastPlayed = lastPlayedFor(appId),
                )
            }

            // Scan Custom Games roots and create UI items (filtered by search query inside scanner)
            // Only include custom games if GAME filter is selected
            val includeNonSteamGames = AppFilter.includesNonSteamGames(currentState.appInfoSortType)
            val customGameItems = if (includeNonSteamGames) {
                CustomGameScanner.scanAsLibraryItems(
                    query = currentState.searchQuery,
                )
            } else {
                emptyList()
            }
            val customEntries = customGameItems
                .filter { !steamEntriesAppIds.contains(it.appId) } // Filter out imported steam appId
                .filter { passesStatsFilters(currentState, it.gameSource, it.name) }
                .map { item ->
                    LibraryEntry(
                        item,
                        true,
                        lastPlayed = lastPlayedFor(item.appId),
                    )
                }

            // Filter GOG games
            val filteredGOGGames = gogGameList
                .asSequence()
                .filter { includeNonSteamGames }
                .filter { game ->
                    if (currentState.searchQuery.isNotEmpty()) {
                        matches(game.title, currentState.searchQuery)
                    } else {
                        true
                    }
                }
                .filter { game ->
                    val installedOnly = currentState.currentTab.installedOnly ||
                        currentState.appInfoSortType.contains(AppFilter.INSTALLED)
                    if (installedOnly) {
                        game.isInstalled
                    } else {
                        true
                    }
                }
                .filter { game ->
                    // Hidden GOG games stay out of every library view unless the user opted to
                    // show them by default. Rows default to not hidden, so unloaded metadata
                    // (before the first refresh) fails open.
                    HiddenGameFilter.passesGog(
                        isHidden = game.hidden,
                        showHiddenByDefault = showHiddenGamesByDefault,
                    )
                }
                .toList()

            val gogEntries = filteredGOGGames
                .filter { passesCompatibleFilter(it.title) }
                .filter { passesStatsFilters(currentState, GameSource.GOG, it.title) }
                .map { game ->
                    val appId = "${GameSource.GOG.name}_${game.id}"
                    LibraryEntry(
                        item = LibraryItem(
                            index = 0,
                            appId = appId,
                            name = game.title,
                            iconHash = game.iconUrl.ifEmpty { game.imageUrl },
                            capsuleImageUrl = game.verticalCoverUrl.ifEmpty { game.iconUrl.ifEmpty { game.imageUrl } },
                            headerImageUrl = game.imageUrl.ifEmpty { game.iconUrl },
                            heroImageUrl = game.imageUrl.ifEmpty { game.iconUrl },
                            isShared = false,
                            gameSource = GameSource.GOG,
                        ),
                        isInstalled = game.isInstalled,
                        lastPlayed = lastPlayedFor(appId),
                    )
                }

            // Filter Epic games
            val filteredEpicGames = epicGameList
                .asSequence()
                .filter { includeNonSteamGames }
                .filter { game ->
                    if (currentState.searchQuery.isNotEmpty()) {
                        matches(game.title, currentState.searchQuery)
                    } else {
                        true
                    }
                }
                .filter { game ->
                    val installedOnly = currentState.currentTab.installedOnly ||
                        currentState.appInfoSortType.contains(AppFilter.INSTALLED)
                    if (installedOnly) {
                        game.isInstalled
                    } else {
                        true
                    }
                }
                .toList()

            val epicEntries = filteredEpicGames
                .filter { passesCompatibleFilter(it.title) }
                .filter { passesStatsFilters(currentState, GameSource.EPIC, it.title) }
                .map { game ->
                    val appId = "${GameSource.EPIC.name}_${game.id}"
                    LibraryEntry(
                        item = LibraryItem(
                            index = 0,
                            appId = appId,
                            name = game.title,
                            iconHash = game.artSquare.ifEmpty { game.artCover },
                            capsuleImageUrl = game.artCover.ifEmpty { game.artSquare },
                            headerImageUrl = game.artPortrait.ifEmpty { game.artSquare.ifEmpty { game.artCover } },
                            heroImageUrl = game.artPortrait.ifEmpty { game.artSquare.ifEmpty { game.artCover } },
                            isShared = false,
                            gameSource = GameSource.EPIC,
                        ),
                        isInstalled = game.isInstalled,
                        lastPlayed = lastPlayedFor(appId),
                    )
                }

            // Amazon games
            val filteredAmazonGames = amazonGameList
                .asSequence()
                .filter { includeNonSteamGames }
                .filter { game ->
                    if (currentState.searchQuery.isNotEmpty()) {
                        matches(game.title, currentState.searchQuery)
                    } else {
                        true
                    }
                }
                .filter { game ->
                    val installedOnly = currentState.currentTab.installedOnly ||
                        currentState.appInfoSortType.contains(AppFilter.INSTALLED)
                    if (installedOnly) {
                        game.isInstalled
                    } else {
                        true
                    }
                }
                .toList()

            val amazonEntries = filteredAmazonGames
                .filter { passesCompatibleFilter(it.title) }
                .filter { passesStatsFilters(currentState, GameSource.AMAZON, it.title) }
                .map { game ->
                    val layoutHero = AmazonArtwork.layoutHeroFromProductJson(game.productJson)
                        .ifEmpty { game.heroUrl.ifEmpty { game.artUrl } }
                    val appId = "${GameSource.AMAZON.name}_${game.appId}"
                    LibraryEntry(
                        item = LibraryItem(
                            index = 0,
                            appId = appId,
                            name = game.title,
                            iconHash = game.artUrl,
                            capsuleImageUrl = game.artUrl,
                            headerImageUrl = layoutHero,
                            heroImageUrl = layoutHero.ifEmpty { game.artUrl },
                            gridHeroImageScale = AmazonArtwork.GRID_HERO_ZOOM_SCALE,
                            isShared = false,
                            gameSource = GameSource.AMAZON,
                        ),
                        isInstalled = game.isInstalled,
                        lastPlayed = lastPlayedFor(appId),
                    )
                }

            val storeInstalledOnly = currentState.currentTab.installedOnly || currentState.appInfoSortType.contains(AppFilter.INSTALLED)
            val storeEntries = storeGameList
                .asSequence()
                .filter { includeNonSteamGames }
                .filter { StoreGames.isSignedIn(context, it.gameSource()) }
                .filter { currentState.searchQuery.isEmpty() || matches(it.title, currentState.searchQuery) }
                .filter { !storeInstalledOnly || it.isInstalled }
                .filter { passesCompatibleFilter(it.title) }
                .filter { passesStatsFilters(currentState, it.gameSource(), it.title) }
                .map { game ->
                    val appId = game.libraryAppId()
                    LibraryEntry(
                        item = LibraryItem(
                            index = 0,
                            appId = appId,
                            name = game.title,
                            iconHash = game.iconUrl.ifEmpty { game.coverUrl },
                            capsuleImageUrl = game.coverUrl.ifEmpty { game.iconUrl },
                            headerImageUrl = game.heroUrl.ifEmpty { game.coverUrl },
                            heroImageUrl = game.heroUrl.ifEmpty { game.coverUrl },
                            logoImageUrl = if (game.heroUrl.isEmpty()) "" else StoreAdapters.of(game.gameSource())?.logoUrl(game).orEmpty(),
                            isShared = false,
                            gameSource = game.gameSource(),
                            sizeBytes = game.installSize,
                        ),
                        isInstalled = game.isInstalled,
                        lastPlayed = lastPlayedFor(appId),
                    )
                }
                .toList()

            // Calculate installed counts
            val gogInstalledCount = filteredGOGGames.count { it.isInstalled }
            val epicInstalledCount = filteredEpicGames.count { it.isInstalled }
            val amazonInstalledCount = filteredAmazonGames.count { it.isInstalled }
            // Save game counts for skeleton loaders (only when not searching, to get accurate counts)
            // This needs to happen before filtering by source, so we save the total counts
            if (currentState.searchQuery.isEmpty()) {
                // The lists passed here are already post-hidden, so persisted counts never include
                // games hidden by default.
                LibraryCounts.persist(
                    customGames = customGameItems.size,
                    steamGames = steamFilteredBeforeCompatibility.size,
                    gogGames = filteredGOGGames.size,
                    gogInstalledGames = gogInstalledCount,
                    epicGames = filteredEpicGames.size,
                    epicInstalledGames = epicInstalledCount,
                    amazonInstalledGames = amazonInstalledCount,
                )
                Timber.tag("LibraryViewModel").d("Saved counts - Custom: ${customGameItems.size}, Steam: ${steamFilteredBeforeCompatibility.size}, GOG: ${filteredGOGGames.size}, GOG installed: $gogInstalledCount, Epic: ${filteredEpicGames.size}, Epic installed: $epicInstalledCount, Amazon installed: $amazonInstalledCount")
            }

            // Compute effective source filters based on current tab
            // ALL tab uses user preferences, other tabs override with their presets
            // Use captured currentState (not _state.value) to avoid TOCTOU race
            val currentTab = currentState.currentTab
            val includeSteam = if (currentTab == app.gamenative.ui.enums.LibraryTab.ALL) {
                currentState.showSteamInLibrary
            } else {
                currentTab.showSteam
            }
            val includeOpen = if (currentTab == app.gamenative.ui.enums.LibraryTab.ALL) {
                currentState.showCustomGamesInLibrary
            } else {
                currentTab.showCustom
            }

            val includeGOG = (if (currentTab == app.gamenative.ui.enums.LibraryTab.ALL) {
                currentState.showGOGInLibrary
            } else {
                currentTab.showGoG
            }) && GOGService.hasStoredCredentials(context)

            val includeEpic = (if (currentTab == app.gamenative.ui.enums.LibraryTab.ALL) {
                currentState.showEpicInLibrary
            } else {
                currentTab.showEpic
            }) && EpicService.hasStoredCredentials(context)

            val hiddenStores = if (currentTab == app.gamenative.ui.enums.LibraryTab.ALL) currentState.storesHiddenInLibrary else emptySet()

            val includeAmazon = (if (currentTab == app.gamenative.ui.enums.LibraryTab.ALL) {
                currentState.showAmazonInLibrary
            } else {
                currentTab.showAmazon
            }) && AmazonService.hasStoredCredentials(context)

            // Combine both lists and apply sort option
            val sortComparator: Comparator<LibraryEntry> = when (currentState.currentSortOption) {
                SortOption.INSTALLED_FIRST -> compareBy<LibraryEntry> { entry ->
                    if (entry.isInstalled) 0 else 1
                }.thenBy { it.item.name.lowercase() }

                SortOption.NAME_ASC -> compareBy { it.item.name.lowercase() }

                SortOption.NAME_DESC -> compareByDescending { it.item.name.lowercase() }

                SortOption.RECENTLY_PLAYED -> LibrarySortUtils.recentlyPlayedComparator(
                    name = { it.item.name },
                    isInstalled = { it.isInstalled },
                    lastPlayed = { it.lastPlayed },
                )

                SortOption.SIZE_SMALLEST -> compareBy<LibraryEntry> { it.item.sizeBytes }
                    .thenBy { it.item.name.lowercase() }

                SortOption.SIZE_LARGEST -> compareByDescending<LibraryEntry> { it.item.sizeBytes }
                    .thenBy { it.item.name.lowercase() }

                SortOption.FPS_HIGH -> compareByDescending<LibraryEntry> {
                    currentState.statsFor(it.item)?.fps ?: -1
                }.thenBy { it.item.name.lowercase() }

                SortOption.RUNS_HIGH -> compareByDescending<LibraryEntry> {
                    currentState.statsFor(it.item)?.runsGpu ?: -1
                }.thenBy { it.item.name.lowercase() }

                SortOption.REVIEWS_HIGH -> compareByDescending<LibraryEntry> {
                    currentState.statsFor(it.item)?.reviewsDevice ?: -1
                }.thenBy { it.item.name.lowercase() }

                SortOption.REVIEWS_GPU_HIGH -> compareByDescending<LibraryEntry> {
                    currentState.statsFor(it.item)?.reviewsGpu ?: -1
                }.thenBy { it.item.name.lowercase() }

                SortOption.COMPATIBILITY -> {
                    val summaries = HashMap<String, CommunityCompatibilitySummary?>()
                    LibrarySortUtils.compatibilityComparator<LibraryEntry>(
                        name = { it.item.name },
                        isInstalled = { it.isInstalled },
                        summary = { entry ->
                            summaries.getOrPut(entry.item.name) {
                                GameCompatibilityCache.getCached(entry.item.name)
                                    ?.let(CommunityCompatibilityClassifier::fromCompatibilityResponse)
                            }
                        },
                    )
                }
            }

            // A Steam collection can only contain Steam apps, so when one is selected the non-Steam
            // sources can't match it — keep them out of the combined list (and their tab counts).
            // Curated lists have the same source restriction.
            val steamListFilterSelected = allowedSteamAppIds != null || allowedCuratedAppIds != null

            val favoriteIds = FavoritesManager.favorites.value

            val combined = buildList {
                if (includeSteam) addAll(steamEntries)
                if (includeOpen && !steamListFilterSelected) addAll(customEntries)
                if (includeGOG && !steamListFilterSelected) addAll(gogEntries)
                if (includeEpic && !steamListFilterSelected) addAll(epicEntries)
                if (includeAmazon && !steamListFilterSelected) addAll(amazonEntries)
                if (!steamListFilterSelected) {
                    addAll(storeEntries.filter { currentTab.includesStore(it.item.gameSource) && it.item.gameSource !in hiddenStores })
                }
            }.let { entries ->
                if (currentTab == app.gamenative.ui.enums.LibraryTab.FAVORITES) {
                    FavoritesUtils.filter(entries, favoriteIds) { it.item.appId }
                } else {
                    entries
                }
            }.sortedWith(sortComparator).mapIndexed { idx, entry ->
                entry.item.copy(index = idx, isInstalled = entry.isInstalled)
            }

            // A newer refresh may have taken a snapshot while this pass was doing the expensive
            // filtering. Never let this pass publish its obsolete list or pagination metadata.
            if (generation != filterGeneration.get()) return@launch

            // Total count for the current filter
            val totalFound = combined.size

            // Determine how many pages and slice the list for incremental loading
            val pageSize = PrefManager.itemsPerPage
            lastPageInCurrentFilter = if (totalFound == 0) 0 else (totalFound - 1) / pageSize
            // Clamp the requested page to the valid range. Removing favorites (or any other filter
            // change) can shrink the list so the previously shown page no longer exists; without
            // this the pager could report a current page past the last one.
            val clampedPage = requestedPage.coerceIn(0, lastPageInCurrentFilter)
            // Update internal pagination state
            paginationCurrentPage = clampedPage
            var shownHero: LibraryItem? = null

            // Prepend the hero (featured > recommendation) as first item on ALL tab when
            // enabled and not searching. Until this session's fetch resolves, the slot as last
            // shown stands in, so the card comes with the first list and is replaced in place
            // (same "HERO_SLOT" key, same position) rather than inserted later.
            val resolved = heroResolved
            val storedSlot = lastHeroSlot
            val (featured, rec) = LibraryLoadPolicy.heroSlot(
                freshResolved = resolved,
                freshFeatured = cachedFeatured,
                freshRecommendation = cachedRecommendation,
                cachedFeatured = storedSlot?.featured,
                cachedRecommendation = storedSlot?.recommendation,
            )
            val recTeaser = if (resolved) {
                cachedRecTeaser
            } else {
                isTeaserDayNow(hasFeatured = false, daySeed = System.currentTimeMillis() / (24L * 60 * 60 * 1000))
            }
            if (PrefManager.showRecommendations
                && currentTab == LibraryTab.ALL
                && currentState.searchQuery.isEmpty()
            ) {
                val heroItem = when {
                    featured != null -> LibraryItem(
                        index = -1,
                        appId = "FEATURED_${featured.campaignId}",
                        name = featured.title,
                        heroImageUrl = featured.heroImageUrl,
                        headerImageUrl = featured.heroImageUrl,
                        capsuleImageUrl = featured.capsuleImageUrl ?: featured.heroImageUrl,
                        iconHash = featured.iconUrl ?: featured.capsuleImageUrl ?: featured.heroImageUrl,
                        isRecommended = true,
                        isFeatured = true,
                        recommendedGameId = featured.campaignId,
                        recSource = "hero",
                        gameSource = GameSource.STEAM,
                    )
                    rec != null -> LibraryItem(
                        index = -1,
                        appId = "RECOMMENDED_${rec.id}",
                        name = rec.name,
                        // GOG's store background fades to white, so the tile takes the landscape
                        // cover and the backdrop a screenshot when the recommendation has them.
                        heroImageUrl = rec.backdropImageUrl ?: rec.heroImageUrl,
                        headerImageUrl = rec.headerImageUrl ?: rec.heroImageUrl,
                        capsuleImageUrl = rec.capsuleImageUrl,
                        iconHash = rec.iconUrl ?: rec.capsuleImageUrl,
                        isRecommended = true,
                        recommendedGameId = rec.id,
                        recSource = "hero",
                        gameSource = GameSource.STEAM,
                        isRecTeaser = recTeaser || cachedRecLoading,
                        isRecLoading = cachedRecLoading,
                    )
                    else -> null
                }
                shownHero = heroItem
            }
            val pagedList = loadedItems(combined, shownHero, clampedPage)

            Timber.tag("LibraryViewModel").d("Filtered list size (with Custom Games): $totalFound")

            if (isFirstLoad) {
                isFirstLoad = false
            }

            if (generation != filterGeneration.get()) return@launch

            // Fetch compatibility for current page games
            fetchCompatibilityForPage(pagedList.map { it.name })

            // App ids across every source the Favorites tab shows. Cache it so a later favorite
            // toggle can recount the badge cheaply, and use it here so the badge matches the tab
            // contents even when a source is hidden from the library through user preferences.
            val favoriteEligible = buildList {
                addAll(steamEntries)
                addAll(customEntries)
                if (GOGService.hasStoredCredentials(context)) addAll(gogEntries)
                if (EpicService.hasStoredCredentials(context)) addAll(epicEntries)
                if (AmazonService.hasStoredCredentials(context)) addAll(amazonEntries)
                addAll(storeEntries)
            }.mapTo(mutableSetOf()) { it.item.appId }
            if (generation != filterGeneration.get()) return@launch
            favoriteEligibleAppIds = favoriteEligible

            _state.update {
                it.copy(
                    appInfoList = pagedList,
                    currentPaginationPage = clampedPage + 1, // visual display is not 0 indexed
                    lastPaginationPage = lastPageInCurrentFilter + 1,
                    totalAppsInFilter = totalFound,
                    isLoading = false, // Loading complete
                    // Per-source counts for tab badges
                    // Use user prefs + auth state only (not current tab) so badges stay stable across tab switches
                    allCount = (if (currentState.showSteamInLibrary) steamEntries.size else 0) +
                        (if (currentState.showCustomGamesInLibrary) customEntries.size else 0) +
                        (if (currentState.showGOGInLibrary && GOGService.hasStoredCredentials(context)) gogEntries.size else 0) +
                        (if (currentState.showEpicInLibrary && EpicService.hasStoredCredentials(context)) epicEntries.size else 0) +
                        (if (currentState.showAmazonInLibrary && AmazonService.hasStoredCredentials(context)) amazonEntries.size else 0) +
                        storeEntries.count { it.item.gameSource !in currentState.storesHiddenInLibrary },
                    steamCount = if (currentState.showSteamInLibrary) steamEntries.size else 0,
                    gogCount = if (currentState.showGOGInLibrary && GOGService.hasStoredCredentials(context)) gogEntries.size else 0,
                    epicCount = if (currentState.showEpicInLibrary && EpicService.hasStoredCredentials(context)) epicEntries.size else 0,
                    amazonCount = if (currentState.showAmazonInLibrary && AmazonService.hasStoredCredentials(context)) amazonEntries.size else 0,
                    localCount = if (currentState.showCustomGamesInLibrary) customEntries.size else 0,
                    storeCounts = storeEntries.groupingBy { it.item.gameSource }.eachCount(),
                    steamCollectionCounts = steamCollectionCounts,
                    curatedListCounts = curatedListCounts,
                    favoritesCount = FavoritesUtils.countPresent(favoriteIds, favoriteEligible),
                )
            }

            synchronized(pageLock) {
                if (generation != filterGeneration.get()) return@launch
                val result = FilterResult(generation, combined, shownHero)
                lastFilterResult = result
                val wanted = requestedPage.coerceIn(0, lastPageInCurrentFilter)
                if (wanted != clampedPage) showPage(result, wanted)
            }
        }
        filterJob = job
        return job
    }

    /**
     * Compares the game name against the search query using an exact match
     * and then again using a normalized form with diacritics removed.
     */
    private fun matches(gameName: String, searchQuery:String): Boolean {
        return gameName.contains(searchQuery, ignoreCase = true) || gameName.unaccent().contains(searchQuery, ignoreCase = true)
    }

    /**
     * Fetches compatibility information for games in paginated batches.
     * Checks cache first, then fetches uncached games in batches of 50.
     */
    private fun fetchCompatibilityForPage(gameNames: List<String>) {
        if (gameNames.isEmpty()) {
            Timber.tag("LibraryViewModel").d("fetchCompatibilityForPage: No game names provided")
            return
        }

        Timber.tag("LibraryViewModel").d("fetchCompatibilityForPage: Fetching compatibility for ${gameNames.size} games, GPU: $gpuName")

        // Don't make API calls if GPU name is unknown
        if (gpuName == "Unknown GPU") {
            Timber.tag("LibraryViewModel").w("Skipping compatibility fetch - GPU name is unknown")
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Separate cached and uncached games
                val uncachedGames = mutableListOf<String>()
                val cachedResults = mutableMapOf<String, GameCompatibilityService.GameCompatibilityResponse>()

                for (gameName in gameNames) {
                    val cached = GameCompatibilityCache.getCached(gameName)
                    if (cached != null) {
                        cachedResults[gameName] = cached
                        Timber.tag("LibraryViewModel").d("Using cached result for: $gameName")
                    } else {
                        uncachedGames.add(gameName)
                    }
                }

                Timber.tag("LibraryViewModel").d("Cached: ${cachedResults.size}, Uncached: ${uncachedGames.size}")

                // Update state with cached results immediately (for instant UI update)
                if (cachedResults.isNotEmpty()) {
                    updateCompatibilityState(cachedResults)
                }

                // Only fetch if there are uncached games
                if (uncachedGames.isEmpty()) {
                    Timber.tag("LibraryViewModel").d("All games in page are cached, skipping API call")
                    return@launch
                }

                // Fetch uncached games in batches of 25
                val batchSize = 100
                val fetchedResults = mutableMapOf<String, GameCompatibilityService.GameCompatibilityResponse>()

                for (i in uncachedGames.indices step batchSize) {
                    val batch = uncachedGames.subList(i, min(i + batchSize, uncachedGames.size))
                    Timber.tag("LibraryViewModel").d("Fetching batch ${i / batchSize + 1} with ${batch.size} games")
                    val batchResults = GameCompatibilityService.fetchCompatibility(batch, gpuName)

                    if (batchResults != null) {
                        Timber.tag("LibraryViewModel").d("Received ${batchResults.size} results from API")
                        // Cache all results using batch caching
                        GameCompatibilityCache.cacheAll(batchResults)
                        fetchedResults.putAll(batchResults)
                    } else {
                        Timber.tag("LibraryViewModel").w("API returned null for batch")
                    }
                }

                // Update state with newly fetched results
                if (fetchedResults.isNotEmpty()) {
                    updateCompatibilityState(fetchedResults)
                    // Re-apply list filtering once new compatibility data is available
                    if (_state.value.appInfoSortType.contains(AppFilter.COMPATIBLE) ||
                        _state.value.currentSortOption == SortOption.COMPATIBILITY
                    ) {
                        onFilterApps(paginationCurrentPage)
                    }
                }
            } catch (e: Exception) {
                Timber.tag("LibraryViewModel").e(e, "Error fetching compatibility data: ${e.message}")
                e.printStackTrace()
            }
        }
    }

    /**
     * Updates the state with compatibility results.
     */
    private fun updateCompatibilityState(
        results: Map<String, GameCompatibilityService.GameCompatibilityResponse>
    ) {
        val compatibilityMap = results.mapValues { (gameName, response) ->
            compatibilityStatusFor(response)
        }
        val communityMap = results.mapValues { (_, response) ->
            CommunityCompatibilityClassifier.fromCompatibilityResponse(response)
        }

        // Update state with compatibility map (merge with existing)
        _state.update { currentState ->
            val mergedMap = currentState.compatibilityMap.toMutableMap()
            mergedMap.putAll(compatibilityMap)
            Timber.tag("LibraryViewModel").d("Updated state with ${compatibilityMap.size} compatibility entries, total: ${mergedMap.size}")
            currentState.copy(
                compatibilityMap = mergedMap,
                communityCompatibilityMap = currentState.communityCompatibilityMap + communityMap,
            )
        }
    }

    private fun compatibilityStatusFor(
        response: GameCompatibilityService.GameCompatibilityResponse,
    ): GameCompatibilityStatus = GameCompatibilityService.statusFor(response)
}
