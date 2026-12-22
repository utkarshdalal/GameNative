package app.gamenative.ui.screen.library.appscreen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import app.gamenative.ui.component.NoExtractOutlinedTextField
import androidx.compose.material3.Text
import app.gamenative.ui.component.RingTextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.PluviaApp

import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.data.LibraryItem
import app.gamenative.data.PreferredCopyOption
import app.gamenative.data.SteamApp
import app.gamenative.enums.LoginResult
import app.gamenative.data.StoreGameDetails
import app.gamenative.enums.Marker
import app.gamenative.enums.PathType
import app.gamenative.enums.SyncResult
import app.gamenative.events.AndroidEvent
import app.gamenative.events.SteamEvent
import app.gamenative.launch.BaseAppResolver
import app.gamenative.service.ActiveGameRegistry
import app.gamenative.service.DownloadService
import app.gamenative.service.SteamService
import app.gamenative.service.SteamService.Companion.getAppDirPath
import app.gamenative.service.download.SteamDownloadMode
import app.gamenative.service.ea.EaLaunchSupport
import app.gamenative.service.rockstar.RockstarLaunchSupport
import app.gamenative.service.ubisoft.UbisoftLaunchSupport
import app.gamenative.ui.component.dialog.MessageDialog
import app.gamenative.ui.component.dialog.LoadingDialog
import app.gamenative.ui.component.dialog.state.MessageDialogState
import app.gamenative.ui.data.Achievement
import app.gamenative.ui.data.AppMenuOption
import app.gamenative.ui.data.GameDisplayInfo
import app.gamenative.ui.enums.AppOptionMenuType
import app.gamenative.ui.enums.DialogType
import app.gamenative.ui.theme.ThemedAlertDialog
import app.gamenative.ui.theme.ThemedDropdownMenuItem
import app.gamenative.ui.theme.ThemedExposedDropdownMenu
import app.gamenative.utils.CloudSaveBackupManager
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.InstallTarget
import app.gamenative.utils.MarkerUtils
import app.gamenative.utils.SteamUtils
import app.gamenative.utils.StorageUtils
import app.gamenative.store.StorePageResolver
import app.gamenative.workshop.WorkshopManager
import app.gamenative.NetworkMonitor
import app.gamenative.service.SteamService.Companion.getInstalledApp
import com.google.android.play.core.splitcompat.SplitCompat
import app.gamenative.utils.ConversionTracker
import com.posthog.PostHog
import com.winlator.container.Container
import com.winlator.container.ContainerData
import com.winlator.container.ContainerManager
import com.winlator.fexcore.FEXCoreManager
import com.winlator.xenvironment.ImageFsInstaller
import java.nio.file.Paths
import kotlin.io.path.pathString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.gamenative.ui.component.dialog.GameManagerDialog
import app.gamenative.ui.component.dialog.WorkshopManagerDialog
import app.gamenative.ui.theme.MenuColorScope
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.screen.library.GameMigrationDialog
import app.gamenative.ui.component.dialog.state.GameManagerDialogState
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.ui.util.SteamSaveTransfer
import app.gamenative.utils.ContainerUtils.getContainer
import app.gamenative.utils.CustomGameScanner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject
import timber.log.Timber
import java.io.File

private data class InstallSizeInfo(
    val downloadSize: String,
    val installSize: String,
    val availableSpace: String,
    val installBytes: Long,
    val availableBytes: Long,
)

// BLOCKING so callers launch only after install finishes -- an early onClickPlay black-screens xserver.
// runs on the caller's IO scope, which downloadImageFs needs for its progress loop.
private suspend fun installImageFsIfNeeded(
    context: Context,
    container: Container,
    scope: CoroutineScope,
) {
    val variant = container.containerVariant
    if (!SteamService.isImageFsInstallable(context, variant)) {
        SteamService.downloadImageFs(
            onDownloadProgress = { /* no-op: dialog shows indeterminate progress */ },
            scope,
            variant = variant,
            context = context,
        ).await()
    }
    if (!SteamService.isImageFsInstalled(context)) {
        withContext(Dispatchers.Main) {
            SplitCompat.install(context)
        }
        ImageFsInstaller.installIfNeededFuture(context, context.assets, container) { _ ->
            // no-op: dialog shows indeterminate progress
        }.get()
    }
}

private fun buildInstallPromptState(context: Context, info: InstallSizeInfo): MessageDialogState {
    val message = context.getString(
        R.string.steam_install_space_prompt,
        info.downloadSize,
        info.installSize,
        info.availableSpace,
    )
    return MessageDialogState(
        visible = true,
        type = DialogType.INSTALL_APP,
        title = context.getString(R.string.download_prompt_title),
        message = message,
        confirmBtnText = context.getString(R.string.proceed),
        dismissBtnText = context.getString(R.string.cancel),
    )
}

private fun buildNotEnoughSpaceState(context: Context, info: InstallSizeInfo): MessageDialogState {
    val message = context.getString(
        R.string.steam_install_not_enough_space,
        info.installSize,
        info.availableSpace,
    )
    return MessageDialogState(
        visible = true,
        type = DialogType.NOT_ENOUGH_SPACE,
        title = context.getString(R.string.not_enough_space),
        message = message,
        confirmBtnText = context.getString(R.string.acknowledge),
    )
}

/**
 * Steam-specific implementation of BaseAppScreen
 */
class SteamAppScreen : BaseAppScreen() {
    companion object {
        // Shared state for uninstall dialog - list of appIds that should show the dialog
        private val uninstallDialogAppIds = mutableStateListOf<String>()

        fun showUninstallDialog(appId: String) {
            if (!uninstallDialogAppIds.contains(appId)) {
                uninstallDialogAppIds.add(appId)
            }
        }

        fun hideUninstallDialog(appId: String) {
            uninstallDialogAppIds.remove(appId)
        }

        fun shouldShowUninstallDialog(appId: String): Boolean {
            return uninstallDialogAppIds.contains(appId)
        }

        // Shared state for install dialog - map of gameId to MessageDialogState
        private val installDialogStates = mutableStateMapOf<Int, MessageDialogState>()

        fun showInstallDialog(gameId: Int, state: MessageDialogState) {
            installDialogStates[gameId] = state
        }

        fun hideInstallDialog(gameId: Int) {
            installDialogStates.remove(gameId)
        }

        fun getInstallDialogState(gameId: Int): MessageDialogState? {
            return installDialogStates[gameId]
        }

        private val gameManagerDialogStates = mutableStateMapOf<Int, GameManagerDialogState>()

        fun showGameManagerDialog(gameId: Int, state: GameManagerDialogState) {
            gameManagerDialogStates[gameId] = state
        }

        fun hideGameManagerDialog(gameId: Int) {
            gameManagerDialogStates.remove(gameId)
        }

        fun getGameManagerDialogState(gameId: Int): GameManagerDialogState? {
            return gameManagerDialogStates[gameId]
        }

        private val workshopDialogVisible = mutableStateMapOf<Int, Boolean>()

        fun showWorkshopDialog(gameId: Int) {
            workshopDialogVisible[gameId] = true
        }

        fun hideWorkshopDialog(gameId: Int) {
            workshopDialogVisible.remove(gameId)
        }

        fun isWorkshopDialogVisible(gameId: Int): Boolean {
            return workshopDialogVisible[gameId] == true
        }

        private val branchDialogVisibleIds = mutableStateListOf<Int>()

        fun showBranchDialog(gameId: Int) {
            if (gameId !in branchDialogVisibleIds) branchDialogVisibleIds.add(gameId)
        }

        fun hideBranchDialog(gameId: Int) {
            branchDialogVisibleIds.remove(gameId)
        }

        fun shouldShowBranchDialog(gameId: Int): Boolean = gameId in branchDialogVisibleIds

        private val preferredCopyDialogVisibleIds = mutableStateListOf<Int>()

        /**
         * Snapshot state for preferred-copy UI under Play. Held on the companion so the
         * change-copy dialog (separate composition) can update status immediately on confirm.
         */
        private val preferredCopyUiByAppId = mutableStateMapOf<Int, PreferredCopyUiState>()

        private data class PreferredCopyUiState(
            val isLoading: Boolean = false,
            val showChange: Boolean = false,
            val statusText: String? = null,
        )

        fun showPreferredCopyDialog(gameId: Int) {
            if (gameId !in preferredCopyDialogVisibleIds) preferredCopyDialogVisibleIds.add(gameId)
        }

        fun hidePreferredCopyDialog(gameId: Int) {
            preferredCopyDialogVisibleIds.remove(gameId)
        }

        fun shouldShowPreferredCopyDialog(gameId: Int): Boolean = gameId in preferredCopyDialogVisibleIds

        private fun preferredCopyStatusTextFor(
            context: Context,
            active: PreferredCopyOption?,
            hasMultiple: Boolean,
        ): String? {
            if (!hasMultiple || active == null) return null
            return if (active.isSelf) {
                context.getString(R.string.using_your_copy)
            } else {
                val name = active.displayName.ifBlank {
                    context.getString(R.string.preferred_copy_family_member)
                }
                context.getString(R.string.shared_from_name, name)
            }
        }

        private fun setPreferredCopyUi(gameId: Int, state: PreferredCopyUiState) {
            preferredCopyUiByAppId[gameId] = state
        }

        // Shared state for update/verify operation - map of gameId to AppOptionMenuType
        private val pendingUpdateVerifyOperations = mutableStateMapOf<Int, AppOptionMenuType>()

        fun setPendingUpdateVerifyOperation(gameId: Int, operation: AppOptionMenuType?) {
            if (operation != null) {
                pendingUpdateVerifyOperations[gameId] = operation
            } else {
                pendingUpdateVerifyOperations.remove(gameId)
            }
        }

        fun getPendingUpdateVerifyOperation(gameId: Int): AppOptionMenuType? {
            return pendingUpdateVerifyOperations[gameId]
        }

        // Shared state for deletion progress dialog
        var showDeletingDialog by mutableStateOf(false)
    }

