package app.gamenative.ui.model

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.gamenative.BuildConfig
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.data.SteamApp
import app.gamenative.db.dao.AmazonGameDao
import app.gamenative.db.dao.EpicGameDao
import app.gamenative.db.dao.GOGGameDao
import app.gamenative.db.dao.LibraryPlayHistoryDao
import app.gamenative.db.dao.SteamAppDao
import app.gamenative.db.dao.StoreGameDao
import app.gamenative.enums.AppType
import app.gamenative.events.AndroidEvent
import app.gamenative.service.DownloadService
import app.gamenative.service.SteamService
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.CustomGameScanner
import app.gamenative.utils.FirstGamePicksService
import app.gamenative.utils.HardwareUtils
import app.gamenative.utils.SteamUtils
import com.posthog.PostHog
import com.winlator.core.GPUInformation
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** Decides whether the first-run "first game" screen shows and with which games. */
@HiltViewModel
class FirstGameViewModel @Inject constructor(
    private val libraryPlayHistoryDao: LibraryPlayHistoryDao,
    private val steamAppDao: SteamAppDao,
    private val gogGameDao: GOGGameDao,
    private val epicGameDao: EpicGameDao,
    private val amazonGameDao: AmazonGameDao,
    private val storeGameDao: StoreGameDao,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    enum class Path(val wire: String) { OWNED("owned"), FREE("free") }

    data class Pick(
        val appId: Int,
        val name: String,
        val imageUrl: String,
        val sizeBytes: Long?,
        val tier: String?,
        /** "owned", "free" or "demo". */
        val kind: String,
    )

    data class UiState(
        val visible: Boolean = false,
        val path: Path = Path.OWNED,
        val picks: List<Pick> = emptyList(),
        val claimingAppId: Int? = null,
        val claimFailed: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var ownedMatchCount = 0

    // Forced debug runs keep no first-game state.
    private var debugForced = false

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { evaluate() }.onFailure { Timber.tag(TAG).w(it, "First game check failed") }
        }
    }

    private suspend fun evaluate() {
        var force = debugForce()
        if (force == FORCE_RESET) {
            Timber.tag(TAG).i("Debug reset of first game state")
            PrefManager.firstGameDone = false
            PrefManager.firstGamePickedAppId = ""
            PrefManager.firstGameMoreCount = 0
            PrefManager.firstGameNotShownReasons = ""
            FirstGameFollowUp.consume()
            force = null
        }
        debugForced = force != null
        if (force == null) {
            if (PrefManager.firstGameDone) return
            if (isUpdatedInstall()) {
                Timber.tag(TAG).i("Updated install, first game screen not needed")
                PrefManager.firstGameDone = true
                return
            }
            if (!SteamUtils.hasStoredCredentials()) return notShown("no_steam_sign_in")
            if (hasExistingActivity()) {
                PrefManager.firstGameDone = true
                return notShown("existing_activity")
            }
        }

        withTimeoutOrNull(LOGIN_WAIT_MS) {
            while (!SteamService.isLoggedIn) delay(POLL_MS)
        } ?: return notShown("steam_login_timeout")

        val gpuName = runCatching { GPUInformation.getRenderer(context) }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return notShown("no_gpu_name")
        val deviceModel = HardwareUtils.getMachineName()
        val response = FirstGamePicksService.fetch(gpuName, deviceModel, BuildConfig.MODERN_ANDROID)
            ?: return notShown("fetch_failed")

        val ownedPicks = if (force == FORCE_FREE) {
            emptyList()
        } else {
            ownedPicks(response) ?: return notShown("library_not_loaded")
        }
        val freePicks = response.free.map { free ->
            Pick(
                appId = free.appId,
                name = free.name,
                imageUrl = SteamApp(id = free.appId).headerUrl,
                sizeBytes = free.sizeBytes,
                tier = free.tier,
                kind = if (free.kind == "demo") "demo" else "free",
            )
        }
        val (path, picks) = when {
            ownedPicks.isNotEmpty() -> Path.OWNED to ownedPicks
            freePicks.isNotEmpty() -> Path.FREE to freePicks
            else -> return notShown("no_picks")
        }
        if (force == null) {
            if (PrefManager.firstGameDone) return
            // The waits above can be long; a game may have been installed or played meanwhile.
            if (hasExistingActivity()) {
                PrefManager.firstGameDone = true
                return notShown("existing_activity")
            }
        }

        val shown = picks.take(MAX_PICKS)
        _state.update { UiState(visible = true, path = path, picks = shown) }
        capture(
            "first_game_shown",
            mapOf(
                "source" to response.source,
                "owned_count" to ownedPicks.size,
                "free_count" to freePicks.size,
                "path" to path.wire,
                "tier" to (shown.minByOrNull { tierRank(it.tier) }?.tier ?: ""),
            ),
        )
    }

    /** Why this start showed no screen. Each reason is reported once per install; most are tried again on the next start. */
    private fun notShown(reason: String) {
        Timber.tag(TAG).i("First game screen not shown: $reason")
        if (debugForced) return
        val reported = PrefManager.firstGameNotShownReasons.split(',').filter { it.isNotEmpty() }
        if (reason in reported) return
        PrefManager.firstGameNotShownReasons = (reported + reason).joinToString(",")
        capture("first_game_not_shown", mapOf("reason" to reason))
    }

    /**
     * Owned Steam games the server lists, smallest first within each tier. Null when the owned library could not be
     * confirmed as loaded, so the caller can try again on a later start instead of falling back to free games.
     */
    private suspend fun ownedPicks(response: FirstGamePicksService.Picks): List<Pick>? {
        if (response.games.isEmpty()) return emptyList()
        val serverNames = response.games.map { it.name }.toHashSet()
        val steamId = PrefManager.steamUserSteamId64.takeIf { it != 0L }
            ?: SteamService.userSteamId?.convertToUInt64()
        val ownedGames = steamId?.let { id -> runCatching { SteamService.getOwnedGamesOrNull(id) }.getOrNull() }
            ?: return null
        if (ownedGames.isEmpty()) return emptyList()
        if (!awaitLibrary(ownedGames.filter { it.name in serverNames }.map { it.appId })) return null

        val accountId = PrefManager.steamUserAccountId
        val rowsByName = steamAppDao.getAllOwnedApps().first()
            .asSequence()
            .filter { it.type == AppType.game || it.type == AppType.demo }
            .filter { !it.isVrOnly }
            .filter { accountId == 0 || it.ownerAccountId.contains(accountId) }
            .filter { it.name in serverNames }
            .associateBy { it.name }

        val matched = response.games.withIndex()
            .mapNotNull { (index, game) -> rowsByName[game.name]?.let { Triple(index, game, it) } }
            .distinctBy { it.third.id }
        ownedMatchCount = matched.size
        if (matched.isEmpty()) return emptyList()

        val playtime = ownedGames.associate { it.appId to it.playtimeForever }
        val licensedDepots = SteamService.buildLicensedDepotMap(matched.map { it.third })
        val cap = response.maxSizeBytes

        return matched
            .map { (index, game, app) -> Candidate(index, game.tier, app, installSize(app, licensedDepots[app.id])) }
            .filter { it.sizeBytes > 0L && (cap == null || it.sizeBytes <= cap) }
            .sortedWith(
                compareBy<Candidate> { tierRank(it.tier) }
                    .thenBy { it.sizeBytes }
                    .thenByDescending { playtime[it.app.id] ?: 0 }
                    .thenBy { it.serverIndex },
            )
            .map { c ->
                Pick(
                    appId = c.app.id,
                    name = c.app.name,
                    imageUrl = c.app.headerUrl,
                    sizeBytes = c.sizeBytes,
                    tier = c.tier,
                    kind = "owned",
                )
            }
    }

    private data class Candidate(val serverIndex: Int, val tier: String?, val app: SteamApp, val sizeBytes: Long)

    /** Base-game download size, computed the same way the library cards do. 0 when unknown. */
    private fun installSize(app: SteamApp, licensedDepots: Set<Int>?): Long =
        SteamService.resolveDownloadableDepots(app.depots, "", emptyMap(), licensedDepots).values.sumOf { depot ->
            depot.manifests["public"]?.size ?: depot.manifests.values.firstOrNull()?.size ?: 0L
        }

    /**
     * After sign-in the owned rows and their product info arrive in the background. Waits (bounded) until every
     * owned game in [wantedAppIds] has its product info and the non-empty owned row count stopped changing between
     * polls. False when that did not happen in time.
     */
    private suspend fun awaitLibrary(wantedAppIds: List<Int>): Boolean {
        var lastCount = -1
        return withTimeoutOrNull(LIBRARY_WAIT_MS) {
            while (true) {
                val count = steamAppDao._observeOwnedAppCount().first()
                val wantedReady = wantedAppIds.all { steamAppDao.findApp(it)?.receivedPICS == true }
                if (wantedReady && count > 0 && count == lastCount) break
                lastCount = count
                delay(POLL_MS)
            }
            true
        } ?: false
    }

    // An update over an older install is not a first run, whatever the library holds.
    private fun isUpdatedInstall(): Boolean {
        if (PrefManager.firstGameFreshInstall) return false
        val updated = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.lastUpdateTime != info.firstInstallTime
        }.getOrNull() ?: return false
        if (!updated) PrefManager.firstGameFreshInstall = true
        return updated
    }

    private suspend fun hasExistingActivity(): Boolean {
        if (libraryPlayHistoryDao.getAll().first().isNotEmpty()) return true
        if (!SteamService.getAllInstalledApps().isNullOrEmpty()) return true
        if (DownloadService.getDownloadDirectoryApps().isNotEmpty()) return true
        if (SteamService.getImportedAppDirs().isNotEmpty()) return true
        if (SteamService.getPartialDownloads().isNotEmpty()) return true
        if (gogGameDao.getAllAsList().any { it.isInstalled }) return true
        if (epicGameDao.getAllAsList().any { it.isInstalled }) return true
        if (amazonGameDao.getAllAsList().any { it.isInstalled }) return true
        if (storeGameDao.getAll().any { it.isInstalled }) return true
        return CustomGameScanner.scanAsLibraryItems().isNotEmpty()
    }

    fun onPick(pick: Pick, position: Int) {
        val current = _state.value
        if (current.claimingAppId != null) return
        capture(
            "first_game_picked",
            mapOf(
                "path" to current.path.wire,
                "position" to position,
                "tier" to (pick.tier ?: ""),
                "kind" to pick.kind,
            ),
        )
        if (current.path == Path.OWNED) {
            viewModelScope.launch { finish(pick, otherOwned = (ownedMatchCount - 1).coerceAtLeast(0)) }
            return
        }
        _state.update { it.copy(claimingAppId = pick.appId, claimFailed = false) }
        viewModelScope.launch(Dispatchers.IO) {
            val claimed = SteamService.isAppInLibrary(pick.appId) || SteamService.requestFreeLicense(pick.appId)
            if (!claimed) {
                capture("first_game_claim_failed", mapOf("kind" to pick.kind))
                _state.update { it.copy(claimingAppId = null, claimFailed = true) }
                return@launch
            }
            // The game page needs the app's product info, which arrives shortly after the license.
            withTimeoutOrNull(CLAIM_ROW_WAIT_MS) {
                while (SteamService.getAppInfoOf(pick.appId)?.receivedPICS != true) delay(CLAIM_POLL_MS)
            }
            finish(pick, otherOwned = ownedMatchCount)
        }
    }

    private suspend fun finish(pick: Pick, otherOwned: Int) {
        if (!debugForced) {
            PrefManager.firstGameDone = true
            PrefManager.firstGamePickedAppId = "${GameSource.STEAM.name}_${pick.appId}"
            PrefManager.firstGameMoreCount = otherOwned
        }
        _state.update { it.copy(visible = false, claimingAppId = null) }
        val hasRow = withContext(Dispatchers.IO) { SteamService.getAppInfoOf(pick.appId) != null }
        withContext(Dispatchers.Main) {
            if (hasRow) {
                PluviaApp.events.emit(AndroidEvent.OpenLibraryApp(pick.appId))
            } else {
                SnackbarManager.show(context.getString(R.string.first_game_added))
            }
        }
    }

    /** Back closes the screen for this start only; it comes back on the next one. */
    fun onDismiss() {
        if (_state.value.claimingAppId != null) return
        _state.update { it.copy(visible = false) }
        capture("first_game_dismissed", emptyMap())
    }

    fun onSkip() {
        if (_state.value.claimingAppId != null) return
        if (!debugForced) PrefManager.firstGameDone = true
        _state.update { it.copy(visible = false) }
        capture("first_game_skipped", emptyMap())
    }

    private fun capture(event: String, properties: Map<String, Any>) {
        if (!debugForced && PrefManager.usageAnalyticsEnabled) PostHog.capture(event = event, properties = properties)
    }

    private fun tierRank(tier: String?): Int = when (tier) {
        "device" -> 0
        "gpu" -> 1
        "family" -> 2
        else -> 3
    }

    /**
     * Debug builds only: "owned" or "free" forces the screen with those picks and keeps no state; "reset" clears the
     * first-game state and then evaluates normally.
     */
    private fun debugForce(): String? {
        if (!BuildConfig.DEBUG) return null
        return runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            cls.getMethod("get", String::class.java).invoke(null, "debug.gamenative.first_game") as? String
        }.getOrNull()?.trim()?.takeIf { it == FORCE_OWNED || it == FORCE_FREE || it == FORCE_RESET }
    }

    private companion object {
        const val TAG = "FirstGame"
        const val MAX_PICKS = 3
        const val FORCE_OWNED = "owned"
        const val FORCE_FREE = "free"
        const val FORCE_RESET = "reset"
        const val POLL_MS = 3_000L
        const val LOGIN_WAIT_MS = 120_000L
        const val LIBRARY_WAIT_MS = 90_000L
        const val CLAIM_POLL_MS = 1_000L
        const val CLAIM_ROW_WAIT_MS = 30_000L
    }
}

/**
 * The one-time follow-up after the first session of the game picked on the first-game screen: when that session
 * went well, the library mentions the other owned games that run well here.
 */
object FirstGameFollowUp {
    private val _pending = MutableStateFlow(PrefManager.firstGameMorePending && PrefManager.firstGameMoreCount > 0)
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /** Only the first ended session of the picked game counts. */
    fun onSessionEnded(appId: String, good: Boolean) {
        val picked = PrefManager.firstGamePickedAppId
        if (picked.isEmpty() || !sameGame(picked, appId)) return
        PrefManager.firstGamePickedAppId = ""
        if (good && PrefManager.firstGameMoreCount > 0) {
            PrefManager.firstGameMorePending = true
            _pending.value = true
        }
    }

    fun consume() {
        PrefManager.firstGameMorePending = false
        _pending.value = false
    }

    private fun sameGame(a: String, b: String): Boolean = runCatching {
        ContainerUtils.extractGameSourceFromContainerId(a) == ContainerUtils.extractGameSourceFromContainerId(b) &&
            ContainerUtils.extractGameIdFromContainerId(a) == ContainerUtils.extractGameIdFromContainerId(b)
    }.getOrDefault(false)
}
