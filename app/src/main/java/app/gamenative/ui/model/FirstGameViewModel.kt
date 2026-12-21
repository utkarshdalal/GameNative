package app.gamenative.ui.model

import android.content.Context
import android.os.StatFs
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
import app.gamenative.utils.FirstLaunchSpace
import app.gamenative.utils.HardwareUtils
import app.gamenative.utils.SteamUtils
import com.posthog.PostHog
import com.winlator.core.GPUInformation
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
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
import org.json.JSONArray
import org.json.JSONObject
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
        /** Set when the screen follows a bad first session: the library app id and name of the game that failed. */
        val retryAppId: String? = null,
        val retryName: String? = null,
        /** That session only ended early; nothing says the game failed. */
        val retrySoft: Boolean = false,
        /** Free internal space as text when it is too little for the first launch's one-time setup. */
        val lowSpace: String? = null,
    ) {
        val retry: Boolean get() = retryAppId != null
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var ownedMatchCount = 0

    // Every pick the server and the library gave, not only the ones on screen; saved when a game is picked.
    private var allOwned: List<Pick> = emptyList()
    private var allFree: List<Pick> = emptyList()

    // Forced debug runs keep no first-game state.
    private var debugForced = false

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { evaluate() }.onFailure { Timber.tag(TAG).w(it, "First game check failed") }
        }
        viewModelScope.launch(Dispatchers.IO) {
            FirstGameFollowUp.retry.collect { failed ->
                if (failed != null) runCatching { showRetry(failed) }.onFailure { Timber.tag(TAG).w(it, "First game retry failed") }
            }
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
            PrefManager.firstGameAlternates = ""
            FirstGameFollowUp.consumeRetry()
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
        allOwned = ownedPicks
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
        allFree = freePicks
        if (force == FORCE_RETRY || force == FORCE_RETRY_FREE) {
            // Debug: the screen as it shows after a bad first session of the first owned pick.
            val failed = ownedPicks.firstOrNull() ?: return
            val rest = if (force == FORCE_RETRY) ownedPicks.drop(1) else freePicks
            if (rest.isEmpty()) return
            _state.update {
                UiState(
                    visible = true,
                    path = if (force == FORCE_RETRY) Path.OWNED else Path.FREE,
                    picks = rest.take(MAX_PICKS),
                    retryAppId = "${GameSource.STEAM.name}_${failed.appId}",
                    retryName = failed.name,
                    lowSpace = FirstLaunchSpace.shortfall(context),
                )
            }
            return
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
        _state.update { UiState(visible = true, path = path, picks = shown, lowSpace = FirstLaunchSpace.shortfall(context)) }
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

    /**
     * After a bad first session of the picked game: the other owned picks, or the free picks when no owned one is
     * left. Shows once.
     */
    private fun showRetry(failedAppId: String) {
        val left = FirstGameFollowUp.openAlternates()
        val owned = left.filter { it.kind == "owned" }
        val (path, picks) = when {
            owned.isNotEmpty() -> Path.OWNED to owned
            left.isNotEmpty() -> Path.FREE to left
            else -> return FirstGameFollowUp.consumeRetry()
        }
        val shown = picks.take(MAX_PICKS)
        val name = runCatching { ContainerUtils.resolveGameName(failedAppId) }.getOrNull().orEmpty()
        _state.update {
            UiState(
                visible = true,
                path = path,
                picks = shown,
                retryAppId = failedAppId,
                retryName = name,
                retrySoft = FirstGameFollowUp.retryTrigger() == "short_session",
                lowSpace = FirstLaunchSpace.shortfall(context),
            )
        }
        capture("first_game_retry_shown", mapOf("path" to path.wire, "count" to shown.size))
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
            if (current.retry) "first_game_retry_picked" else "first_game_picked",
            mapOf(
                "path" to current.path.wire,
                "position" to position,
                "tier" to (pick.tier ?: ""),
                "kind" to pick.kind,
            ),
        )
        if (current.path == Path.OWNED) {
            viewModelScope.launch { finish(pick, otherOwned = (ownedMatchCount - 1).coerceAtLeast(0), retry = current.retry) }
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
            finish(pick, otherOwned = ownedMatchCount, retry = current.retry)
        }
    }

    private suspend fun finish(pick: Pick, otherOwned: Int, retry: Boolean) {
        if (retry) {
            // The second game gets no follow-up of its own.
            endRetry()
        } else if (!debugForced) {
            PrefManager.firstGameDone = true
            PrefManager.firstGamePickedAppId = "${GameSource.STEAM.name}_${pick.appId}"
            PrefManager.firstGameMoreCount = otherOwned
            FirstGameFollowUp.saveAlternates(
                (allOwned.filter { it.appId != pick.appId }.take(MAX_SAVED_OWNED) + allFree.filter { it.appId != pick.appId }.take(MAX_PICKS)),
            )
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

    /** Back closes the screen for this start only; it comes back on the next one. After a bad first session it ends it. */
    fun onDismiss() {
        val current = _state.value
        if (current.claimingAppId != null) return
        if (current.retry) return onSkip()
        _state.update { it.copy(visible = false) }
        capture("first_game_dismissed", emptyMap())
    }

    fun onSkip() {
        val current = _state.value
        if (current.claimingAppId != null) return
        if (current.retry) {
            endRetry()
        } else if (!debugForced) {
            PrefManager.firstGameDone = true
        }
        _state.update { it.copy(visible = false) }
        capture(if (current.retry) "first_game_retry_dismissed" else "first_game_skipped", emptyMap())
    }

    /** After a bad first session: the AI help offer for the game that failed, in place of another game. */
    fun onHelp() {
        val current = _state.value
        val failed = current.retryAppId ?: return
        if (current.claimingAppId != null) return
        endRetry()
        _state.update { it.copy(visible = false) }
        capture("first_game_retry_help", emptyMap())
        PluviaApp.events.emit(AndroidEvent.ShowAiHelpOffer(failed, FirstGameFollowUp.HELP_TRIGGER))
    }

    private fun endRetry() {
        if (!debugForced) FirstGameFollowUp.consumeRetry()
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
     * Debug builds only: "owned" or "free" forces the screen with those picks and keeps no state; "retry" and
     * "retry_free" force it as shown after a bad first session, with the other owned picks or the free ones; "reset"
     * clears the first-game state and then evaluates normally.
     */
    private fun debugForce(): String? {
        if (!BuildConfig.DEBUG) return null
        return runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            cls.getMethod("get", String::class.java).invoke(null, "debug.gamenative.first_game") as? String
        }.getOrNull()?.trim()?.takeIf { it in FORCED }
    }

    private companion object {
        const val TAG = "FirstGame"
        const val MAX_PICKS = 3
        const val FORCE_OWNED = "owned"
        const val FORCE_FREE = "free"
        const val FORCE_RESET = "reset"
        const val FORCE_RETRY = "retry"
        const val FORCE_RETRY_FREE = "retry_free"
        val FORCED = setOf(FORCE_OWNED, FORCE_FREE, FORCE_RESET, FORCE_RETRY, FORCE_RETRY_FREE)
        const val MAX_SAVED_OWNED = 6
        const val POLL_MS = 3_000L
        const val LOGIN_WAIT_MS = 120_000L
        const val LIBRARY_WAIT_MS = 90_000L
        const val CLAIM_POLL_MS = 1_000L
        const val CLAIM_ROW_WAIT_MS = 30_000L
    }
}

/**
 * The one-time follow-up after the first session of the game picked on the first-game screen: when that session
 * went well, the library mentions the other owned games that run well here; when it went badly, the first-game
 * screen comes back with the other picks.
 */
object FirstGameFollowUp {
    private val _pending = MutableStateFlow(PrefManager.firstGameMorePending && PrefManager.firstGameMoreCount > 0)
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /** The AI offer's trigger when it is opened from the first-game screen's help link. */
    const val HELP_TRIGGER = "first_game_retry"

    private val _retry = MutableStateFlow(PrefManager.firstGameRetryAppId.takeIf { it.isNotEmpty() })

    // Preferences are written in the background; the screen that opens right after reads this copy.
    @Volatile
    private var trigger: String? = null

    /** Why the session behind [retry] counted as bad. */
    fun retryTrigger(): String = trigger ?: PrefManager.firstGameRetryTrigger

    /** The saved other picks that are still not installed. */
    fun openAlternates(): List<FirstGameViewModel.Pick> =
        alternates().filterNot { runCatching { SteamService.isAppInstalled(it.appId) }.getOrDefault(false) }

    /** Library app id of the picked game whose first session went badly, while its other picks wait to be shown. */
    val retry: StateFlow<String?> = _retry.asStateFlow()

    /**
     * Only the first ended session of the picked game counts. True when that session was bad ([trigger] says why) and
     * the first-game screen takes over with the other picks, so the caller offers nothing else for it. A session that
     * was neither good nor bad, such as a middling rating, starts no follow-up.
     */
    fun onSessionEnded(context: Context, appId: String, good: Boolean, trigger: String? = null): Boolean {
        val picked = PrefManager.firstGamePickedAppId
        if (picked.isEmpty() || !sameGame(picked, appId)) return false
        PrefManager.firstGamePickedAppId = ""
        reportSetupSize(context.applicationContext)
        if (good) {
            PrefManager.firstGameAlternates = ""
            if (PrefManager.firstGameMoreCount > 0) {
                PrefManager.firstGameMorePending = true
                _pending.value = true
            }
            return false
        }
        if (trigger == null || openAlternates().isEmpty()) {
            PrefManager.firstGameAlternates = ""
            return false
        }
        this.trigger = trigger
        PrefManager.firstGameRetryTrigger = trigger
        PrefManager.firstGameRetryAppId = picked
        _retry.value = picked
        return true
    }

    fun consume() {
        PrefManager.firstGameMorePending = false
        _pending.value = false
    }

    /** What the one-time setup took on this install, read once the first game has run; replaces the estimate in [FirstLaunchSpace]. */
    private fun reportSetupSize(context: Context) {
        if (!PrefManager.usageAnalyticsEnabled) return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val files = context.filesDir
                val archives = files.listFiles { file -> file.isFile && (file.name.endsWith(".txz") || file.name.endsWith(".tzst")) }
                    .orEmpty().sumOf { it.length() }
                PostHog.capture(
                    event = "first_game_setup_size",
                    properties = mapOf(
                        "image_mb" to (treeBytes(File(files, "imagefs")) shr 20),
                        "proton_mb" to (treeBytes(File(files, "imagefs_shared/proton")) shr 20),
                        "archives_mb" to (archives shr 20),
                        "free_mb" to (StatFs(files.path).availableBytes shr 20),
                    ),
                )
            }.onFailure { Timber.tag("FirstGame").w(it, "Setup size not read") }
        }
    }

    /** Size of the files under [root]; links are not followed, so a linked folder is not counted twice. */
    private fun treeBytes(root: File): Long {
        if (!root.isDirectory) return 0L
        var total = 0L
        Files.walkFileTree(
            root.toPath(),
            object : SimpleFileVisitor<java.nio.file.Path>() {
                override fun visitFile(file: java.nio.file.Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) total += attrs.size()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: java.nio.file.Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return total
    }

    fun consumeRetry() {
        PrefManager.firstGameRetryAppId = ""
        PrefManager.firstGameRetryTrigger = ""
        trigger = null
        PrefManager.firstGameAlternates = ""
        _retry.value = null
    }

    fun saveAlternates(picks: List<FirstGameViewModel.Pick>) {
        PrefManager.firstGameAlternates = JSONArray().apply {
            picks.forEach { pick ->
                put(
                    JSONObject().apply {
                        put("app_id", pick.appId)
                        put("name", pick.name)
                        pick.sizeBytes?.let { put("size", it) }
                        pick.tier?.let { put("tier", it) }
                        put("kind", pick.kind)
                    },
                )
            }
        }.toString()
    }

    /** The picks saved with the first game, owned ones first. */
    fun alternates(): List<FirstGameViewModel.Pick> = runCatching {
        val saved = JSONArray(PrefManager.firstGameAlternates.ifEmpty { "[]" })
        (0 until saved.length()).map { saved.getJSONObject(it) }.map { o ->
            val appId = o.getInt("app_id")
            FirstGameViewModel.Pick(
                appId = appId,
                name = o.getString("name"),
                imageUrl = SteamApp(id = appId).headerUrl,
                sizeBytes = if (o.has("size")) o.getLong("size") else null,
                tier = if (o.has("tier")) o.getString("tier") else null,
                kind = o.getString("kind"),
            )
        }
    }.getOrDefault(emptyList())

    private fun sameGame(a: String, b: String): Boolean = runCatching {
        ContainerUtils.extractGameSourceFromContainerId(a) == ContainerUtils.extractGameSourceFromContainerId(b) &&
            ContainerUtils.extractGameIdFromContainerId(a) == ContainerUtils.extractGameIdFromContainerId(b)
    }.getOrDefault(false)
}