    @Composable
    override fun getGameDisplayInfo(
        context: Context,
        libraryItem: LibraryItem,
    ): GameDisplayInfo {
        val gameId = libraryItem.gameId
        val appInfo = remember(libraryItem.appId) {
            SteamService.getAppInfoOf(gameId)
        } ?: return GameDisplayInfo(
            name = libraryItem.name,
            developer = "",
            releaseDate = 0L,
            heroImageUrl = null,
            iconUrl = null,
            gameId = gameId,
            appId = libraryItem.appId,
            storePageTarget = StorePageResolver.steam(gameId),
            runtime = "wine",
        )

        var isInstalled by remember(libraryItem.appId) {
            mutableStateOf(SteamService.isAppInstalled(gameId))
        }

        val runtime = app.gamenative.html5.host.Html5Routing.rememberRuntime(context, libraryItem.appId, gameId)

        DisposableEffect(gameId) {
            val listener: (AndroidEvent.LibraryInstallStatusChanged) -> Unit = { event ->
                if (event.appId == gameId) {
                    isInstalled = SteamService.isAppInstalled(gameId)
                }
            }
            PluviaApp.events.on<AndroidEvent.LibraryInstallStatusChanged, Unit>(listener)
            onDispose {
                PluviaApp.events.off<AndroidEvent.LibraryInstallStatusChanged, Unit>(listener)
            }
        }

        // Get hero image URL
        val heroImageUrl = remember(appInfo.id) {
            appInfo.getHeroUrl()
        }

        // Get icon URL
        val iconUrl = remember(appInfo.id) {
            if (appInfo.clientIconHash.isNotEmpty()) {
                appInfo.clientIconUrl
            } else{
                appInfo.iconUrl
            }
        }

        // Get install location
        val installLocation = remember(isInstalled, gameId) {
            if (isInstalled) {
                getAppDirPath(gameId)
            } else {
                null
            }
        }

        // Get size on disk (async, will update via state)
        var sizeOnDisk by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(isInstalled, gameId) {
            if (isInstalled) {
                DownloadService.getSizeOnDiskDisplay(gameId) {
                    sizeOnDisk = it
                }
            } else {
                sizeOnDisk = null
            }
        }

        // Get size from store (async, will update via state)
        var sizeFromStore by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(isInstalled, gameId) {
            if (!isInstalled) {
                // Load size from store on IO, assign on Main to respect Compose threading
                val size = withContext(Dispatchers.IO) {
                    DownloadService.getSizeFromStoreDisplay(gameId)
                }
                sizeFromStore = size
            } else {
                sizeFromStore = null
            }
        }

        // Get last played text
        val lastPlayedText = remember(isInstalled, gameId) {
            if (isInstalled) {
                val path = getAppDirPath(gameId)
                val file = File(path)
                if (file.exists()) {
                    SteamUtils.fromSteamTime((file.lastModified() / 1000).toInt())
                } else {
                    context.getString(R.string.steam_never)
                }
            } else {
                context.getString(R.string.steam_never)
            }
        }

        // Get playtime text
        var playtimeText by remember { mutableStateOf("0 hrs") }
        LaunchedEffect(gameId) {
            val steamID = SteamService.userSteamId?.convertToUInt64()
            if (steamID != null) {
                val games = SteamService.getOwnedGames(steamID)
                val game = games.firstOrNull { it.appId == gameId }
                playtimeText = if (game != null) {
                    SteamUtils.formatPlayTime(game.playtimeForever) + " hrs"
                } else {
                    "0 hrs"
                }
            }
        }

        // Read companion Snapshot map so status recomposes when the change-copy dialog updates it.
        val preferredCopyUi = preferredCopyUiByAppId[gameId]
        // familyGroupId flips early on LoggedOn; dataVersion bumps after shared-library refresh.
        val familyGroupId by SteamService.familyGroupIdFlow.collectAsState()
        val familyPreferredCopyDataVersion by SteamService.familyPreferredCopyDataVersion.collectAsState()
        LaunchedEffect(gameId, familyGroupId, familyPreferredCopyDataVersion) {
            if (familyGroupId == 0L) {
                setPreferredCopyUi(gameId, PreferredCopyUiState())
                return@LaunchedEffect
            }
            setPreferredCopyUi(
                gameId,
                PreferredCopyUiState(isLoading = true, showChange = preferredCopyUi?.showChange == true),
            )
            val (hasMultiple, active) = withContext(Dispatchers.IO) {
                val options = SteamService.getPreferredCopyOptions(gameId)
                val multiple = options.size >= 2
                val selected = SteamService.selectActivePreferredCopy(gameId, options)
                multiple to selected
            }
            setPreferredCopyUi(
                gameId,
                PreferredCopyUiState(
                    isLoading = false,
                    showChange = hasMultiple,
                    statusText = preferredCopyStatusTextFor(context, active, hasMultiple),
                ),
            )
        }

        return GameDisplayInfo(
            name = appInfo.name,
            developer = appInfo.developer,
            releaseDate = appInfo.releaseDate,
            heroImageUrl = heroImageUrl,
            iconUrl = iconUrl,
            gameId = gameId,
            appId = libraryItem.appId,
            installLocation = installLocation,
            sizeOnDisk = sizeOnDisk,
            sizeFromStore = sizeFromStore,
            lastPlayedText = lastPlayedText,
            playtimeText = playtimeText,
            preferredCopyStatusText = preferredCopyUi?.statusText,
            showChangePreferredCopy = preferredCopyUi?.showChange == true,
            onChangePreferredCopy = { showPreferredCopyDialog(gameId) },
            isLoadingPreferredCopy = preferredCopyUi?.isLoading == true ||
                (preferredCopyUi == null && familyGroupId != 0L),
            storeDetails = StoreGameDetails(
                reviewPercentage = appInfo.reviewPercentage.toInt().takeIf { it in 1..100 },
            ),
            storePageTarget = StorePageResolver.steam(gameId),
            runtime = runtime,
        )
    }

    override fun isInstalled(context: Context, libraryItem: LibraryItem): Boolean {
        return SteamService.isAppInstalled(libraryItem.gameId)
    }

    override fun isValidToDownload(context: Context, libraryItem: LibraryItem): Boolean {
        val appInfo = SteamService.getAppInfoOf(libraryItem.gameId) ?: return false
        return appInfo.depots.isNotEmpty()
    }

    override fun isDownloading(context: Context, libraryItem: LibraryItem): Boolean {
        val downloadInfo = SteamService.getAppDownloadInfo(libraryItem.gameId) ?: return false
        return downloadInfo.isPostInstallSyncing() || downloadInfo.isActive()
    }

    override fun getDownloadProgress(context: Context, libraryItem: LibraryItem): Float {
        val downloadInfo = SteamService.getAppDownloadInfo(libraryItem.gameId)
        return downloadInfo?.getProgress() ?: 0f
    }

    override fun hasLeftoverInstall(context: Context, libraryItem: LibraryItem): Boolean {
        val gameId = libraryItem.gameId
        return SteamService.getInstalledApp(gameId) != null && !SteamService.isAppInstalled(gameId)
    }

    override fun hasPartialDownload(context: Context, libraryItem: LibraryItem): Boolean {
        // Use Steam's more accurate check that looks for marker files
        return SteamService.hasPartialDownload(libraryItem.gameId)
    }

    override fun observeGameState(
        context: Context,
        libraryItem: LibraryItem,
        onStateChanged: () -> Unit,
        onProgressChanged: (Float) -> Unit,
        onHasPartialDownloadChanged: ((Boolean) -> Unit)?,
    ): (() -> Unit)? {
        val appId = libraryItem.gameId
        val disposables = mutableListOf<() -> Unit>()

        var progressDisposer = attachDownloadProgressListener(appId, onProgressChanged)

        val installListener: (AndroidEvent.LibraryInstallStatusChanged) -> Unit = { event ->
            if (event.appId == appId) {
                onStateChanged()
            }
        }
        PluviaApp.events.on<AndroidEvent.LibraryInstallStatusChanged, Unit>(installListener)
        disposables += { PluviaApp.events.off<AndroidEvent.LibraryInstallStatusChanged, Unit>(installListener) }

        val downloadStatusListener: (AndroidEvent.DownloadStatusChanged) -> Unit = { event ->
            if (event.appId == appId) {
                if (event.isDownloading) {
                    progressDisposer?.invoke()
                    progressDisposer = attachDownloadProgressListener(appId, onProgressChanged)
                    onHasPartialDownloadChanged?.invoke(true)
                } else {
                    progressDisposer?.invoke()
                    progressDisposer = null
                    if (SteamService.isAppInstalled(appId)) {
                        onHasPartialDownloadChanged?.invoke(false)
                    }
                }
                onStateChanged()
            }
        }
        PluviaApp.events.on<AndroidEvent.DownloadStatusChanged, Unit>(downloadStatusListener)
        disposables += { PluviaApp.events.off<AndroidEvent.DownloadStatusChanged, Unit>(downloadStatusListener) }

        val connectivityListener: (AndroidEvent.DownloadPausedDueToConnectivity) -> Unit = { event ->
            if (event.appId == appId) {
                onStateChanged()
            }
        }
        PluviaApp.events.on<AndroidEvent.DownloadPausedDueToConnectivity, Unit>(connectivityListener)
        disposables += { PluviaApp.events.off<AndroidEvent.DownloadPausedDueToConnectivity, Unit>(connectivityListener) }

        val postInstallSyncListener: (AndroidEvent.PostInstallSyncStatusChanged) -> Unit = { event ->
            if (event.appId == appId) {
                onStateChanged()
            }
        }
        PluviaApp.events.on<AndroidEvent.PostInstallSyncStatusChanged, Unit>(postInstallSyncListener)
        disposables += { PluviaApp.events.off<AndroidEvent.PostInstallSyncStatusChanged, Unit>(postInstallSyncListener) }

        return {
            progressDisposer?.invoke()
            disposables.forEach { it() }
        }
    }

    private fun attachDownloadProgressListener(
        appId: Int,
        onProgressChanged: (Float) -> Unit,
    ): (() -> Unit)? {
        val downloadInfo = SteamService.getAppDownloadInfo(appId) ?: return null
        val listener: (Float) -> Unit = { progress ->
            onProgressChanged(progress)
        }
        downloadInfo.addProgressListener(listener)
        onProgressChanged(downloadInfo.getProgress())
        return { downloadInfo.removeProgressListener(listener) }
    }

    override suspend fun isUpdatePendingSuspend(context: Context, libraryItem: LibraryItem): Boolean {
        val branch = SteamService.getInstalledApp(libraryItem.gameId)?.branch ?: "public"
        return SteamService.isUpdatePending(libraryItem.gameId, branch)
    }

    override fun getInstallPath(context: Context, libraryItem: LibraryItem): String? {
        // Only return path if game is installed
        if (isInstalled(context, libraryItem)) {
            return getAppDirPath(libraryItem.gameId)
        }
        return null
    }

    override fun onRunContainerClick(
        context: Context,
        libraryItem: LibraryItem,
        onClickPlay: (Boolean) -> Unit,
    ) {
        val gameId = libraryItem.gameId
        val appInfo = SteamService.getAppInfoOf(gameId)
        if (PrefManager.usageAnalyticsEnabled) {
            PostHog.capture(
                event = "container_opened",
                properties = mapOf("game_name" to (appInfo?.name ?: "")),
            )
        }
        super.onRunContainerClick(context, libraryItem, onClickPlay)
    }

    /** Resumes a paused workshop download for [gameId], if one exists. */
    private fun resumeWorkshopDownload(gameId: Int, context: Context) {
        val appDao = SteamService.instance?.appDao
        CoroutineScope(Dispatchers.IO).launch {
            val enabledIds = WorkshopManager.parseEnabledIds(
                appDao?.getEnabledWorkshopItemIds(gameId),
            )
            if (enabledIds.isNotEmpty()) {
                WorkshopManager.startWorkshopDownload(gameId, enabledIds, context)
            }
        }
    }

    override fun onDownloadInstallClick(
        context: Context,
        libraryItem: LibraryItem,
        onClickPlay: (Boolean) -> Unit,
    ) {
        val gameId = libraryItem.gameId
        val isDownloading = isDownloading(context, libraryItem)
        val isInstalled = SteamService.isAppInstalled(gameId)

        if (isDownloading) {
            // Show cancel download dialog
            showInstallDialog(
                gameId,
                MessageDialogState(
                    visible = true,
                    type = DialogType.CANCEL_APP_DOWNLOAD,
                    title = context.getString(R.string.cancel_download_prompt_title),
                    message = if (isInstalled) {
                        context.getString(R.string.library_cancel_download_keep_game_message, libraryItem.name)
                    } else {
                        context.getString(R.string.library_cancel_download_message)
                    },
                    confirmBtnText = context.getString(R.string.yes),
                    dismissBtnText = context.getString(R.string.no),
                ),
            )
        } else if (SteamService.workshopPausedApps.remove(gameId)) {
            resumeWorkshopDownload(gameId, context)
        } else if (SteamService.hasPartialDownload(gameId)) {
            CoroutineScope(Dispatchers.IO).launch {
                // Resuming an interrupted transfer keeps the mode it was started with (an
                // interrupted verify stays a verify; an install stays an install).
                SteamService.downloadApp(gameId, SteamService.resumeModeFor(gameId))
            }
        } else if (!isInstalled) {
            // Request storage permissions first, then show install dialog
            // This will be handled by the permission launcher in AdditionalDialogs
            showGameManagerDialog(
                gameId,
                GameManagerDialogState(
                    visible = true
                )
            )
        } else {
            onClickPlay(false)
        }
    }

    override fun onPauseResumeClick(context: Context, libraryItem: LibraryItem) {
        val gameId = libraryItem.gameId
        val downloadInfo = SteamService.getAppDownloadInfo(gameId)

        if (downloadInfo != null) {
            downloadInfo.cancel()
        } else if (SteamService.workshopPausedApps.remove(gameId)) {
            resumeWorkshopDownload(gameId, context)
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                // Resume of an interrupted run: the download record remembers its mode.
                SteamService.downloadApp(gameId, SteamService.resumeModeFor(gameId))
            }
        }
    }

    override fun onDeleteDownloadClick(context: Context, libraryItem: LibraryItem) {
        val gameId = libraryItem.gameId
        val isInstalled = SteamService.isAppInstalled(gameId)
        val isDownloading = isDownloading(context, libraryItem)

        if (isDownloading || SteamService.hasPartialDownload(gameId)) {
            // Show cancel download dialog when downloading
            showInstallDialog(
                gameId,
                MessageDialogState(
                    visible = true,
                    type = DialogType.CANCEL_APP_DOWNLOAD,
                    title = context.getString(R.string.cancel_download_prompt_title),
                    message = if (isInstalled) {
                        context.getString(R.string.library_cancel_download_keep_game_message, libraryItem.name)
                    } else {
                        context.getString(R.string.library_delete_download_message)
                    },
                    confirmBtnText = context.getString(R.string.yes),
                    dismissBtnText = context.getString(R.string.no),
                ),
            )
        } else if (isInstalled || SteamService.getInstalledApp(gameId) != null) {
            // Show uninstall dialog when installed, or to clean up a leftover install record
            showUninstallDialog(libraryItem.appId)
        }
    }

    override fun onUpdateClick(context: Context, libraryItem: LibraryItem) {
        CoroutineScope(Dispatchers.IO).launch {
            SteamService.downloadApp(libraryItem.gameId, SteamDownloadMode.UPDATE)
        }
    }

    /**
     * Override Edit Container to check for ImageFS installation first
     */
    @Composable
    override fun getEditContainerOption(
        context: Context,
        libraryItem: LibraryItem,
        onEditContainer: () -> Unit,
    ): AppMenuOption {
        val gameId = libraryItem.gameId
        val appId = libraryItem.appId
        val scope = rememberCoroutineScope()

        return AppMenuOption(
            optionType = AppOptionMenuType.EditContainer,
            onClick = {
                scope.launch {
                    val container = try {
                        withContext(Dispatchers.IO) { ContainerUtils.getOrCreateContainer(context, appId) }
                    } catch (e: ContainerUtils.ContainerCreationException) {
                        Timber.e(e, "Could not create the container for $appId")
                        SnackbarManager.show(context.getString(R.string.container_create_failed_title))
                        return@launch
                    }
                    val variant = container.containerVariant

                    if (!SteamService.isImageFsInstalled(context)) {
                        if (!SteamService.isImageFsInstallable(context, variant)) {
                            showInstallDialog(
                                gameId,
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.INSTALL_IMAGEFS,
                                    title = context.getString(R.string.steam_imagefs_download_install_title),
                                    message = context.getString(R.string.steam_imagefs_download_install_message),
                                    confirmBtnText = context.getString(R.string.proceed),
                                    dismissBtnText = context.getString(R.string.cancel),
                                ),
                            )
                        } else {
                            showInstallDialog(
                                gameId,
                                MessageDialogState(
                                    visible = true,
                                    type = DialogType.INSTALL_IMAGEFS,
                                    title = context.getString(R.string.steam_imagefs_install_title),
                                    message = context.getString(R.string.steam_imagefs_install_message),
                                    confirmBtnText = context.getString(R.string.proceed),
                                    dismissBtnText = context.getString(R.string.cancel),
                                ),
                            )
                        }
                    } else {
                        onEditContainer()
                    }
                }
            },
        )
    }

    // warn html5 users about one-time wine costs on Open Container: the shared ImageFs (~600 MB) and
    // per-container prefix extraction on first wine boot (~1.5 GB).
    @Composable
    override fun getRunContainerOption(
        context: Context,
        libraryItem: LibraryItem,
        onClickPlay: (Boolean) -> Unit,
    ): AppMenuOption? {
        val gameId = libraryItem.gameId
        val appId = libraryItem.appId

        val scope = rememberCoroutineScope()
        return AppMenuOption(
            AppOptionMenuType.RunContainer,
            onClick = { scope.launch {
                // wine goes straight to the base handler; an html5 container always exists already.
                val container = withContext(Dispatchers.IO) {
                    if (app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId)) {
                        ContainerUtils.getContainer(context, appId)
                    } else {
                        null
                    }
                }
                val needsImageFs = container != null && !SteamService.isImageFsInstalled(context)
                // XServerScreen sets appVersion after the first wine boot; empty = prefix never extracted.
                val needsPrefix = container != null && container.getExtra("appVersion").isEmpty()

                if (needsImageFs || needsPrefix) {
                    val message = when {
                        needsImageFs && needsPrefix -> R.string.steam_imagefs_open_container_message_full
                        needsImageFs -> R.string.steam_imagefs_open_container_message_imagefs_only
                        else -> R.string.steam_imagefs_open_container_message_prefix_only
                    }
                    showInstallDialog(
                        gameId,
                        MessageDialogState(
                            visible = true,
                            type = DialogType.INSTALL_IMAGEFS_FOR_OPEN_CONTAINER,
                            title = context.getString(R.string.steam_imagefs_open_container_title),
                            message = context.getString(message),
                            confirmBtnText = context.getString(R.string.proceed),
                            dismissBtnText = context.getString(R.string.cancel),
                        ),
                    )
                } else {
                    onRunContainerClick(context, libraryItem, onClickPlay)
                }
            } },
        )
    }

    override fun supportsSaveTransfer(libraryItem: LibraryItem): Boolean {
        return libraryItem.gameSource == app.gamenative.data.GameSource.STEAM
    }

    override suspend fun resolveSaveBackupTarget(context: Context, libraryItem: LibraryItem): SaveBackupTarget? {
        if (libraryItem.gameSource != GameSource.STEAM) return null
        val gameId = libraryItem.gameId
        val provider = withContext(Dispatchers.IO) {
            val container = if (ContainerUtils.hasContainer(context, libraryItem.appId)) {
                ContainerUtils.getContainer(context, libraryItem.appId)
            } else {
                null
            }
            val gameDir = File(getAppDirPath(gameId))
            when {
                container?.isLaunchHeadlessSteam == true && EaLaunchSupport.isEaTitle(gameId, gameDir) ->
                    CloudSaveBackupManager.PROVIDER_EA
                container != null && (container.isLaunchHeadlessSteam || container.isLaunchBionicSteam) &&
                    RockstarLaunchSupport.isRockstarTitle(gameDir) ->
                    CloudSaveBackupManager.PROVIDER_ROCKSTAR
                container != null && UbisoftLaunchSupport.servesLaunch(container, gameDir) ->
                    CloudSaveBackupManager.PROVIDER_UBISOFT
                else -> CloudSaveBackupManager.PROVIDER_STEAM
            }
        }
        return SaveBackupTarget(provider, gameId.toString())
    }

    override fun isGameRunningForSaveRestore(libraryItem: LibraryItem): Boolean =
        super.isGameRunningForSaveRestore(libraryItem) || ActiveGameRegistry.get()?.appId == libraryItem.gameId

    override val supportsAchievements: Boolean = true

    override suspend fun fetchAchievements(libraryItem: LibraryItem): List<Achievement>? =
        withContext(Dispatchers.IO) { SteamService.fetchAchievementsForDisplay(getGameId(libraryItem)) }

    // Stats need a logged-on session, so a page opened before sign-in finds nothing.
    @Composable
    override fun achievementsReadyKey(): Any {
        var logons by remember { mutableIntStateOf(0) }
        DisposableEffect(true) {
            val onLogonEnded: (SteamEvent.LogonEnded) -> Unit = { event ->
                if (event.loginResult == LoginResult.Success) logons++
            }

            PluviaApp.events.on<SteamEvent.LogonEnded, Unit>(onLogonEnded)

            onDispose {
                PluviaApp.events.off<SteamEvent.LogonEnded, Unit>(onLogonEnded)
            }
        }
        return logons
    }

    override suspend fun exportSaves(
        context: Context,
        libraryItem: LibraryItem,
        uri: Uri,
    ): Boolean {
        val container = withContext(Dispatchers.IO) { ContainerUtils.getOrCreateContainer(context, libraryItem.appId) }
        return SteamSaveTransfer.exportSaves(context, container, libraryItem.gameId, uri)
    }

    override suspend fun importSaves(
        context: Context,
        libraryItem: LibraryItem,
        uri: Uri,
    ): Boolean {
        val container = withContext(Dispatchers.IO) { ContainerUtils.getOrCreateContainer(context, libraryItem.appId) }
        return SteamSaveTransfer.importSaves(context, container, libraryItem.gameId, uri)
    }

    @Composable
    override fun getSourceSpecificMenuOptions(
        context: Context,
        libraryItem: LibraryItem,
        onEditContainer: () -> Unit,
        onBack: () -> Unit,
        onClickPlay: (Boolean) -> Unit,
        isInstalled: Boolean,
    ): List<AppMenuOption> {
        val gameId = libraryItem.gameId
        val appId = libraryItem.appId
        val loadedAppName by produceState<String?>(null, gameId) {
            value = withContext(Dispatchers.IO) { SteamService.getAppInfoOf(gameId)?.name }
        }
        val downloadingDao = SteamService.instance?.downloadingAppInfoDao
        val observedDownloading by remember(gameId, downloadingDao) {
            downloadingDao?.observeIsDownloading(gameId) ?: flowOf(false)
        }.collectAsState(initial = null)
        val appName = loadedAppName ?: return emptyList()
        val isDownloadInProgress = observedDownloading ?: return emptyList()
        val scope = rememberCoroutineScope()
        val familyGroupId by SteamService.familyGroupIdFlow.collectAsState()
        val familyPreferredCopyDataVersion by SteamService.familyPreferredCopyDataVersion.collectAsState()
        var showPreferredCopyMenuOption by remember(gameId) { mutableStateOf(false) }
        LaunchedEffect(gameId, familyGroupId, familyPreferredCopyDataVersion) {
            showPreferredCopyMenuOption = withContext(Dispatchers.IO) {
                SteamService.hasMultiplePreferredCopyOptions(gameId)
            }
        }

        val options = mutableListOf<AppMenuOption>(
            AppMenuOption(
                AppOptionMenuType.BrowseOnlineSaves,
                onClick = {
                    val browserIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://store.steampowered.com/account/remotestorageapp/?appid=$gameId"),
                    )
                    context.startActivity(browserIntent)
                },
            ),
            AppMenuOption(
                AppOptionMenuType.ChangeBranch,
                onClick = {
                    showBranchDialog(gameId)
                },
            ),
        )

        if (!isInstalled || isDownloadInProgress) {
            return options
        }

        // Steam-specific options that only make sense once the game is installed.
        options += listOf(
            AppMenuOption(
                AppOptionMenuType.ResetDrm,
                onClick = {
                    MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_REPLACED)
                    MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_RESTORED)
                    MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_COLDCLIENT_USED)
                    if (ContainerUtils.hasContainer(context, appId)) {
                        val container = ContainerUtils.getContainer(context, appId)
                        container.isNeedsUnpacking = true
                        container.saveData()
                    }
                },
            ),
            AppMenuOption(
                AppOptionMenuType.ManageGameContent,
                onClick = {
                    showGameManagerDialog(
                        gameId,
                        GameManagerDialogState(
                            visible = true,
                        )
                    )
                }
            ),
            AppMenuOption(
                AppOptionMenuType.ManageWorkshop,
                onClick = {
                    showWorkshopDialog(gameId)
                }
            ),
            AppMenuOption(
                AppOptionMenuType.VerifyFiles,
                onClick = {
                    // Show confirmation dialog before verifying
                    setPendingUpdateVerifyOperation(gameId, AppOptionMenuType.VerifyFiles)
                    showInstallDialog(
                        gameId,
                        MessageDialogState(
                            visible = true,
                            type = DialogType.UPDATE_VERIFY_CONFIRM,
                            title = context.getString(R.string.steam_verify_files_title),
                            message = context.getString(R.string.steam_verify_files_message),
                            confirmBtnText = context.getString(R.string.steam_continue),
                            dismissBtnText = context.getString(R.string.cancel),
                        ),
                    )
                },
            ),
            AppMenuOption(
                AppOptionMenuType.Update,
                onClick = {
                    // Show confirmation dialog before updating
                    setPendingUpdateVerifyOperation(gameId, AppOptionMenuType.Update)
                    showInstallDialog(
                        gameId,
                        MessageDialogState(
                            visible = true,
                            type = DialogType.UPDATE_VERIFY_CONFIRM,
                            title = context.getString(R.string.steam_update_title),
                            message = context.getString(R.string.steam_update_message),
                            confirmBtnText = context.getString(R.string.steam_continue),
                            dismissBtnText = context.getString(R.string.cancel),
                        ),
                    )
                },
            ),
        )

        if (showPreferredCopyMenuOption) {
            options += AppMenuOption(
                AppOptionMenuType.ChangePreferredCopy,
                onClick = { showPreferredCopyDialog(gameId) },
            )
        }

        options += listOf(
            AppMenuOption(
                AppOptionMenuType.ForceCloudSync,
                onClick = {
                    if (PrefManager.usageAnalyticsEnabled) {
                        PostHog.capture(
                            event = "cloud_sync_forced",
                            properties = mapOf("game_name" to appName),
                        )
                    }
                    CoroutineScope(Dispatchers.IO).launch {
                        SnackbarManager.show(context.getString(R.string.library_cloud_sync_starting))

                        val steamId = SteamService.userSteamId
                        if (steamId == null) {
                            SnackbarManager.show(context.getString(R.string.steam_not_logged_in))
                            return@launch
                        }

                        val container = try {
                            ContainerUtils.getOrCreateContainer(context, appId)
                        } catch (e: ContainerUtils.ContainerCreationException) {
                            Timber.e(e, "Could not create the container for $appId")
                            SnackbarManager.show(context.getString(R.string.container_create_failed_title))
                            return@launch
                        }

                        val prefixToPath: (String) -> String = { prefix ->
                            PathType.from(prefix).toAbsPath(container, gameId, steamId.accountID)
                        }
                        val syncResult = SteamService.forceSyncUserFiles(
                            appId = gameId,
                            prefixToPath = prefixToPath,
                        ).await()

                        when (syncResult.syncResult) {
                            SyncResult.Success -> {
                                SnackbarManager.show(context.getString(R.string.library_cloud_sync_success))
                            }

                            SyncResult.UpToDate -> {
                                SnackbarManager.show(context.getString(R.string.library_cloud_sync_up_to_date))
                            }

                            else -> {
                                SnackbarManager.show(
                                    context.getString(
                                        R.string.library_cloud_sync_error,
                                        syncResult.syncResult,
                                    ),
                                )
                            }
                        }
                    }
                },
            ),
        )

        return options
    }

    override fun loadContainerData(context: Context, libraryItem: LibraryItem): ContainerData {
        val container = ContainerUtils.getOrCreateContainer(context, libraryItem.appId)
        return ContainerUtils.toContainerData(container)
    }

    override fun saveContainerConfig(context: Context, libraryItem: LibraryItem, config: ContainerData) {
        val container = getContainer(context, libraryItem.appId)
        ContainerUtils.applyToContainer(context, libraryItem.appId, config)

        if (container.language != config.language) {
            CoroutineScope(Dispatchers.IO).launch {
                SteamService.downloadApp(libraryItem.gameId, SteamDownloadMode.UPDATE)
            }
        }
    }

    override fun supportsContainerConfig(): Boolean = true

    override fun getExportFileExtension(): String = ".steam"

    @Composable
    override fun AdditionalDialogs(
        libraryItem: LibraryItem,
        onDismiss: () -> Unit,
        onEditContainer: () -> Unit,
        onBack: () -> Unit,
        onClickPlay: (Boolean) -> Unit,
    ) {
        val context = LocalContext.current
        val gameId = libraryItem.gameId
        val appInfo by produceState<SteamApp?>(null, libraryItem.appId) {
            value = withContext(Dispatchers.IO) { SteamService.getAppInfoOf(gameId) }
        }

        // Track uninstall dialog state
        var showUninstallDialog by remember { mutableStateOf(shouldShowUninstallDialog(libraryItem.appId)) }

        LaunchedEffect(libraryItem.appId) {
            snapshotFlow { shouldShowUninstallDialog(libraryItem.appId) }
                .collect { shouldShow ->
                    showUninstallDialog = shouldShow
                }
        }

        // Track install dialog state
        var installDialogState by remember(gameId) {
            mutableStateOf(getInstallDialogState(gameId) ?: MessageDialogState(false))
        }

        LaunchedEffect(gameId) {
            snapshotFlow { getInstallDialogState(gameId) }
                .collect { state ->
                    installDialogState = state ?: MessageDialogState(false)
                }
        }

        var gameManagerDialogState by remember(gameId) {
            mutableStateOf(getGameManagerDialogState(gameId) ?: GameManagerDialogState(false))
        }

        LaunchedEffect(gameId) {
            snapshotFlow { getGameManagerDialogState(gameId) }
                .collect { state ->
                    gameManagerDialogState = state ?: GameManagerDialogState(false)
                }
        }

        // Migration state
        val scope = rememberCoroutineScope()
        var showMoveDialog by remember { mutableStateOf(false) }
        var current by remember { mutableStateOf("") }
        var progress by remember { mutableFloatStateOf(0f) }
        var moved by remember { mutableIntStateOf(0) }
        var total by remember { mutableIntStateOf(0) }
        val oldGamesDirectory = remember {
            Paths.get(SteamService.defaultAppInstallPath).pathString
        }
        // Modern flavor uses an app-scoped external install path that needs no permission.
        // Legacy keeps its existing MANAGE_EXTERNAL_STORAGE / runtime perm flow.
        val initialStoragePermissionGranted = remember {
            when {
                BuildConfig.MODERN_ANDROID -> true
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
                else -> {
                    val writePermissionGranted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    ) == PackageManager.PERMISSION_GRANTED
                    val readPermissionGranted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                    ) == PackageManager.PERMISSION_GRANTED
                    writePermissionGranted && readPermissionGranted
                }
            }
        }
        var hasStoragePermission by remember { mutableStateOf(initialStoragePermissionGranted) }
        var installSizeInfo by remember(gameId) { mutableStateOf<InstallSizeInfo?>(null) }

        // Permission launcher for game migration
        val permissionMovingInternalLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions(),
            onResult = { permission ->
                scope.launch {
                    showMoveDialog = true
                    StorageUtils.moveGamesFromOldPath(
                        Paths.get(Environment.getExternalStorageDirectory().absolutePath, "GameNative", "Steam").pathString,
                        oldGamesDirectory,
                        onProgressUpdate = { currentFile, fileProgress, movedFiles, totalFiles ->
                            current = currentFile
                            progress = fileProgress
                            moved = movedFiles
                            total = totalFiles
                        },
                        onComplete = {
                            showMoveDialog = false
                        },
                    )
                }
            },
        )

        // Launcher for MANAGE_EXTERNAL_STORAGE settings (API 30+)
        val manageStorageLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val granted = Environment.isExternalStorageManager()
                hasStoragePermission = granted
                if (!granted) {
                    SnackbarManager.show(context.getString(R.string.steam_storage_permission_required))
                    hideInstallDialog(gameId)
                    hideGameManagerDialog(gameId)
                }
            }
        }

        // Permission launcher for storage permissions (pre-API 30)
        val permissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions(),
        ) { permissions ->
            val writePermissionGranted = permissions[Manifest.permission.WRITE_EXTERNAL_STORAGE] ?: false
            val readPermissionGranted = permissions[Manifest.permission.READ_EXTERNAL_STORAGE] ?: false
            val granted = writePermissionGranted && readPermissionGranted
            hasStoragePermission = granted
            if (!granted) {
                // Permissions denied
                SnackbarManager.show(context.getString(R.string.steam_storage_permission_required))
                hideInstallDialog(gameId)
                hideGameManagerDialog(gameId)
            }
        }

        LaunchedEffect(gameId, hasStoragePermission) {
            if (!hasStoragePermission) {
                installSizeInfo = null
                return@LaunchedEffect
            }
            try {
                val info = withContext(Dispatchers.IO) {
                    val container = ContainerManager(context).getContainerById("STEAM_$gameId")
                    val language = container?.language ?: PrefManager.containerLanguage
                    val depots = SteamService.getDownloadableDepots(gameId, language)
                    Timber.i("There are ${depots.size} depots belonging to ${libraryItem.appId}")
                    val branch = SteamService.getInstalledApp(gameId)?.branch ?: "public"
                    val availableBytes = StorageUtils.getAvailableSpaceForUncreatedPath(SteamService.getAppDirPath(gameId))
                    val downloadBytes = depots.values.sumOf {
                        SteamUtils.getDownloadBytes(it.manifests[branch])
                    }
                    val installBytes = depots.values.sumOf { it.manifests[branch]?.size ?: 0 }
                    InstallSizeInfo(
                        downloadSize = StorageUtils.formatBinarySize(downloadBytes),
                        installSize = StorageUtils.formatBinarySize(installBytes),
                        availableSpace = StorageUtils.formatBinarySize(availableBytes),
                        installBytes = installBytes,
                        availableBytes = availableBytes,
                    )
                }
                installSizeInfo = info
            } catch (e: Exception) {
                Timber.e(e, "Failed to calculate install sizes for gameId=$gameId")
                installSizeInfo = null
            }
        }

        LaunchedEffect(installDialogState.visible, installDialogState.type, hasStoragePermission, installSizeInfo) {
            if (!installDialogState.visible) return@LaunchedEffect
            if (installDialogState.type != DialogType.INSTALL_APP_PENDING) return@LaunchedEffect

            if (!hasStoragePermission) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    manageStorageLauncher.launch(intent)
                } else {
                    permissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.READ_EXTERNAL_STORAGE,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        ),
                    )
                }
            } else {
                val info = installSizeInfo ?: return@LaunchedEffect
                val state = if (info.availableBytes < info.installBytes) {
                    buildNotEnoughSpaceState(context, info)
                } else {
                    buildInstallPromptState(context, info)
                }
                showInstallDialog(gameId, state)
            }
        }

        LaunchedEffect(gameManagerDialogState.visible, hasStoragePermission) {
            if (!gameManagerDialogState.visible) return@LaunchedEffect
            if (!hasStoragePermission) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    manageStorageLauncher.launch(intent)
                } else {
                    permissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.READ_EXTERNAL_STORAGE,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        ),
                    )
                }
            }
        }

        // Install dialog (INSTALL_APP, NOT_ENOUGH_SPACE, CANCEL_APP_DOWNLOAD)
        if (installDialogState.visible) {
            val onDismissRequest: (() -> Unit)? = {
                hideInstallDialog(gameId)
            }
            val onDismissClick: (() -> Unit)? = {
                hideInstallDialog(gameId)
            }
            val onConfirmClick: (() -> Unit)? = when (installDialogState.type) {
                DialogType.INSTALL_APP_PENDING -> null

                DialogType.INSTALL_APP -> {
                    {
                        PostHog.capture(
                            event = "game_install_started",
                            properties = mapOf("game_name" to (appInfo?.name ?: "")) +
                                ConversionTracker.campaignAttribution(gameId),
                        )
                        hideInstallDialog(gameId)
                        CoroutineScope(Dispatchers.IO).launch {
                            // UPDATE, not INSTALL: this dialog confirms an install, but the run
                            // must re-hash any leftover files and re-check every depot (INSTALL
                            // skips depots the app already records as downloaded, which would
                            // leave a half-broken install half-broken).
                            SteamService.downloadApp(gameId, SteamDownloadMode.UPDATE)
                        }
                    }
                }

                DialogType.NOT_ENOUGH_SPACE -> {
                    {
                        hideInstallDialog(gameId)
                    }
                }

                DialogType.CANCEL_APP_DOWNLOAD -> {
                    {
                        PostHog.capture(
                            event = "game_install_cancelled",
                            properties = mapOf("game_name" to (appInfo?.name ?: "")),
                        )
                        val downloadInfo = SteamService.getAppDownloadInfo(gameId)
                        downloadInfo?.cancel()
                        SteamService.workshopPausedApps.remove(gameId)
                        hideInstallDialog(gameId)
                        showDeletingDialog = true
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                if (SteamService.isAppInstalled(gameId)) {
                                    SteamService.cancelDownloadKeepingGame(gameId)
                                } else {
                                    SteamService.deleteApp(gameId)
                                }
                                DownloadService.invalidateCache()
                                PluviaApp.events.emit(AndroidEvent.LibraryInstallStatusChanged(gameId, GameSource.STEAM))
                            } finally {
                                withContext(NonCancellable + Dispatchers.Main) {
                                    showDeletingDialog = false
                                }
                            }
                        }
                    }
                }

                DialogType.UPDATE_VERIFY_CONFIRM -> {
                    {
                        hideInstallDialog(gameId)
                        val operation = getPendingUpdateVerifyOperation(gameId)
                        setPendingUpdateVerifyOperation(gameId, null)

                        if (operation != null) {
                            CoroutineScope(Dispatchers.IO).launch {
                                val container = try {
                                    ContainerUtils.getOrCreateContainer(context, libraryItem.appId)
                                } catch (e: ContainerUtils.ContainerCreationException) {
                                    Timber.e(e, "Could not create the container for ${libraryItem.appId}")
                                    SnackbarManager.show(context.getString(R.string.container_create_failed_title))
                                    return@launch
                                }
                                // "Verify Files" repairs the installed build (pinned to the
                                // manifest this app recorded as installed); "Update" fetches the
                                // current one. Both used to run the same update-all path, so
                                // verifying silently upgraded the game.
                                val mode = if (operation == AppOptionMenuType.VerifyFiles) {
                                    SteamDownloadMode.VERIFY
                                } else {
                                    SteamDownloadMode.UPDATE
                                }
                                val downloadInfo = SteamService.downloadApp(gameId, mode)
                                MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_REPLACED)
                                MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_RESTORED)
                                MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_COLDCLIENT_USED)

                                if (operation == AppOptionMenuType.VerifyFiles) {
                                    MarkerUtils.clearInstalledPrerequisiteMarkers(getAppDirPath(gameId))
                                    val steamId = SteamService.userSteamId
                                    if (steamId != null) {
                                        val prefixToPath: (String) -> String = { prefix ->
                                            PathType.from(prefix).toAbsPath(container, gameId, steamId.accountID)
                                        }
                                        SteamService.forceSyncUserFiles(
                                            appId = gameId,
                                            prefixToPath = prefixToPath,
                                            overrideLocalChangeNumber = -1,
                                        ).await()
                                    } else {
                                        SnackbarManager.show(context.getString(R.string.steam_not_logged_in))
                                    }
                                }

                                container.isNeedsUnpacking = true
                                container.saveData()
                            }
                        }
                    }
                }

                DialogType.INSTALL_IMAGEFS -> {
                    {
                        hideInstallDialog(gameId)
                        // Install ImageFS with loading progress
                        // Note: This should ideally show a loading dialog, but for now we'll do it in the background
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                val container = ContainerUtils.getOrCreateContainer(context, libraryItem.appId)
                                val variant = container.containerVariant

                                if (!SteamService.isImageFsInstallable(context, variant)) {
                                    SteamService.downloadImageFs(
                                        onDownloadProgress = { /* TODO: Update loading dialog progress */ },
                                        this,
                                        variant = variant,
                                        context = context,
                                    ).await()
                                }
                                if (!SteamService.isImageFsInstalled(context)) {
                                    withContext(Dispatchers.Main) {
                                        SplitCompat.install(context)
                                    }
                                    ImageFsInstaller.installIfNeededFuture(context, context.assets, container) { progress ->
                                        // TODO: Update loading dialog progress
                                    }.get()
                                }
                                // After installation, trigger container edit
                                SnackbarManager.show(context.getString(R.string.steam_imagefs_installed))
                            } catch (e: Exception) {
                                SnackbarManager.show(
                                    context.getString(
                                        R.string.steam_imagefs_install_failed,
                                        e.message ?: "",
                                    ),
                                )
                            }
                        }
                    }
                }

                DialogType.INSTALL_IMAGEFS_FOR_OPEN_CONTAINER -> {
                    {
                        hideInstallDialog(gameId)
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                val container = ContainerUtils.getOrCreateContainer(context, libraryItem.appId)
                                installImageFsIfNeeded(context, container, this)
                                withContext(Dispatchers.Main) {
                                    onClickPlay(true)
                                }
                            } catch (e: Exception) {
                                SnackbarManager.show(
                                    context.getString(
                                        R.string.steam_imagefs_install_failed,
                                        e.message ?: "",
                                    ),
                                )
                            }
                        }
                    }
                }

                else -> null
            }

            MessageDialog(
                visible = installDialogState.visible,
                onDismissRequest = onDismissRequest,
                onConfirmClick = onConfirmClick,
                onDismissClick = onDismissClick,
                confirmBtnText = installDialogState.confirmBtnText,
                dismissBtnText = installDialogState.dismissBtnText,
                title = installDialogState.title,
                message = installDialogState.message,
                defaultFocus = installDialogState.type.defaultFocus,
            )
        }

        // Uninstall confirmation dialog
        if (showUninstallDialog) {
            // installed add-ons that run on this game stop working without it
            val dependentNames by produceState(emptyList<String>(), gameId) {
                value = withContext(Dispatchers.IO) {
                    val appDao = SteamService.instance?.appDao ?: return@withContext emptyList<String>()
                    val base = appDao.findApp(gameId) ?: return@withContext emptyList<String>()
                    appDao.findAppsRequiringApp(gameId)
                        .filter { BaseAppResolver.runsOn(it, base) && SteamService.isAppInstalled(it.id) }
                        .map { it.name.ifBlank { it.id.toString() } }
                }
            }
            ThemedAlertDialog(
                onDismissRequest = {
                    hideUninstallDialog(libraryItem.appId)
                },
                title = { Text(stringResource(R.string.steam_uninstall_game_title)) },
                text = {
                    val gameName = appInfo?.name ?: libraryItem.name
                    val confirmation = stringResource(R.string.steam_uninstall_confirmation_message, gameName)
                    Text(
                        text = if (dependentNames.isEmpty()) {
                            confirmation
                        } else {
                            confirmation + "\n\n" + stringResource(
                                R.string.base_game_uninstall_dependents,
                                gameName,
                                dependentNames.joinToString(", "),
                            )
                        },
                    )
                },
                confirmButton = {
                    RingTextButton(
                        onClick = {
                            hideUninstallDialog(libraryItem.appId)
                            showDeletingDialog = true

                            CoroutineScope(Dispatchers.IO).launch {
                                try {
                                    val installedAppInfo = getInstalledApp(libraryItem.gameId)
                                    val gameRootDir = getInstallPath(context, libraryItem)?.let(::File)

                                    val success = SteamService.deleteApp(gameId)
                                    DownloadService.invalidateCache()
                                    if (success) {
                                        cleanupNexusModsForApp(context, libraryItem, gameRootDir)
                                    }
                                    withContext(Dispatchers.Main) {
                                        ContainerUtils.deleteContainer(context, libraryItem.appId)
                                    }
                                    withContext(Dispatchers.Main) {
                                        if (success) {
                                            PluviaApp.events.emit(AndroidEvent.LibraryInstallStatusChanged(gameId, GameSource.STEAM))
                                            SnackbarManager.show(
                                                context.getString(
                                                    R.string.library_uninstall_success,
                                                    appInfo?.name ?: libraryItem.name,
                                                ),
                                            )
                                            PostHog.capture(
                                                event = "game_uninstalled",
                                                properties = mapOf("game_name" to (appInfo?.name ?: "")),
                                            )
                                        } else {
                                            SnackbarManager.show(context.getString(R.string.steam_uninstall_failed))
                                        }
                                    }

                                    // Back to home screen as the game is imported
                                    if (success && installedAppInfo?.isImported == true) {
                                        withContext(Dispatchers.Main) {
                                            onBack()
                                        }
                                    }
                                } finally {
                                    withContext(NonCancellable + Dispatchers.Main) {
                                        showDeletingDialog = false
                                    }
                                }
                            }
                        },
                    ) {
                        Text(stringResource(R.string.uninstall), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    RingTextButton(onClick = {
                        hideUninstallDialog(libraryItem.appId)
                    }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
                containerColor = PluviaTheme.dialogContainerColor,
                titleContentColor = PluviaTheme.dialogTitleColor,
                textContentColor = PluviaTheme.dialogTextColor,
            )
        }

        if (showMoveDialog) {
            GameMigrationDialog(
                progress = progress,
                currentFile = current,
                movedFiles = moved,
                totalFiles = total,
            )
        }

        // Deletion progress dialog
        if (showDeletingDialog) {
            LoadingDialog(
                visible = true,
                progress = -1f,
                message = stringResource(R.string.deleting),
            )
        }

        if (gameManagerDialogState.visible) {
            GameManagerDialog(
                visible = true,
                onGetDisplayInfo = { context ->
                    return@GameManagerDialog getGameDisplayInfo(context, libraryItem)
                },
                branch = gameManagerDialogState.branch,
                onInstall = { installVolume, dlcAppIds ->
                    val branch = gameManagerDialogState.branch
                        ?: SteamService.getInstalledApp(gameId)?.branch
                        ?: "public"
                    hideGameManagerDialog(gameId)

                    val installedApp = SteamService.getInstalledApp(gameId)
                    if (installedApp != null) {
                        MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_REPLACED)
                        MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_RESTORED)
                        MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_COLDCLIENT_USED)
                    }

                    PostHog.capture(
                        event = "game_install_started",
                        properties = mapOf("game_name" to (appInfo?.name ?: "")) +
                            ConversionTracker.campaignAttribution(gameId),
                    )
                    CoroutineScope(Dispatchers.IO).launch {
                        SteamService.downloadApp(
                            gameId,
                            dlcAppIds,
                            branch = branch,
                            mode = SteamDownloadMode.INSTALL,
                            target = installVolume ?: InstallTarget.Default,
                        )
                    }
                },
                onDismissRequest = {
                    hideGameManagerDialog(gameId)
                }
            )
        }

        var workshopDialogShown by remember(gameId) {
            mutableStateOf(isWorkshopDialogVisible(gameId))
        }
        LaunchedEffect(gameId) {
            snapshotFlow { isWorkshopDialogVisible(gameId) }
                .collect { workshopDialogShown = it }
        }

        if (workshopDialogShown) {
            val appDao = remember { SteamService.instance?.appDao }
            var currentEnabledIds by remember { mutableStateOf<Set<Long>?>(null) }

            // Load container for mod path override
            val containerId = "STEAM_$gameId"
            var workshopModPath by remember(gameId) { mutableStateOf("") }
            val wsGameRootDir = remember(gameId) {
                if (SteamService.isAppInstalled(gameId)) File(SteamService.getAppDirPath(gameId)) else null
            }
            val wsWinePrefix = remember(gameId) {
                runCatching {
                    val container = ContainerUtils.getContainer(context, containerId)
                    container.getRootDir()?.let { File(it, ".wine").absolutePath } ?: ""
                }.getOrDefault("")
            }

            LaunchedEffect(gameId) {
                val idsString = withContext(Dispatchers.IO) {
                    appDao?.getEnabledWorkshopItemIds(gameId)
                }
                currentEnabledIds = WorkshopManager.parseEnabledIds(idsString)
                // Load saved mod path override
                withContext(Dispatchers.IO) {
                    runCatching {
                        val container = ContainerUtils.getContainer(context, containerId)
                        workshopModPath = container.getExtra("workshopModPath", "")
                    }
                }
            }

            val loadedIds = currentEnabledIds
            if (loadedIds != null) {
                WorkshopManagerDialog(
                    visible = true,
                    currentEnabledIds = loadedIds,
                    workshopModPath = workshopModPath,
                    gameRootDir = wsGameRootDir,
                    winePrefix = wsWinePrefix,
                    onGetDisplayInfo = { context ->
                        return@WorkshopManagerDialog getGameDisplayInfo(context, libraryItem)
                    },
                    onSave = { enabledIds ->
                        hideWorkshopDialog(gameId)
                        val idsString = enabledIds.joinToString(",")
                        CoroutineScope(Dispatchers.IO).launch {
                            appDao?.updateWorkshopState(gameId, enabledIds.isNotEmpty(), idsString)
                            if (enabledIds.isNotEmpty()
                                && SteamService.isAppInstalled(gameId)
                                && NetworkMonitor.hasInternet.value
                            ) {
                                WorkshopManager.startWorkshopDownload(gameId, enabledIds, context)
                            } else if (enabledIds.isEmpty() && SteamService.isAppInstalled(gameId)) {
                                // User deselected all mods — remove downloaded files and symlinks
                                val gameRootDir = File(SteamService.getAppDirPath(gameId))
                                val gameName = SteamService.getAppInfoOf(gameId)?.name ?: ""
                                WorkshopManager.deleteWorkshopMods(
                                    context = context,
                                    containerId = gameId.toString(),
                                    gameRootDir = gameRootDir,
                                    gameName = gameName,
                                )
                            }
                        }
                    },
                    onModPathChanged = { newPath ->
                        workshopModPath = newPath
                        CoroutineScope(Dispatchers.IO).launch {
                            runCatching {
                                val container = ContainerUtils.getContainer(context, containerId)
                                container.putExtra("workshopModPath", if (newPath.isEmpty()) null else newPath)
                                container.saveData()
                                Timber.tag("Workshop").i("Workshop mod path override set to: '$newPath' for gameId=$gameId")
                            }
                        }
                    },
                    onDismissRequest = {
                        hideWorkshopDialog(gameId)
                    }
                )
            }
        }

        // Branch change dialog
        var showBranchDialogState by remember(gameId) {
            mutableStateOf(shouldShowBranchDialog(gameId))
        }
        LaunchedEffect(gameId) {
            snapshotFlow { shouldShowBranchDialog(gameId) }
                .collect { showBranchDialogState = it }
        }

        if (showBranchDialogState) {
            val publicBranches = remember(gameId, appInfo) {
                appInfo?.branches
                    ?.filter { (_, info) -> !info.pwdRequired }
                    ?.keys
                    ?.sorted()
                    .orEmpty()
            }
            var steamUnlockedBranchNames by remember(gameId) { mutableStateOf<List<String>>(emptyList()) }
            LaunchedEffect(gameId) {
                steamUnlockedBranchNames = SteamService.getSteamUnlockedBranches(gameId).map { it.branchName }
            }
            val availableBranches = remember(publicBranches, steamUnlockedBranchNames) {
                (publicBranches + steamUnlockedBranchNames).distinct().sorted()
            }
            val currentBranch = remember(gameId) {
                SteamService.getInstalledApp(gameId)?.branch ?: "public"
            }
            SteamChangeBranchDialog(
                availableBranches = availableBranches,
                currentBranch = currentBranch,
                onCheckPassword = { password ->
                    val result = SteamService.checkPrivateBranchPassword(gameId, password)
                    if (result.isNotEmpty()) {
                        val branches = SteamService.getSteamUnlockedBranches(gameId).map { it.branchName }
                        steamUnlockedBranchNames = branches
                        branches
                    } else {
                        emptyList()
                    }
                },
                onConfirm = { selectedBranch ->
                    hideBranchDialog(gameId)
                    if (SteamService.getInstalledApp(gameId) == null) {
                        showGameManagerDialog(
                            gameId,
                            GameManagerDialogState(visible = true, branch = selectedBranch),
                        )
                    } else {
                        MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_REPLACED)
                        MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_DLL_RESTORED)
                        MarkerUtils.removeMarker(getAppDirPath(gameId), Marker.STEAM_COLDCLIENT_USED)
                        CoroutineScope(Dispatchers.IO).launch {
                            val container = try {
                                ContainerUtils.getOrCreateContainer(context, libraryItem.appId)
                            } catch (e: ContainerUtils.ContainerCreationException) {
                                Timber.e(e, "Could not create the container for ${libraryItem.appId}")
                                SnackbarManager.show(context.getString(R.string.container_create_failed_title))
                                return@launch
                            }
                            val dlcAppIds = SteamService.getInstalledApp(gameId)
                                ?.dlcDepots.orEmpty()
                            // Switching branch: take that branch's CURRENT manifests (an update
                            // against the newly selected branch), not the installed build's.
                            SteamService.downloadApp(
                                gameId,
                                dlcAppIds,
                                branch = selectedBranch,
                                mode = SteamDownloadMode.UPDATE,
                            )
                            container.isNeedsUnpacking = true
                            container.saveData()
                        }
                    }
                },
                onDismissRequest = { hideBranchDialog(gameId) },
            )
        }

        // Preferred family copy dialog
        var showPreferredCopyDialogState by remember(gameId) {
            mutableStateOf(shouldShowPreferredCopyDialog(gameId))
        }
        LaunchedEffect(gameId) {
            snapshotFlow { shouldShowPreferredCopyDialog(gameId) }
                .collect { showPreferredCopyDialogState = it }
        }

        if (showPreferredCopyDialogState) {
            var options by remember(gameId) { mutableStateOf<List<PreferredCopyOption>>(emptyList()) }
            var current by remember(gameId) { mutableStateOf<PreferredCopyOption?>(null) }
            var isLoadingDlcCounts by remember(gameId) { mutableStateOf(true) }
            // Use AdditionalDialogs' scope (above), not a dialog-branch scope: hidePreferredCopyDialog
            // leaves this branch and would cancel save/rollback mid-flight after optimistic UI update.
            LaunchedEffect(gameId) {
                val (loaded, active) = withContext(Dispatchers.IO) {
                    val options = SteamService.getPreferredCopyOptions(gameId)
                    options to SteamService.selectActivePreferredCopy(gameId, options)
                }
                if (loaded.isEmpty()) {
                    hidePreferredCopyDialog(gameId)
                    return@LaunchedEffect
                }
                options = loaded
                current = active
                // Always refresh catalog + Family shared-library ownership before treating
                // DLC counts as final (provisional 0/low counts previously skipped this).
                isLoadingDlcCounts = true
                val withCounts = withContext(Dispatchers.IO) {
                    SteamService.ensurePreferredCopyDlcCounts(gameId, loaded)
                }
                options = withCounts
                current = SteamService.selectActivePreferredCopy(gameId, withCounts)
                isLoadingDlcCounts = false
            }
            if (options.isNotEmpty()) {
                SteamPreferredCopyDialog(
                    options = options,
                    currentLenderSteamId = current?.lenderSteamId,
                    isLoadingDlcCounts = isLoadingDlcCounts,
                    onConfirm = { lenderSteamId ->
                        hidePreferredCopyDialog(gameId)
                        val selected = options.firstOrNull { it.lenderSteamId == lenderSteamId }
                        // Update Play-button status immediately; do not wait for a reload cycle.
                        if (selected != null) {
                            setPreferredCopyUi(
                                gameId,
                                PreferredCopyUiState(
                                    isLoading = false,
                                    showChange = options.size >= 2,
                                    statusText = preferredCopyStatusTextFor(
                                        context,
                                        selected,
                                        hasMultiple = options.size >= 2,
                                    ),
                                ),
                            )
                        }
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                SteamService.setPreferredCopy(gameId, lenderSteamId)
                            }
                            if (!ok) {
                                // Revert to server/local selection if the RPC failed.
                                val (hasMultiple, active) = withContext(Dispatchers.IO) {
                                    val refreshed = SteamService.getPreferredCopyOptions(gameId)
                                    (refreshed.size >= 2) to
                                        SteamService.selectActivePreferredCopy(gameId, refreshed)
                                }
                                setPreferredCopyUi(
                                    gameId,
                                    PreferredCopyUiState(
                                        isLoading = false,
                                        showChange = hasMultiple,
                                        statusText = preferredCopyStatusTextFor(
                                            context,
                                            active,
                                            hasMultiple,
                                        ),
                                    ),
                                )
                                SnackbarManager.show(context.getString(R.string.preferred_copy_failed))
                            }
                        }
                    },
                    onDismissRequest = { hidePreferredCopyDialog(gameId) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SteamChangeBranchDialog(
    availableBranches: List<String>,
    currentBranch: String,
    onCheckPassword: suspend (password: String) -> List<String>,
    onConfirm: (selectedBranch: String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var selectedBranch by remember { mutableStateOf(currentBranch) }
    var privateBranchPassword by remember { mutableStateOf("") }
    var privateBranchPasswordError by remember { mutableStateOf(false) }
    var privateBranchPasswordSuccess by remember { mutableStateOf(false) }
    var privateBranchPasswordChecking by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    ThemedAlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.change_branch)) },
        text = {
            var branchExpanded by remember { mutableStateOf(false) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = stringResource(R.string.change_branch_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(16.dp))
                ExposedDropdownMenuBox(
                    expanded = branchExpanded,
                    onExpandedChange = { branchExpanded = it },
                ) {
                    NoExtractOutlinedTextField(
                        value = selectedBranch,
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = branchExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                    )
                    MenuColorScope {
                    ThemedExposedDropdownMenu(
                        expanded = branchExpanded,
                        onDismissRequest = { branchExpanded = false },
                    ) {
                        availableBranches.forEach { branch ->
                            ThemedDropdownMenuItem(
                                text = { Text(branch) },
                                onClick = {
                                    selectedBranch = branch
                                    branchExpanded = false
                                },
                                colors = PluviaTheme.menuItemColors(),
                            )
                        }
                    }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                NoExtractOutlinedTextField(
                    value = privateBranchPassword,
                    onValueChange = {
                        privateBranchPassword = it
                        privateBranchPasswordError = false
                        privateBranchPasswordSuccess = false
                    },
                    label = { Text(stringResource(R.string.private_branch_password_hint)) },
                    singleLine = true,
                    isError = privateBranchPasswordError,
                    supportingText = when {
                        privateBranchPasswordError -> ({ Text(stringResource(R.string.private_branch_password_invalid)) })
                        privateBranchPasswordSuccess -> ({ Text(stringResource(R.string.private_branch_password_success)) })
                        else -> null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    enabled = privateBranchPassword.isNotBlank() && !privateBranchPasswordChecking,
                    onClick = {
                        privateBranchPasswordChecking = true
                        privateBranchPasswordError = false
                        privateBranchPasswordSuccess = false
                        coroutineScope.launch {
                            val result = onCheckPassword(privateBranchPassword)
                            if (result.isNotEmpty()) {
                                privateBranchPasswordSuccess = true
                            } else {
                                privateBranchPasswordError = true
                            }
                            privateBranchPasswordChecking = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.private_branch_password_check))
                }
            }
        },
        confirmButton = {
            RingTextButton(
                enabled = selectedBranch != currentBranch,
                onClick = { onConfirm(selectedBranch) },
            ) {
                Text(stringResource(R.string.install))
            }
        },
        dismissButton = {
            RingTextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.cancel))
            }
        },
        containerColor = PluviaTheme.dialogContainerColor,
        titleContentColor = PluviaTheme.dialogTitleColor,
        textContentColor = PluviaTheme.dialogTextColor,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SteamPreferredCopyDialog(
    options: List<PreferredCopyOption>,
    currentLenderSteamId: Long?,
    isLoadingDlcCounts: Boolean,
    onConfirm: (lenderSteamId: Long) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var selectedSteamId by remember {
        mutableStateOf(currentLenderSteamId ?: options.firstOrNull()?.lenderSteamId)
    }

    ThemedAlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.change_preferred_copy)) },
        text = {
            var expanded by remember { mutableStateOf(false) }
            val selectedOption = options.firstOrNull { it.lenderSteamId == selectedSteamId }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = stringResource(R.string.change_preferred_copy_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(16.dp))
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                ) {
                    val showSelectedSpinner = isLoadingDlcCounts
                    NoExtractOutlinedTextField(
                        value = selectedOption?.let {
                            preferredCopyOptionLabel(it, showDlcCount = !isLoadingDlcCounts)
                        }.orEmpty(),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (showSelectedSpinner) {
                                    CircularProgressIndicator(
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = PluviaTheme.progressColor,
                                    )
                                }
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                    )
                    MenuColorScope {
                    ThemedExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                    ) {
                        options.forEach { option ->
                            ThemedDropdownMenuItem(
                                text = {
                                    PreferredCopyOptionMenuRow(
                                        option = option,
                                        isLoadingDlcCount = isLoadingDlcCounts,
                                    )
                                },
                                onClick = {
                                    selectedSteamId = option.lenderSteamId
                                    expanded = false
                                },
                                colors = PluviaTheme.menuItemColors(),
                            )
                        }
                    }
                    }
                }
            }
        },
        confirmButton = {
            RingTextButton(
                enabled = selectedSteamId != null && selectedSteamId != currentLenderSteamId,
                onClick = { selectedSteamId?.let(onConfirm) },
            ) {
                Text(stringResource(R.string.preferred_copy_confirm))
            }
        },
        dismissButton = {
            RingTextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.cancel))
            }
        },
        containerColor = PluviaTheme.dialogContainerColor,
        titleContentColor = PluviaTheme.dialogTitleColor,
        textContentColor = PluviaTheme.dialogTextColor,
    )
}

@Composable
private fun PreferredCopyOptionMenuRow(
    option: PreferredCopyOption,
    isLoadingDlcCount: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = preferredCopyOptionLabel(option, showDlcCount = !isLoadingDlcCount),
            modifier = Modifier.weight(1f),
        )
        if (isLoadingDlcCount) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = PluviaTheme.progressColor,
            )
        }
    }
}

@Composable
private fun preferredCopyOptionLabel(
    option: PreferredCopyOption,
    showDlcCount: Boolean = true,
): String {
    val displayName = option.displayName.ifBlank {
        if (option.isSelf) {
            stringResource(R.string.default_user_name)
        } else {
            stringResource(R.string.preferred_copy_family_member)
        }
    }
    val base = if (option.isSelf) {
        stringResource(R.string.preferred_copy_your_label, displayName)
    } else {
        stringResource(R.string.preferred_copy_family_label, displayName)
    }
    return if (showDlcCount && option.ownedDlcCount != null) {
        stringResource(
            R.string.preferred_copy_label_with_dlc,
            base,
            stringResource(R.string.preferred_copy_dlc_count, option.ownedDlcCount),
        )
    } else {
        base
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Composable
private fun Preview_SteamChangeBranchDialog() {
    PluviaTheme {
        SteamChangeBranchDialog(
            availableBranches = listOf("beta", "experimental", "public"),
            currentBranch = "public",
            onCheckPassword = { emptyList() },
            onConfirm = {},
            onDismissRequest = {},
        )
    }
}
