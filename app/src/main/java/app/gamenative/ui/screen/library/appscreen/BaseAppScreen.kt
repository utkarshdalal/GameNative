package app.gamenative.ui.screen.library.appscreen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import app.gamenative.ui.component.RingTextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.isValidCommunityConfig
import app.gamenative.api.prepareCommunityConfigForApply
import app.gamenative.data.GameSource
import app.gamenative.data.CommunityCompatibilityClassifier
import app.gamenative.data.CommunityCompatibilitySummary
import app.gamenative.data.CommunityEvidenceTier
import app.gamenative.data.FavoritesManager
import app.gamenative.data.LibraryItem
import app.gamenative.data.StoreDetailsRepository
import app.gamenative.data.withoutTitleOnlyDescription
import app.gamenative.events.AndroidEvent
import app.gamenative.filedetect.GameFileDetection
import app.gamenative.mods.ModContainerResolver
import app.gamenative.neuralscale.NeuralScalePayload
import app.gamenative.mods.NexusModManager
import app.gamenative.html5.Html5OptInService
import app.gamenative.html5.host.Html5Routing
import app.gamenative.optimize.OptimizeController
import app.gamenative.ui.component.dialog.CommunityConfigsDialog
import app.gamenative.ui.component.dialog.CommunityHardwareScope
import app.gamenative.ui.component.dialog.ContainerConfigDialog
import app.gamenative.ui.component.dialog.Html5DialogOptions
import app.gamenative.ui.component.dialog.ExportFilesDialog
import app.gamenative.ui.component.dialog.ImportFilesDialog
import app.gamenative.ui.component.dialog.LoadingDialog
import app.gamenative.ui.component.dialog.MoveGameDriveDialog
import app.gamenative.ui.component.dialog.NexusModsDialog
import app.gamenative.ui.component.dialog.OptimizeDialog
import app.gamenative.ui.component.dialog.SaveBackupRestoreDialog
import app.gamenative.ui.component.dialog.dialogScrollKeys
import app.gamenative.ui.data.AppMenuOption
import app.gamenative.ui.data.Achievement
import app.gamenative.ui.data.GameDisplayInfo
import app.gamenative.ui.enums.AppOptionMenuType
import app.gamenative.ui.screen.library.GameMigrationDialog
import app.gamenative.ui.screen.library.components.toggleFavorite
import app.gamenative.ui.theme.DialogDefaultFocus
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedAlertDialog
import app.gamenative.ui.util.ContainerConfigTransfer
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.BestConfigService
import app.gamenative.utils.CloudSaveBackupManager
import app.gamenative.utils.ContainerStorageManager
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.DeviceGameStatsCache
import app.gamenative.utils.SessionReport
import app.gamenative.utils.DiagnosticsLog
import app.gamenative.utils.GameCompatibilityCache
import app.gamenative.utils.GameCompatibilityService
import app.gamenative.utils.GpuGameStatsCache
import app.gamenative.utils.ManifestInstaller
import app.gamenative.utils.createPinnedShortcut
import app.gamenative.store.StorePageLaunchResult
import app.gamenative.store.StorePageLauncher
import com.winlator.container.Container
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import com.winlator.container.ContainerData
import com.winlator.core.GPUInformation
import com.posthog.PostHog
import java.io.File
import kotlin.text.Charsets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Abstract base class for AppScreen implementations.
 * This defines the contract that all game source-specific screens must implement.
 */
data class KnownConfigInstallState(
    val visible: Boolean,
    val progress: Float,
    val label: String,
)

internal fun canShowUpdatePending(
    isInstalled: Boolean,
    isDownloading: Boolean,
): Boolean = isInstalled && !isDownloading

internal suspend fun installMissingComponentsForConfig(
    context: Context,
    gameId: Int,
    configJson: kotlinx.serialization.json.JsonObject,
    matchType: String,
    matchedGpu: String = "",
    preserveConfigValues: Boolean = false,
    reportInstalled: Boolean = true,
): Boolean {
    val missingRequests = BestConfigService.resolveMissingManifestInstallRequests(
        context = context,
        configJson = configJson,
        matchType = matchType,
        matchedGpu = matchedGpu,
        preserveConfigValues = preserveConfigValues,
    )
    if (missingRequests.isEmpty()) return true
    val parentContext = currentCoroutineContext()
    val progressJob = SupervisorJob(parentContext[Job])
    val progressScope = CoroutineScope(parentContext + progressJob)

    try {
        withContext(Dispatchers.Main.immediate) {
            BaseAppScreen.showKnownConfigInstallState(
                gameId,
                KnownConfigInstallState(
                    visible = true,
                    progress = -1f,
                    label = missingRequests.first().entry.name,
                ),
            )
        }

        for (request in missingRequests) {
            val label = request.entry.id
            withContext(Dispatchers.Main.immediate) {
                BaseAppScreen.showKnownConfigInstallState(
                    gameId,
                    KnownConfigInstallState(
                        visible = true,
                        progress = -1f,
                        label = label,
                    ),
                )
            }
            val result = ManifestInstaller.installManifestEntry(
                context = context,
                entry = request.entry,
                isDriver = request.isDriver,
                contentType = request.contentType,
                onProgress = { progress ->
                    val clamped = progress.coerceIn(0f, 1f)
                    progressScope.launch(Dispatchers.Main.immediate) {
                        BaseAppScreen.showKnownConfigInstallState(
                            gameId,
                            KnownConfigInstallState(
                                visible = true,
                                progress = clamped,
                                label = label,
                            ),
                        )
                    }
                },
            )
            if (!result.success || reportInstalled) SnackbarManager.show(result.message)
            if (!result.success) return false
        }
        return true
    } finally {
        progressJob.cancel()
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            BaseAppScreen.hideKnownConfigInstallState(gameId)
        }
    }
}

abstract class BaseAppScreen {
    companion object {
        private const val WINDOWS_VR_ENABLED_EXTRA = "windowsVrEnabled"
        private val installDialogStates = mutableStateMapOf<String, app.gamenative.ui.component.dialog.state.MessageDialogState>()
        private val exportConfigRequests = mutableStateMapOf<String, Boolean>()
        private val importConfigRequests = mutableStateMapOf<String, Boolean>()
        private val exportSavesRequests = mutableStateMapOf<String, Boolean>()
        private val importSavesRequests = mutableStateMapOf<String, Boolean>()
        private val restoreSaveBackupRequests = mutableStateMapOf<String, Boolean>()
        private val optimizeRequests = mutableStateMapOf<String, Boolean>()
        private var saveBackupsRevision by mutableIntStateOf(0)
        private val importFilesRequests = mutableStateMapOf<String, Boolean>()

        private data class MoveGameProgressState(
            val progress: Float,
            val currentFile: String,
            val movedFiles: Int,
            val totalFiles: Int,
        )

        private val moveGameDialogs = mutableStateSetOf<String>()
        private val moveGameProgress = mutableStateMapOf<String, MoveGameProgressState>()

        fun showMoveGameDialog(appId: String) {
            moveGameDialogs.add(appId)
        }

        fun clearMoveGameDialog(appId: String) {
            moveGameDialogs.remove(appId)
        }

        private fun shouldShowMoveGameDialog(appId: String): Boolean = appId in moveGameDialogs

        fun setMoveGameProgress(appId: String, progress: Float, currentFile: String, movedFiles: Int, totalFiles: Int) {
            moveGameProgress[appId] = MoveGameProgressState(progress, currentFile, movedFiles, totalFiles)
        }

        fun clearMoveGameProgress(appId: String) {
            moveGameProgress.remove(appId)
        }

        private fun getMoveGameProgress(appId: String): MoveGameProgressState? = moveGameProgress[appId]
        private val exportFilesRequests = mutableStateMapOf<String, Boolean>()
        private val manageModsRequests = mutableStateMapOf<String, Boolean>()
        private val communityConfigRequests = mutableStateMapOf<String, CommunityHardwareScope>()
        private val knownConfigInstallStates = mutableStateMapOf<Int, KnownConfigInstallState>()

        fun showInstallDialog(appId: String, state: app.gamenative.ui.component.dialog.state.MessageDialogState) {
            installDialogStates[appId] = state
        }

        fun hideInstallDialog(appId: String) {
            installDialogStates.remove(appId)
        }

        fun getInstallDialogState(appId: String): app.gamenative.ui.component.dialog.state.MessageDialogState? {
            return installDialogStates[appId]
        }

        fun requestExportConfig(appId: String) {
            exportConfigRequests[appId] = true
        }

        fun clearExportConfigRequest(appId: String) {
            exportConfigRequests.remove(appId)
        }

        fun shouldExportConfig(appId: String): Boolean {
            return exportConfigRequests[appId] == true
        }

        fun requestImportConfig(appId: String) {
            importConfigRequests[appId] = true
        }

        fun clearImportConfigRequest(appId: String) {
            importConfigRequests.remove(appId)
        }

        fun shouldImportConfig(appId: String): Boolean {
            return importConfigRequests[appId] == true
        }

        fun requestExportSaves(appId: String) {
            exportSavesRequests[appId] = true
        }

        fun clearExportSavesRequest(appId: String) {
            exportSavesRequests.remove(appId)
        }

        fun shouldExportSaves(appId: String): Boolean {
            return exportSavesRequests[appId] == true
        }

        fun requestImportSaves(appId: String) {
            importSavesRequests[appId] = true
        }

        fun clearImportSavesRequest(appId: String) {
            importSavesRequests.remove(appId)
        }

        fun shouldImportSaves(appId: String): Boolean {
            return importSavesRequests[appId] == true
        }

        fun requestOptimize(appId: String) {
            optimizeRequests[appId] = true
        }

        fun requestRestoreSaveBackup(appId: String) {
            restoreSaveBackupRequests[appId] = true
        }

        fun clearRestoreSaveBackupRequest(appId: String) {
            restoreSaveBackupRequests.remove(appId)
        }

        fun shouldRestoreSaveBackup(appId: String): Boolean {
            return restoreSaveBackupRequests[appId] == true
        }

        fun requestImportFiles(appId: String) {
            importFilesRequests[appId] = true
        }

        fun clearImportFilesRequest(appId: String) {
            importFilesRequests.remove(appId)
        }

        fun shouldImportFiles(appId: String): Boolean {
            return importFilesRequests[appId] == true
        }

        fun requestExportFiles(appId: String) {
            exportFilesRequests[appId] = true
        }

        fun clearExportFilesRequest(appId: String) {
            exportFilesRequests.remove(appId)
        }

        fun shouldExportFiles(appId: String): Boolean {
            return exportFilesRequests[appId] == true
        }

        fun requestManageMods(appId: String) {
            manageModsRequests[appId] = true
        }

        fun clearManageModsRequest(appId: String) {
            manageModsRequests.remove(appId)
        }

        fun shouldManageMods(appId: String): Boolean {
            return manageModsRequests[appId] == true
        }

        fun requestCommunityConfigs(
            appId: String,
            hardwareScope: CommunityHardwareScope = CommunityHardwareScope.CURRENT_DEVICE,
        ) {
            communityConfigRequests[appId] = hardwareScope
        }

        fun clearCommunityConfigsRequest(appId: String) {
            communityConfigRequests.remove(appId)
        }

        fun shouldBrowseCommunityConfigs(appId: String): Boolean {
            return communityConfigRequests.containsKey(appId)
        }

        fun communityConfigsHardwareScope(appId: String): CommunityHardwareScope {
            return communityConfigRequests[appId] ?: CommunityHardwareScope.CURRENT_DEVICE
        }

        // missing components that prevent config from being applied
        data class MissingComponentsState(
            val components: List<String>,
            val onApplyAnyway: (() -> Unit)? = null,
        )

        private val missingComponentsDialogStates = mutableStateMapOf<String, MissingComponentsState>()

        fun showMissingComponentsDialog(appId: String, components: List<String>, onApplyAnyway: (() -> Unit)? = null) {
            missingComponentsDialogStates[appId] = MissingComponentsState(components, onApplyAnyway)
        }

        fun hideMissingComponentsDialog(appId: String) {
            missingComponentsDialogStates.remove(appId)
        }

        fun getMissingComponentsState(appId: String): MissingComponentsState? {
            return missingComponentsDialogStates[appId]
        }

        fun showKnownConfigInstallState(gameId: Int, state: KnownConfigInstallState) {
            knownConfigInstallStates[gameId] = state
        }

        fun hideKnownConfigInstallState(gameId: Int) {
            knownConfigInstallStates.remove(gameId)
        }

        fun getKnownConfigInstallState(gameId: Int): KnownConfigInstallState? {
            return knownConfigInstallStates[gameId]
        }
    }

    /**
     * Get the game display information for rendering the UI.
     * This is called to get all the data needed for the common UI layout.
     */
    @Composable
    abstract fun getGameDisplayInfo(
        context: Context,
        libraryItem: LibraryItem,
    ): GameDisplayInfo

    /**
     * Check if the game is installed
     */
    abstract fun isInstalled(context: Context, libraryItem: LibraryItem): Boolean

    /**
     * Check if the game can be downloaded/installed
     */
    abstract fun isValidToDownload(context: Context, libraryItem: LibraryItem): Boolean

    /**
     * Check if the game is currently downloading
     */
    abstract fun isDownloading(context: Context, libraryItem: LibraryItem): Boolean

    /**
     * Get the current download progress (0.0 to 1.0)
     */
    abstract fun getDownloadProgress(context: Context, libraryItem: LibraryItem): Float

    /**
     * Check if there's a partial/incomplete download that can be resumed
     * Default implementation checks if progress is > 0 and < 1, but can be overridden
     * for more accurate detection (e.g., checking for marker files)
     */
    open fun hasPartialDownload(context: Context, libraryItem: LibraryItem): Boolean {
        val progress = getDownloadProgress(context, libraryItem)
        return progress > 0f && progress < 1f
    }

    /**
     * Check if a stale install record remains even though the game is not actually installed
     * (e.g. its files went missing after a storage switch). Such a record blocks reinstall
     * until it is cleaned up, so sources that can detect it should expose a delete action.
     */
    open fun hasLeftoverInstall(context: Context, libraryItem: LibraryItem): Boolean {
        return false
    }

    /**
     * Check if an update is pending (synchronous version, returns false by default)
     * Override isUpdatePendingSuspend for async checks
     */
    open fun isUpdatePending(context: Context, libraryItem: LibraryItem): Boolean {
        return false
    }

    /**
     * Check if an update is pending (suspend version for async checks)
     * Override this if you need to call suspend functions
     */
    open suspend fun isUpdatePendingSuspend(context: Context, libraryItem: LibraryItem): Boolean {
        return isUpdatePending(context, libraryItem)
    }

    /**
     * Handle the play/install button click
     */
    abstract fun onDownloadInstallClick(context: Context, libraryItem: LibraryItem, onClickPlay: (Boolean) -> Unit)

    /**
     * Handle pause/resume download click
     */
    abstract fun onPauseResumeClick(context: Context, libraryItem: LibraryItem)

    /**
     * Handle delete download click
     */
    abstract fun onDeleteDownloadClick(context: Context, libraryItem: LibraryItem)

    /**
     * Handle update click
     */
    abstract fun onUpdateClick(context: Context, libraryItem: LibraryItem)

    /**
     * Get the game name for shortcuts and dialogs
     */
    @Composable
    protected fun getGameName(context: Context, libraryItem: LibraryItem): String {
        // Use display info to get the name
        return getGameDisplayInfo(context, libraryItem).name
    }

    protected fun getGameSource(libraryItem: LibraryItem): GameSource {
        return libraryItem.gameSource
    }

    /**
     * Get the game ID for shortcuts depending on app type
     */
    protected fun getGameId(libraryItem: LibraryItem): Int {
        return libraryItem.gameId
    }

    /**
     * Get the icon URL for shortcuts (can be null)
     */
    @Composable
    protected fun getIconUrl(context: Context, libraryItem: LibraryItem): String? {
        return getGameDisplayInfo(context, libraryItem).iconUrl
    }

    /**
     * Get the file extension for exported frontend files (e.g., ".steam", ".game")
     * Must be overridden by subclasses to provide source-specific extension
     */
    abstract fun getExportFileExtension(): String

    /**
     * Get the game install path (non-composable version).
     * Returns the path to the game's installation directory, or null if not installed.
     * Must be implemented by subclasses to provide source-specific path resolution.
     */
    protected abstract fun getInstallPath(context: Context, libraryItem: LibraryItem): String?

    /**
     * Get Edit Container menu option.
     */
    @Composable
    protected open fun getEditContainerOption(
        context: Context,
        libraryItem: LibraryItem,
        onEditContainer: () -> Unit,
    ): AppMenuOption {
        return AppMenuOption(
            optionType = AppOptionMenuType.EditContainer,
            onClick = onEditContainer,
        )
    }

    @Composable
    protected open fun getRunContainerOption(
        context: Context,
        libraryItem: LibraryItem,
        onClickPlay: (Boolean) -> Unit,
    ): AppMenuOption? {
        return AppMenuOption(
            AppOptionMenuType.RunContainer,
            onClick = {
                onRunContainerClick(context, libraryItem, onClickPlay)
            },
        )
    }

    @Composable
    protected open fun getTestGraphicsOption(
        context: Context,
        libraryItem: LibraryItem,
        onTestGraphics: () -> Unit,
    ): AppMenuOption? {
        return AppMenuOption(
            AppOptionMenuType.TestGraphics,
            onClick = {
                onTestGraphicsClick(context, libraryItem, onTestGraphics)
            },
        )
    }

    @Composable
    protected open fun getPlayWithDiagnosticsOption(
        context: Context,
        libraryItem: LibraryItem,
        onPlayWithDiagnostics: () -> Unit,
    ): AppMenuOption? {
        return AppMenuOption(
            AppOptionMenuType.PlayWithDiagnostics,
            onClick = { onPlayWithDiagnostics() },
        )
    }

    @Composable
    protected open fun getAiDebugRunOption(
        context: Context,
        libraryItem: LibraryItem,
        onAiDebugRun: () -> Unit,
    ): AppMenuOption? {
        return AppMenuOption(
            AppOptionMenuType.AiDebugRun,
            onClick = { onAiDebugRun() },
        )
    }

    @Composable
    protected open fun getShareDiagnosticsOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        if (!DiagnosticsLog.exists(context, libraryItem.appId)) return null
        return AppMenuOption(
            AppOptionMenuType.ShareDiagnostics,
            onClick = { shareDiagnostics(context, libraryItem) },
        )
    }

    private fun shareDiagnostics(context: Context, libraryItem: LibraryItem) {
        val file = DiagnosticsLog.file(context, libraryItem.appId)
        if (!file.exists()) {
            SnackbarManager.show(context.getString(R.string.diagnostics_share_none))
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, context.getString(R.string.diagnostics_share_title)),
        )
    }

    @Composable
    protected open fun getExportRunMetricsOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        if (!SessionReport.hasRun(context, libraryItem.appId)) return null
        val scope = rememberCoroutineScope()
        return AppMenuOption(
            AppOptionMenuType.ExportRunMetrics,
            onClick = {
                scope.launch {
                    val file = withContext(Dispatchers.IO) {
                        SessionReport.exportLastRun(context, libraryItem.appId, libraryItem.name)
                    } ?: return@launch
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(
                        Intent.createChooser(intent, context.getString(R.string.option_export_run_metrics)),
                    )
                }
            },
        )
    }

    @Composable
    protected open fun getResetContainerOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        var showResetConfirmDialog by remember { mutableStateOf(false) }

        if (showResetConfirmDialog) {
            ResetConfirmDialog(
                onConfirm = {
                    showResetConfirmDialog = false
                    resetContainerToDefaults(context, libraryItem)
                },
                onDismiss = { showResetConfirmDialog = false },
            )
        }

        return AppMenuOption(
            optionType = AppOptionMenuType.ResetToDefaults,
            onClick = { showResetConfirmDialog = true },
        )
    }

    @Composable
    protected open fun getExportContainerOption(
        context: Context,
        libraryItem: LibraryItem,
        exportFrontendLauncher: ActivityResultLauncher<String>,
    ): AppMenuOption? {
        val gameId = getGameId(libraryItem)
        val gameName = getGameName(context, libraryItem)
        val extension = getExportFileExtension()
        return AppMenuOption(
            optionType = AppOptionMenuType.ExportFrontend,
            onClick = {
                val suggested = "${gameName}$extension"
                exportFrontendLauncher.launch(suggested)
            },
        )
    }

    @Composable
    protected open fun getCopyLaunchLinkOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        val gameId = getGameId(libraryItem)
        val gameSource = getGameSource(libraryItem).name
        val gameName = getGameName(context, libraryItem)
        val uri = "gamenative://run?appid=$gameId&gamesource=$gameSource"
        val labelText = context.getString(R.string.app_name) + " $gameName"
        val clipboardManager = LocalClipboard.current
        val scope = rememberCoroutineScope()
        return AppMenuOption(
            optionType = AppOptionMenuType.CopyLaunchLink,
            onClick = {
                scope.launch {
                    clipboardManager.setClipEntry(
                        ClipEntry(ClipData.newPlainText(labelText, uri))
                    )
                }
            },
        )
    }

    /**
     * Get "Use known config" menu option. Subclasses can override to customize behavior
     * or disable it entirely by returning null.
     */
    @Composable
    protected open fun getUseKnownConfigOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        val scope = rememberCoroutineScope()
        return AppMenuOption(
            optionType = AppOptionMenuType.UseKnownConfig,
            onClick = {
                scope.launch(Dispatchers.IO) {
                    applyKnownConfigForLibraryItem(context, libraryItem)
                }
            },
        )
    }

    @Composable
    protected open fun getOptimizeOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        // optimize tunes the wine container from wine session samples; html5 runs never produce any.
        val isHtml5 = Html5Routing.rememberIsHtml5App(context, libraryItem.appId)
        if (isHtml5) return null
        return AppMenuOption(
            optionType = AppOptionMenuType.Optimize,
            onClick = { requestOptimize(libraryItem.appId) },
            // A goal can only be picked once the game has run in its container.
            enabled = SessionReport.hasRun(context, libraryItem.appId),
        )
    }

    @Composable
    protected open fun getBrowseCommunityConfigsOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        return AppMenuOption(
            optionType = AppOptionMenuType.BrowseCommunityConfigs,
            onClick = { requestCommunityConfigs(libraryItem.appId) },
        )
    }

    /**
     * Get export-config menu option. Subclasses can override to customize behavior
     * or disable export-config entirely by returning null.
     */
    @Composable
    protected open fun getExportConfigOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        return AppMenuOption(
            optionType = AppOptionMenuType.ExportConfig,
            onClick = {
                requestExportConfig(libraryItem.appId)
            },
        )
    }

    @Composable
    protected open fun getImportConfigOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        return AppMenuOption(
            optionType = AppOptionMenuType.ImportConfig,
            onClick = {
                requestImportConfig(libraryItem.appId)
            },
        )
    }

    @Composable
    protected open fun getExportSavesOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        if (!supportsSaveTransfer(libraryItem)) return null
        return AppMenuOption(
            optionType = AppOptionMenuType.ExportSaves,
            onClick = {
                requestExportSaves(libraryItem.appId)
            },
        )
    }

    @Composable
    protected open fun getImportSavesOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        if (!supportsSaveTransfer(libraryItem)) return null
        return AppMenuOption(
            optionType = AppOptionMenuType.ImportSaves,
            onClick = {
                requestImportSaves(libraryItem.appId)
            },
        )
    }

    protected open fun supportsSaveTransfer(libraryItem: LibraryItem): Boolean = false

    /** Provider and game id the cloud save backups for this game are stored under, or null if it has none. */
    protected open suspend fun resolveSaveBackupTarget(context: Context, libraryItem: LibraryItem): SaveBackupTarget? = null

    protected open fun isGameRunningForSaveRestore(libraryItem: LibraryItem): Boolean = PluviaApp.xEnvironment != null

    private suspend fun loadSaveBackups(context: Context, libraryItem: LibraryItem): List<CloudSaveBackupManager.SaveBackup> =
        withContext(Dispatchers.IO) {
            try {
                resolveSaveBackupTarget(context, libraryItem)
                    ?.let { CloudSaveBackupManager.listBackups(context, it.provider, it.gameId) }
                    .orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Failed to list save backups for ${libraryItem.appId}")
                emptyList()
            }
        }

    @Composable
    protected open fun getRestoreSaveBackupOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        val hasBackups by produceState(false, libraryItem.appId, saveBackupsRevision) {
            value = loadSaveBackups(context, libraryItem).isNotEmpty()
        }
        if (!hasBackups) return null
        return AppMenuOption(
            optionType = AppOptionMenuType.RestoreSaveBackup,
            onClick = {
                requestRestoreSaveBackup(libraryItem.appId)
            },
        )
    }

    protected open val supportsAchievements: Boolean = false

    /** Null when the fetch failed, so the caller can retry. Empty means the game has none. */
    protected open suspend fun fetchAchievements(libraryItem: LibraryItem): List<Achievement>? = null

    /** Changes once the storefront can answer, retrying a fetch that ran too early. */
    @Composable
    protected open fun achievementsReadyKey(): Any = Unit

    protected open suspend fun exportSaves(
        context: Context,
        libraryItem: LibraryItem,
        uri: android.net.Uri,
    ): Boolean = false

    protected open suspend fun importSaves(
        context: Context,
        libraryItem: LibraryItem,
        uri: android.net.Uri,
    ): Boolean = false

    /**
     * Get config-related menu options (e.g. Export config, Import config).
     * By default returns only Export config when supported; sources can override
     * to add Import config or other options so they appear grouped together.
     */
    @Composable
    protected open fun getConfigMenuOptions(
        context: Context,
        libraryItem: LibraryItem,
    ): List<AppMenuOption> {
        val configOptions = if (supportsContainerConfig()) {
            listOfNotNull(
                getUseKnownConfigOption(context, libraryItem),
                getOptimizeOption(context, libraryItem),
                getBrowseCommunityConfigsOption(context, libraryItem),
                getExportConfigOption(context, libraryItem),
                getImportConfigOption(context, libraryItem),
            )
        } else {
            emptyList()
        }

        return configOptions + listOfNotNull(
            getExportSavesOption(context, libraryItem),
            getImportSavesOption(context, libraryItem),
            getRestoreSaveBackupOption(context, libraryItem),
        )
    }

    @Composable
    protected open fun getImportFilesOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption = AppMenuOption(
        optionType = AppOptionMenuType.ImportFiles,
        onClick = {
            requestImportFiles(libraryItem.appId)
        },
    )

    @Composable
    protected open fun getExportFilesOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption = AppMenuOption(
        optionType = AppOptionMenuType.ExportFiles,
        onClick = {
            requestExportFiles(libraryItem.appId)
        },
    )

    @Composable
    protected open fun getManageModsOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption = AppMenuOption(
        optionType = AppOptionMenuType.ManageMods,
        onClick = {
            requestManageMods(libraryItem.appId)
        },
    )

    protected suspend fun cleanupNexusModsForApp(
        context: Context,
        libraryItem: LibraryItem,
        gameRootDir: File?,
    ) {
        runCatching {
            NexusModManager.deleteInstallsForApp(
                context = context,
                appId = libraryItem.appId,
                gameRootDir = gameRootDir,
            )
        }.onFailure { error ->
            Timber.w(error, "Failed to clean Nexus mods for app %s", libraryItem.appId)
        }
    }

    /**
     * Get Create Shortcut menu option. Subclasses can override to customize behavior.
     */
    @Composable
    protected open fun getCreateShortcutOption(
        context: Context,
        libraryItem: LibraryItem,
    ): AppMenuOption? {
        val gameSource = getGameSource(libraryItem)
        val gameId = getGameId(libraryItem)
        val gameName = getGameName(context, libraryItem)
        val iconUrl = getIconUrl(context, libraryItem)

        return AppMenuOption(
            optionType = AppOptionMenuType.CreateShortcut,
            onClick = {
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        createPinnedShortcut(
                            context = context,
                            gameId = gameId,
                            label = gameName,
                            gameSource = gameSource,
                            iconUrl = iconUrl,
                        )
                        SnackbarManager.show(context.getString(R.string.base_app_shortcut_created))
                    } catch (e: Exception) {
                        SnackbarManager.show(context.getString(R.string.base_app_shortcut_failed, e.message ?: ""))
                    }
                }
            },
        )
    }

    /**
     * Get source-specific menu options. Subclasses can override to add custom options.
     */
    @Composable
    protected open fun getSourceSpecificMenuOptions(
        context: Context,
        libraryItem: LibraryItem,
        onEditContainer: () -> Unit,
        onBack: () -> Unit,
        onClickPlay: (Boolean) -> Unit,
        isInstalled: Boolean,
    ): List<AppMenuOption> {
        return emptyList()
    }

    @Composable
    private fun getFavoriteOption(libraryItem: LibraryItem): AppMenuOption {
        val context = LocalContext.current
        val favorites by FavoritesManager.favorites.collectAsStateWithLifecycle()
        val isFavorite = favorites.contains(libraryItem.appId)
        return AppMenuOption(
            optionType = if (isFavorite) {
                AppOptionMenuType.RemoveFromFavorites
            } else {
                AppOptionMenuType.AddToFavorites
            },
            onClick = {
                toggleFavorite(context, libraryItem.appId, libraryItem.name)
            },
        )
    }

    @Composable
    private fun getSubmitFeedbackOption(context: Context, libraryItem: LibraryItem): AppMenuOption {
        return AppMenuOption(
            optionType = AppOptionMenuType.SubmitFeedback,
            onClick = {
                PluviaApp.events.emit(AndroidEvent.ShowGameFeedback(libraryItem.appId))
            },
        )
    }

    @Composable
    private fun getGetSupportOption(context: Context): AppMenuOption {
        return AppMenuOption(
            optionType = AppOptionMenuType.GetSupport,
            onClick = {
                val browserIntent = Intent(
                    Intent.ACTION_VIEW,
                    ("https://discord.gg/2hKv4VfZfE").toUri(),
                )
                context.startActivity(browserIntent)
            },
        )
    }

    protected open fun onRunContainerClick(
        context: Context,
        libraryItem: LibraryItem,
        onClickPlay: (Boolean) -> Unit,
    ) {
        onClickPlay(true)
    }

    protected open fun onTestGraphicsClick(
        context: Context,
        libraryItem: LibraryItem,
        onTestGraphics: () -> Unit,
    ) {
        onTestGraphics()
    }

    /**
     * Get the game folder path for image fetching.
     * Override this in subclasses to provide source-specific path resolution.
     * Default implementation uses getInstallPath() if the game is installed.
     */
    protected open fun getGameFolderPathForImageFetch(context: Context, libraryItem: LibraryItem): String? {
        // Check if installed and get path
        if (isInstalled(context, libraryItem)) {
            return getInstallPath(context, libraryItem)
        }
        return null
    }

    /**
     * Hook called after images are fetched. Override in subclasses for post-processing
     * (e.g., icon extraction for Custom Games).
     */
    protected open fun onAfterFetchImages(context: Context, libraryItem: LibraryItem, gameFolderPath: String) {
        // Default: no post-processing
    }

    /**
     * Reset container to default settings while preserving drive mappings.
     * This is common behavior for all game sources.
     */
    protected fun resetContainerToDefaults(context: Context, libraryItem: LibraryItem) {
        val appId = libraryItem.appId
        // A game with no container yet gets one created here, and that waits on the network.
        CoroutineScope(Dispatchers.IO).launch {
            val container = try {
                ContainerUtils.getOrCreateContainer(context, appId)
            } catch (e: ContainerUtils.ContainerCreationException) {
                Timber.e(e, "Could not create the container for $appId")
                SnackbarManager.show(context.getString(R.string.container_create_failed_title))
                return@launch
            }
            val defaults = ContainerUtils.getDefaultContainerData().copy(drives = container.drives)
            val isHtml5 = container.containerVariant
                .equals(Container.CONTAINER_VARIANT_HTML5, ignoreCase = true)

            if (!isHtml5) {
                ContainerUtils.applyToContainer(context, appId, defaults)
                SnackbarManager.show(context.getString(R.string.library_container_reset_success))
                return@launch
            }

            // the global default is never html5, so an html5 game keeps its variant or the reset flips it to wine.
            val html5Defaults = defaults.copy(containerVariant = Container.CONTAINER_VARIANT_HTML5)
            // re-run the install-time opt-in so reset yields a freshly fingerprinted WebViewContainer,
            // before the wine container like applyGatedVariant.
            val previous = ContainerUtils.loadWebViewContainerForAppId(appId)
            runCatching {
                if (Html5OptInService.optIn(context, appId, html5Defaults) == Html5OptInService.Result.Matched) {
                    val slug = ContainerUtils.webViewContainerSlugForAppId(appId)
                    val fresh = slug?.let { app.gamenative.runtime.WebViewContainer.load(it) }
                    if (slug != null && fresh != null && previous != null) {
                        app.gamenative.runtime.WebViewContainer.save(
                            slug,
                            Html5OptInService.keepLaunchState(previous, fresh),
                        )
                    }
                }
            }.onFailure {
                Timber.tag("BaseAppScreen").w(it, "html5 reset optIn failed for $appId")
            }

            ContainerUtils.applyToContainer(context, appId, html5Defaults)
            // the storage of a page that runs at its own origin belongs to the container.
            runCatching { app.gamenative.html5.host.Html5PageProfiles.remove(context, appId) }
                .onFailure { Timber.tag("BaseAppScreen").w(it, "html5 page profile reset failed for $appId") }
            runCatching { app.gamenative.html5.host.Html5DefaultProfilePages.clear(context, appId, uninstall = false) }
                .onFailure { Timber.tag("BaseAppScreen").w(it, "html5 default-profile page reset failed for $appId") }

            SnackbarManager.show(context.getString(R.string.library_container_reset_success))
        }
    }

    /**
     * Shared helper to fetch and apply a "known config" for a given game/library item.
     * Installs any missing manifest components before applying the config.
     */
    protected open suspend fun applyKnownConfigForLibraryItem(
        context: Context,
        libraryItem: LibraryItem,
    ) {
        val gameId = libraryItem.gameId
        val uiScope = CoroutineScope(Dispatchers.Main.immediate)
        try {
            val gameName = ContainerUtils.resolveGameName(libraryItem.appId)
            val gpuName = GPUInformation.getRenderer(context)

            val bestConfig = BestConfigService.fetchBestConfig(
                context = context,
                gameName = gameName,
                gpuName = gpuName,
                gameStore = libraryItem.gameSource.name,
            )
            if (bestConfig == null) {
                SnackbarManager.show(context.getString(R.string.best_config_fetch_failed))
                return
            }
            if (bestConfig.matchType == "no_match") {
                SnackbarManager.show(context.getString(R.string.best_config_no_config_available))
                return
            }

            val installsOk = installMissingComponentsForConfig(
                context = context,
                gameId = gameId,
                configJson = bestConfig.bestConfig,
                matchType = bestConfig.matchType,
                matchedGpu = bestConfig.matchedGpu,
            )
            if (!installsOk) return

            val appId = libraryItem.appId
            val configJson = bestConfig.bestConfig
            val matchType = bestConfig.matchType

            val parsedResult = BestConfigService.parseConfigResult(
                context = context,
                configJson = configJson,
                matchType = matchType,
                applyKnownConfig = true,
                storeMatch = bestConfig.matchedStore.equals(libraryItem.gameSource.name, ignoreCase = true),
                matchedGpu = bestConfig.matchedGpu,
            )
            val parsedConfig = parsedResult.config
            val missingComponents = parsedResult.missingComponents

            if (missingComponents.isNotEmpty()) {
                showMissingComponentsDialog(appId, missingComponents) {
                    // "apply anyway" — re-parse with defaults replacing missing components
                    uiScope.launch(Dispatchers.IO) {
                        try {
                            val forced = BestConfigService.parseConfigToContainerData(
                                context, configJson, matchType, true,
                                storeMatch = bestConfig.matchedStore.equals(libraryItem.gameSource.name, ignoreCase = true),
                                forceApply = true,
                                matchedGpu = bestConfig.matchedGpu,
                            )
                            if (!forced.isNullOrEmpty()) {
                                val c = ContainerUtils.getOrCreateContainer(context, appId)
                                val cd = ContainerUtils.toContainerData(c)
                                val updated = ContainerUtils.applyBestConfigMapToContainerData(cd, forced)
                                ContainerUtils.applyToContainer(context, c, updated)
                                SessionReport.markConfigApplied(c, "known", bestConfig.toMatch())
                                SnackbarManager.show(context.getString(R.string.best_config_applied_with_defaults))
                            } else {
                                SnackbarManager.show(context.getString(R.string.best_config_known_config_invalid))
                            }
                        } catch (e: Exception) {
                            Timber.w(e, "Failed to force-apply config: ${e.message}")
                            SnackbarManager.show(context.getString(R.string.best_config_apply_failed, e.message ?: "Unknown error"))
                        }
                    }
                }
            } else if (parsedConfig.isNotEmpty()) {
                val container = ContainerUtils.getOrCreateContainer(context, appId)
                val currentData = ContainerUtils.toContainerData(container)
                val updatedData = ContainerUtils.applyBestConfigMapToContainerData(
                    currentData,
                    parsedConfig,
                )
                ContainerUtils.applyToContainer(context, container, updatedData)
                SessionReport.markConfigApplied(container, "known", bestConfig.toMatch())
                SnackbarManager.show(context.getString(R.string.best_config_applied_successfully))
            } else {
                SnackbarManager.show(context.getString(R.string.best_config_known_config_invalid))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Failed to apply known config for ${libraryItem.appId}: ${e.message}")
            withContext(Dispatchers.Main) {
                hideKnownConfigInstallState(gameId)
            }
            SnackbarManager.show(
                context.getString(
                    R.string.best_config_apply_failed,
                    e.message ?: "Unknown error",
                ),
            )
        }
    }

    /** Applies a selected community config using the existing validation and dependency installers. */
    protected open suspend fun applyCommunityConfigForLibraryItem(
        context: Context,
        libraryItem: LibraryItem,
        configJson: kotlinx.serialization.json.JsonObject,
        matchType: String,
        matchedGpu: String,
        storeMatch: Boolean,
        applyLaunchArguments: Boolean,
        applyEnvironmentVariables: Boolean,
    ): Boolean {
        val appId = libraryItem.appId
        val gameId = libraryItem.gameId
        val uiScope = CoroutineScope(Dispatchers.Main.immediate)
        val safeConfig = prepareCommunityConfigForApply(
            config = configJson,
            applyLaunchArguments = applyLaunchArguments,
            applyEnvironmentVariables = applyEnvironmentVariables,
        )

        if (!isValidCommunityConfig(safeConfig)) {
            SnackbarManager.show(context.getString(R.string.best_config_known_config_invalid))
            return false
        }

        return try {
            val installsOk = installMissingComponentsForConfig(
                context = context,
                gameId = gameId,
                configJson = safeConfig,
                matchType = matchType,
                matchedGpu = matchedGpu,
                preserveConfigValues = true,
            )
            if (!installsOk) return false

            val parsedResult = BestConfigService.parseConfigResult(
                context = context,
                configJson = safeConfig,
                matchType = matchType,
                applyKnownConfig = true,
                storeMatch = storeMatch,
                matchedGpu = matchedGpu,
                preserveConfigValues = true,
            )
            val parsedConfig = parsedResult.config
            val missingComponents = parsedResult.missingComponents

            if (missingComponents.isNotEmpty()) {
                withContext(Dispatchers.Main.immediate) {
                    showMissingComponentsDialog(appId, missingComponents) {
                        uiScope.launch(Dispatchers.IO) {
                            try {
                                val forced = BestConfigService.parseConfigToContainerData(
                                    context = context,
                                    configJson = safeConfig,
                                    matchType = matchType,
                                    applyKnownConfig = true,
                                    storeMatch = storeMatch,
                                    forceApply = true,
                                    matchedGpu = matchedGpu,
                                    preserveConfigValues = true,
                                )
                                if (!forced.isNullOrEmpty()) {
                                    val container = ContainerUtils.getOrCreateContainer(context, appId)
                                    val currentData = ContainerUtils.toContainerData(container)
                                    val updatedData = ContainerUtils.applyBestConfigMapToContainerData(currentData, forced)
                                    ContainerUtils.applyToContainer(context, container, updatedData)
                                    SessionReport.markConfigApplied(container, "imported")
                                    SnackbarManager.show(context.getString(R.string.best_config_applied_with_defaults))
                                } else {
                                    SnackbarManager.show(context.getString(R.string.best_config_known_config_invalid))
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Timber.w(error, "Failed to force-apply community config: ${error.message}")
                                SnackbarManager.show(
                                    context.getString(
                                        R.string.best_config_apply_failed,
                                        error.message ?: "Unknown error",
                                    ),
                                )
                            }
                        }
                    }
                }
                false
            } else if (parsedConfig.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    val container = ContainerUtils.getOrCreateContainer(context, appId)
                    val currentData = ContainerUtils.toContainerData(container)
                    val updatedData = ContainerUtils.applyBestConfigMapToContainerData(currentData, parsedConfig)
                    ContainerUtils.applyToContainer(context, container, updatedData)
                    SessionReport.markConfigApplied(container, "imported")
                }
                SnackbarManager.show(context.getString(R.string.best_config_applied_successfully))
                true
            } else {
                SnackbarManager.show(context.getString(R.string.best_config_known_config_invalid))
                false
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            withContext(Dispatchers.Main.immediate) {
                hideKnownConfigInstallState(gameId)
            }
            Timber.w(error, "Failed to apply community config for $appId: ${error.message}")
            SnackbarManager.show(
                context.getString(
                    R.string.best_config_apply_failed,
                    error.message ?: "Unknown error",
                ),
            )
            false
        }
    }

    /**
     * Common reset confirmation dialog for all game sources.
     */
    @Composable
    protected fun ResetConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
        val context = LocalContext.current
        ThemedAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(context.getString(R.string.base_app_reset_container_title)) },
            text = {
                Text(context.getString(R.string.library_reset_container_message))
            },
            confirmButton = {
                RingTextButton(onClick = onConfirm) {
                    Text(
                        text = context.getString(R.string.base_app_reset_container_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                RingTextButton(onClick = onDismiss) {
                    Text(context.getString(R.string.cancel))
                }
            },
            containerColor = PluviaTheme.dialogContainerColor,
            titleContentColor = PluviaTheme.dialogTitleColor,
            textContentColor = PluviaTheme.dialogTextColor,
        )
    }

    /**
     * Get the options menu items specific to this game source
     */
    @Composable
    fun getOptionsMenu(
        context: Context,
        libraryItem: LibraryItem,
        onEditContainer: () -> Unit,
        onBack: () -> Unit,
        onClickPlay: (Boolean) -> Unit,
        onTestGraphics: () -> Unit,
        onPlayWithDiagnostics: () -> Unit,
        onAiDebugRun: () -> Unit,
        exportFrontendLauncher: ActivityResultLauncher<String>,
        onOpenStorePage: (() -> Unit)?,
        isInstalled: Boolean,
    ): List<AppMenuOption> {
        val menuOptions = mutableListOf<AppMenuOption>()

        // Always available: Edit Container
        menuOptions.add(getEditContainerOption(context, libraryItem, onEditContainer))

        if (isInstalled) {
            // Options only available when game is installed
            getRunContainerOption(context, libraryItem, onClickPlay)?.let { menuOptions.add(it) }
            getTestGraphicsOption(context, libraryItem, onTestGraphics)?.let { menuOptions.add(it) }
            getPlayWithDiagnosticsOption(context, libraryItem, onPlayWithDiagnostics)?.let { menuOptions.add(it) }
            getAiDebugRunOption(context, libraryItem, onAiDebugRun)?.let { menuOptions.add(it) }
            getShareDiagnosticsOption(context, libraryItem)?.let { menuOptions.add(it) }
            getExportRunMetricsOption(context, libraryItem)?.let { menuOptions.add(it) }
            getResetContainerOption(context, libraryItem)?.let { menuOptions.add(it) }
            getCreateShortcutOption(context, libraryItem)?.let { menuOptions.add(it) }
            getExportContainerOption(context, libraryItem, exportFrontendLauncher)?.let { menuOptions.add(it) }
            getCopyLaunchLinkOption(context, libraryItem)?.let { menuOptions.add(it) }
            getMoveGameOption(context, libraryItem)?.let { menuOptions.add(it) }
        }

        onOpenStorePage?.let { onClick ->
            menuOptions.add(
                AppMenuOption(
                    optionType = AppOptionMenuType.StorePage,
                    onClick = onClick,
                ),
            )
        }

        // Always available options
        if (!libraryItem.isRecommended) {
            menuOptions.add(getFavoriteOption(libraryItem))
        }
        menuOptions.add(getSubmitFeedbackOption(context, libraryItem))
        menuOptions.add(getGetSupportOption(context))

        // Add any source-specific options
        menuOptions.addAll(getSourceSpecificMenuOptions(context, libraryItem, onEditContainer, onBack, onClickPlay, isInstalled))

        if (isInstalled) {
            menuOptions.add(getManageModsOption(context, libraryItem))
        }

        // Add config-related options (export/import) after source-specific options,
        // so container-related items appear as:
        // Reset Container, Reset DRM, Use Known Config, Export Config, Import Config.
        if (isInstalled) {
            LaunchedEffect(libraryItem.appId) { saveBackupsRevision++ }
            val configOptions = getConfigMenuOptions(context, libraryItem)
            val fileOptions = listOf(
                getImportFilesOption(context, libraryItem),
                getExportFilesOption(context, libraryItem),
            )
            val insertAt = configOptions.indexOfLast {
                it.optionType == AppOptionMenuType.ImportConfig || it.optionType == AppOptionMenuType.ExportConfig
            } + 1
            menuOptions.addAll(configOptions.take(insertAt))
            menuOptions.addAll(fileOptions)
            menuOptions.addAll(configOptions.drop(insertAt))
        }

        return menuOptions
    }

    /**
     * "Move Game" option (Game Management section): pick a target drive for this
     * game's container. Only offered for installed games.
     */
    @Composable
    protected open fun getMoveGameOption(context: Context, libraryItem: LibraryItem): AppMenuOption? {
        // Custom games have no store-managed install directory to relocate
        // (canMoveGame rejects CUSTOM_GAME), so offering Move would only lead to a
        // "cannot be moved" error. Hide the action for them.
        if (libraryItem.gameSource == GameSource.CUSTOM_GAME) {
            return null
        }
        // Moving a game while a download is in flight relocates files the downloader
        // is actively writing (GOG especially: the native client streams into the
        // install dir). moveGameAtomic also refuses the move at execution time (P1 #62),
        // but surfacing the option would only lead to a guaranteed failure — hide it.
        if (isDownloading(context, libraryItem)) {
            return null
        }
        val appId = libraryItem.appId
        return AppMenuOption(
            optionType = AppOptionMenuType.MoveGame,
            // No pre-flight work: the dialog opens instantly and resolves the game's
            // entry in the background (see MoveGameDriveDialog).
            onClick = { showMoveGameDialog(appId) },
        )
    }

    /**
     * Load container data for editing
     */
    abstract fun loadContainerData(context: Context, libraryItem: LibraryItem): ContainerData

    /**
     * Save container configuration
     */
    abstract fun saveContainerConfig(context: Context, libraryItem: LibraryItem, config: ContainerData)

    /**
     * Get the main content composable for this screen.
     * This uses the common UI layout from AppScreenContent.
     */
    @Composable
    fun Content(
        libraryItem: LibraryItem,
        onClickPlay: (Boolean) -> Unit,
        onTestGraphics: () -> Unit,
        onPlayWithDiagnostics: () -> Unit,
        onAiDebugRun: () -> Unit,
        onBack: () -> Unit,
    ) {
        val context = LocalContext.current
        val displayInfoBase = getGameDisplayInfo(context, libraryItem)
        val appId = libraryItem.appId

        // Fetch HLTB stats asynchronously (best-effort)
        var hltbStats by remember(displayInfoBase.name) {
            mutableStateOf<app.gamenative.utils.HltbService.Stats?>(null)
        }
        LaunchedEffect(displayInfoBase.name) {
            if (displayInfoBase.name.isNotBlank()) {
                hltbStats = try {
                    app.gamenative.utils.HltbService.getStats(displayInfoBase.name)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }

        // Enrich the locally synced catalog record with public storefront description,
        // reviews, tags, screenshots, and trailers. The local record remains the fallback.
        val localStoreDetails = displayInfoBase.storeDetails
            .withoutTitleOnlyDescription(libraryItem.name)
        var storeDetails by remember(appId) {
            mutableStateOf(localStoreDetails)
        }
        val storeLocale = context.resources.configuration.locales[0]
        LaunchedEffect(appId, localStoreDetails, storeLocale.toLanguageTag()) {
            storeDetails = StoreDetailsRepository.getDetails(
                libraryItem = libraryItem,
                fallback = localStoreDetails,
                locale = storeLocale,
            )
        }
        val displayInfo = displayInfoBase.copy(
            hltbStats = hltbStats,
            storeDetails = storeDetails.mergedWith(localStoreDetails),
        )

        var communityCompatibility by remember(appId, displayInfo.name) {
            mutableStateOf(
                GameCompatibilityCache.getCached(displayInfo.name)
                    ?.let(CommunityCompatibilityClassifier::fromCompatibilityResponse)
                    ?: CommunityCompatibilitySummary.unknown(),
            )
        }
        val communityCompatibilityWithRatings = remember(communityCompatibility, libraryItem.gameSource, displayInfo.name) {
            val deviceStats = DeviceGameStatsCache.getAll()
            val gpuStats = GpuGameStatsCache.getAll()
            CommunityCompatibilityClassifier.withBulkRatings(
                communityCompatibility,
                listOf(
                    CommunityEvidenceTier.SAME_DEVICE to deviceStats[libraryItem.gameSource]?.get(displayInfo.name),
                    CommunityEvidenceTier.SAME_GPU to gpuStats[libraryItem.gameSource]?.get(displayInfo.name),
                ),
                statsAvailable = listOf(deviceStats, gpuStats).any { stats ->
                    stats.values.any { games -> games.values.any { it.ratings != null } }
                },
            )
        }
        var communityCompatibilityLoading by remember(appId) { mutableStateOf(false) }
        var communityCompatibilityError by remember(appId) { mutableStateOf(false) }
        var communityCompatibilityRetryKey by remember(appId) { mutableStateOf(0) }

        LaunchedEffect(appId, displayInfo.name, communityCompatibilityRetryKey) {
            val gameName = displayInfo.name
            if (gameName.isBlank()) return@LaunchedEffect
            if (communityCompatibilityRetryKey == 0 && GameCompatibilityCache.getCached(gameName) != null) {
                return@LaunchedEffect
            }
            communityCompatibilityLoading = true
            communityCompatibilityError = false
            try {
                val gpuName = withContext(Dispatchers.IO) {
                    runCatching { GPUInformation.getRenderer(context) }.getOrNull().orEmpty().trim()
                }
                val results = if (gpuName.isEmpty()) null else GameCompatibilityService.fetchCompatibility(listOf(gameName), gpuName)
                if (results == null) {
                    communityCompatibilityError = true
                } else {
                    withContext(Dispatchers.IO) { GameCompatibilityCache.cacheAll(results) }
                    results[gameName]?.let {
                        communityCompatibility = CommunityCompatibilityClassifier.fromCompatibilityResponse(it)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                communityCompatibilityError = true
                Timber.tag("CommunityCompatibility").w(error, "Failed to load compatibility for $gameName")
            } finally {
                communityCompatibilityLoading = false
            }
        }

        // Use composable state for values that change over time
        var isInstalledState by remember(libraryItem.appId) {
            mutableStateOf(isInstalled(context, libraryItem))
        }
        var isValidToDownloadState by remember(libraryItem.appId) {
            mutableStateOf(isValidToDownload(context, libraryItem))
        }
        var isDownloadingState by remember(libraryItem.appId) {
            mutableStateOf(isDownloading(context, libraryItem))
        }
        var downloadProgressState by remember(libraryItem.appId) {
            mutableFloatStateOf(getDownloadProgress(context, libraryItem))
        }
        var isUpdatePendingState by remember(libraryItem.appId) {
            mutableStateOf(false) // Initialize to false, will be updated in LaunchedEffect
        }

        // Calculate hasPartialDownload state
        var hasPartialDownloadState by remember(libraryItem.appId) {
            mutableStateOf(hasPartialDownload(context, libraryItem))
        }
        var hasLeftoverInstallState by remember(libraryItem.appId) {
            mutableStateOf(hasLeftoverInstall(context, libraryItem))
        }
        var achievementsState by remember(libraryItem.appId) {
            mutableStateOf<List<Achievement>?>(null)
        }

        val isImmersiveModeSupported = remember(libraryItem.appId) {
            app.gamenative.BuildConfig.XR_BUILD && app.gamenative.MainActivity.isHeadset(context)
        }
        var isImmersiveModeEnabledState by remember(libraryItem.appId) { mutableStateOf<Boolean?>(null) }
        var isVrModeEnabledState by remember(libraryItem.appId) { mutableStateOf(false) }
        val immersiveModeSaveRequests = remember(libraryItem.appId) { Channel<Boolean>(Channel.CONFLATED) }
        val vrModeSaveRequests = remember(libraryItem.appId) { Channel<Boolean>(Channel.CONFLATED) }
        val containerSaveMutex = remember(libraryItem.appId) { kotlinx.coroutines.sync.Mutex() }
        if (isImmersiveModeSupported) {
            LaunchedEffect(libraryItem.appId) {
                val stored = withContext(Dispatchers.IO) {
                    runCatching {
                        val container = ContainerUtils.getContainer(context, libraryItem.appId)
                        container.isLaunchImmersiveMode() to
                            container.getExtra(WINDOWS_VR_ENABLED_EXTRA, "false").toBoolean()
                    }.getOrDefault(true to false)
                }
                if (isImmersiveModeEnabledState == null) {
                    isImmersiveModeEnabledState = stored.first
                    isVrModeEnabledState = stored.second
                }
                launch {
                    for (enabled in immersiveModeSaveRequests) {
                        containerSaveMutex.withLock {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    val container = ContainerUtils.getContainer(context, libraryItem.appId)
                                    container.setLaunchImmersiveMode(enabled)
                                    container.saveData()
                                }
                            }
                        }
                    }
                }
                launch {
                    for (enabled in vrModeSaveRequests) {
                        containerSaveMutex.withLock {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    val container = ContainerUtils.getContainer(context, libraryItem.appId)
                                    container.putExtra(WINDOWS_VR_ENABLED_EXTRA, enabled.toString())
                                    container.saveData()
                                }
                            }
                        }
                    }
                }
            }
        }

        val uiScope = rememberCoroutineScope()

        suspend fun performStateRefresh(includeUpdatePending: Boolean) {
            isInstalledState = isInstalled(context, libraryItem)
            isValidToDownloadState = isValidToDownload(context, libraryItem)
            val currentlyDownloading = isDownloading(context, libraryItem)
            isDownloadingState = currentlyDownloading
            downloadProgressState = getDownloadProgress(context, libraryItem)
            hasPartialDownloadState = hasPartialDownload(context, libraryItem)
            hasLeftoverInstallState = hasLeftoverInstall(context, libraryItem)
            if (includeUpdatePending && canShowUpdatePending(isInstalledState, currentlyDownloading)) {
                isUpdatePendingState = try {
                    isUpdatePendingSuspend(context, libraryItem)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "Update check failed for ${libraryItem.appId}")
                    isUpdatePendingState
                }
            } else if (includeUpdatePending) {
                // A first install writes temporary depot manifest IDs while downloading. Do not
                // interpret those in-progress IDs as a second update, and clear any stale result
                // from an earlier asynchronous refresh.
                isUpdatePendingState = false
            }
        }

        fun requestStateRefresh(includeUpdatePending: Boolean) {
            uiScope.launch {
                performStateRefresh(includeUpdatePending)
            }
        }

        LaunchedEffect(libraryItem.appId) {
            performStateRefresh(true)
        }

        val achievementsReadyKey = achievementsReadyKey()
        LaunchedEffect(libraryItem.appId, achievementsReadyKey) {
            if (!supportsAchievements) return@LaunchedEffect
            // Retry so a transient error doesn't silently drop the section.
            repeat(3) { attempt ->
                val result = try {
                    fetchAchievements(libraryItem)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Failed to fetch achievements for ${getGameId(libraryItem)}")
                    null
                }
                if (result != null) {
                    achievementsState = result
                    return@LaunchedEffect
                }
                if (attempt < 2) delay(2000)
            }
        }

        var showConfigDialog by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf(false)
        }
        var containerData by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf(ContainerData())
        }
        var communityContainerData by remember(appId) {
            mutableStateOf<ContainerData?>(null)
        }
        var html5Available by remember(appId) { mutableStateOf(false) }

        val onEditContainer: () -> Unit = {
            uiScope.launch {
                // html5 settings (inputMap, renderScale) live in the html5 sidecar, not the wine Container
                containerData = try {
                    withContext(Dispatchers.IO) {
                        val container = ContainerUtils.getOrCreateContainer(context, libraryItem.appId)
                        GameFileDetection.ensure(context, container)
                        NeuralScalePayload.ensureForContainer(context, container)
                        ContainerUtils.mergeHtml5SidecarFields(loadContainerData(context, libraryItem), libraryItem.appId)
                    }
                } catch (e: ContainerUtils.ContainerCreationException) {
                    Timber.e(e, "Could not create the container for ${libraryItem.appId}")
                    SnackbarManager.show(context.getString(R.string.container_create_failed_title))
                    return@launch
                }
                html5Available = withContext(Dispatchers.IO) { Html5OptInService.isWebViewCapable(libraryItem.appId) }
                showConfigDialog = true
            }
        }

        // Export for Frontend launcher
        val exportFrontendLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
            onResult = { uri ->
                if (uri != null) {
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                            val content = getGameId(libraryItem).toString()
                            outputStream.write(content.toByteArray(Charsets.UTF_8))
                            outputStream.flush()
                        }
                        SnackbarManager.show(context.getString(R.string.base_app_exported))
                    } catch (e: Exception) {
                        SnackbarManager.show(context.getString(R.string.base_app_export_failed, e.message ?: ""))
                    }
                } else {
                    SnackbarManager.show(context.getString(R.string.base_app_export_cancelled))
                }
            },
        )

        var exportConfigRequested by remember(appId) {
            mutableStateOf(shouldExportConfig(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldExportConfig(appId) }
                .collect { shouldRequest ->
                    exportConfigRequested = shouldRequest
                }
        }

        val exportConfigLauncher =
            rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/json"),
            ) { uri ->
                if (uri == null) {
                    clearExportConfigRequest(appId)
                    return@rememberLauncherForActivityResult
                }

                uiScope.launch {
                    try {
                        ContainerConfigTransfer.exportConfig(
                            context = context,
                            appId = appId,
                            uri = uri,
                        )
                    } finally {
                        clearExportConfigRequest(appId)
                    }
                }
            }

        LaunchedEffect(exportConfigRequested) {
            if (exportConfigRequested) {
                val gameName = displayInfo.name.ifBlank { "game" }
                val suggestedFileName = "${gameName}_config.json"
                exportConfigLauncher.launch(suggestedFileName)
            }
        }

        var importConfigRequested by remember(appId) {
            mutableStateOf(shouldImportConfig(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldImportConfig(appId) }
                .collect { shouldRequest ->
                    importConfigRequested = shouldRequest
                }
        }

        val importConfigLauncher =
            rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri == null) {
                    clearImportConfigRequest(appId)
                    return@rememberLauncherForActivityResult
                }

                uiScope.launch {
                    try {
                        ContainerConfigTransfer.importConfig(
                            context = context,
                            appId = appId,
                            uri = uri,
                            onInstallStateChange = { visible, progress, label ->
                                uiScope.launch(Dispatchers.Main.immediate) {
                                    if (visible) {
                                        showKnownConfigInstallState(
                                            libraryItem.gameId,
                                            KnownConfigInstallState(
                                                visible = true,
                                                progress = progress,
                                                label = label,
                                            ),
                                        )
                                    } else {
                                        hideKnownConfigInstallState(libraryItem.gameId)
                                    }
                                }
                            },
                        )
                    } finally {
                        clearImportConfigRequest(appId)
                    }
                }
            }

        LaunchedEffect(importConfigRequested) {
            if (importConfigRequested) {
                importConfigLauncher.launch(
                    arrayOf("application/json", "text/json", "text/plain"),
                )
            }
        }

        var exportSavesRequested by remember(appId) {
            mutableStateOf(shouldExportSaves(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldExportSaves(appId) }
                .collect { shouldRequest ->
                    exportSavesRequested = shouldRequest
                }
        }

        val exportSavesLauncher =
            rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/zip"),
            ) { uri ->
                if (uri == null) {
                    clearExportSavesRequest(appId)
                    return@rememberLauncherForActivityResult
                }

                uiScope.launch {
                    try {
                        exportSaves(context, libraryItem, uri)
                    } finally {
                        clearExportSavesRequest(appId)
                    }
                }
            }

        LaunchedEffect(exportSavesRequested) {
            if (exportSavesRequested) {
                val gameName = displayInfo.name.ifBlank { "game" }
                exportSavesLauncher.launch("${gameName}_saves.zip")
            }
        }

        var importSavesRequested by remember(appId) {
            mutableStateOf(shouldImportSaves(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldImportSaves(appId) }
                .collect { shouldRequest ->
                    importSavesRequested = shouldRequest
                }
        }

        val importSavesLauncher =
            rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri == null) {
                    clearImportSavesRequest(appId)
                    return@rememberLauncherForActivityResult
                }

                uiScope.launch {
                    try {
                        importSaves(context, libraryItem, uri)
                    } finally {
                        clearImportSavesRequest(appId)
                    }
                }
            }

        LaunchedEffect(importSavesRequested) {
            if (importSavesRequested) {
                importSavesLauncher.launch(
                    arrayOf(
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/octet-stream",
                    ),
                )
            }
        }

        var restoreSaveBackupRequested by remember(appId) {
            mutableStateOf(shouldRestoreSaveBackup(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldRestoreSaveBackup(appId) }
                .collect { shouldRequest ->
                    restoreSaveBackupRequested = shouldRequest
                }
        }

        var saveBackups by remember(appId) { mutableStateOf<List<CloudSaveBackupManager.SaveBackup>>(emptyList()) }

        LaunchedEffect(restoreSaveBackupRequested) {
            if (restoreSaveBackupRequested) {
                saveBackups = loadSaveBackups(context, libraryItem)
                if (saveBackups.isEmpty()) clearRestoreSaveBackupRequest(appId)
            } else {
                saveBackups = emptyList()
            }
        }

        var importFilesRequested by remember(appId) {
            mutableStateOf(shouldImportFiles(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldImportFiles(appId) }
                .collect { shouldRequest ->
                    importFilesRequested = shouldRequest
                }
        }

        var exportFilesRequested by remember(appId) {
            mutableStateOf(shouldExportFiles(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldExportFiles(appId) }
                .collect { shouldRequest ->
                    exportFilesRequested = shouldRequest
                }
        }

        var manageModsRequested by remember(appId) {
            mutableStateOf(shouldManageMods(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldManageMods(appId) }
                .collect { shouldRequest ->
                    manageModsRequested = shouldRequest
                }
        }

        var communityConfigsRequested by remember(appId) {
            mutableStateOf(shouldBrowseCommunityConfigs(appId))
        }

        LaunchedEffect(appId) {
            snapshotFlow { shouldBrowseCommunityConfigs(appId) }
                .collect { shouldRequest ->
                    communityConfigsRequested = shouldRequest
                }
        }

        val storePageTarget = displayInfoBase.storePageTarget
        var failedStorePageUrl by remember(libraryItem.appId) {
            mutableStateOf<String?>(null)
        }
        val onOpenStorePage: (() -> Unit)? = storePageTarget?.let { target ->
            {
                val result = StorePageLauncher.launch(context, target)
                if (PrefManager.usageAnalyticsEnabled) {
                    PostHog.capture(
                        event = "store_page_opened",
                        properties = mapOf(
                            "store" to target.source.name.lowercase(),
                            "route" to when (result) {
                                StorePageLaunchResult.NativeLaunched -> "native"
                                StorePageLaunchResult.WebLaunched -> "web"
                                is StorePageLaunchResult.Failed -> "failed"
                            },
                        ),
                    )
                }
                when (result) {
                    StorePageLaunchResult.NativeLaunched,
                    StorePageLaunchResult.WebLaunched,
                    -> Unit
                    is StorePageLaunchResult.Failed -> failedStorePageUrl = result.canonicalWebUrl
                }
            }
        }
        val optionsMenu = getOptionsMenu(
            context,
            libraryItem,
            onEditContainer,
            onBack,
            onClickPlay,
            onTestGraphics,
            onPlayWithDiagnostics,
            onAiDebugRun,
            exportFrontendLauncher,
            onOpenStorePage,
            isInstalledState,
        )

        // Get download info based on game source for progress tracking
        val downloadInfo = when (libraryItem.gameSource) {
            app.gamenative.data.GameSource.STEAM -> app.gamenative.service.SteamService.getAppDownloadInfo(displayInfo.gameId)
            app.gamenative.data.GameSource.EPIC -> app.gamenative.service.epic.EpicService.getDownloadInfo(displayInfo.gameId)
            app.gamenative.data.GameSource.GOG -> app.gamenative.service.gog.GOGService.getDownloadInfo(displayInfo.gameId.toString())
            app.gamenative.data.GameSource.CUSTOM_GAME -> null // Custom games don't support downloads yet
            app.gamenative.data.GameSource.AMAZON -> app.gamenative.service.amazon.AmazonService.getDownloadInfoByAppId(libraryItem.gameId)
            else -> app.gamenative.service.store.StoreGames.downloadInfo(libraryItem.gameId)
        }

        DisposableEffect(libraryItem.appId) {
            val dispose = observeGameState(
                context = context,
                libraryItem = libraryItem,
                onStateChanged = { requestStateRefresh(true) },
                onProgressChanged = { progress ->
                    uiScope.launch {
                        downloadProgressState = progress
                    }
                },
                onHasPartialDownloadChanged = { hasPartial ->
                    hasPartialDownloadState = hasPartial
                },
            )
            onDispose {
                dispose?.invoke()
            }
        }

        val launchActivity = context as? android.app.Activity
        var showReadiness by remember { mutableStateOf(false) }

        // Render the common UI
        app.gamenative.ui.screen.library.AppScreenContent(
            displayInfo = displayInfo,
            resetHeroOnFirstArtworkChange = libraryItem.gameSource == GameSource.AMAZON,
            downloadDisplayDetails = app.gamenative.ui.data.DownloadDisplayDetails(
                isInstalled = isInstalledState,
                isValidToDownload = isValidToDownloadState,
                isDownloading = isDownloadingState,
                downloadProgress = downloadProgressState,
                hasPartialDownload = hasPartialDownloadState,
                hasLeftoverInstall = hasLeftoverInstallState,
                isUpdatePending = canShowUpdatePending(isInstalledState, isDownloadingState) &&
                    isUpdatePendingState,
                html5SwitchHint = { modifier, playFocusRequester ->
                    app.gamenative.html5.host.Html5SwitchHint(
                        libraryItem.appId,
                        isInstalledState,
                        showConfigDialog,
                        modifier,
                        otherwise = {
                            ComponentUpdateChip(
                                appId = libraryItem.appId,
                                gameId = displayInfo.gameId,
                                eligible = isInstalledState && !isDownloadingState && PluviaApp.xEnvironment == null,
                                refreshKey = showConfigDialog to getKnownConfigInstallState(displayInfo.gameId),
                                playFocusRequester = playFocusRequester,
                                modifier = modifier,
                            )
                        },
                    ) {
                        loadContainerData(context, libraryItem)
                    }
                },
            ),
            downloadInfo = downloadInfo,
            immersiveMode = app.gamenative.ui.screen.library.ImmersiveModeUiState(
                isSupported = isImmersiveModeSupported && isImmersiveModeEnabledState != null,
                isEnabled = isImmersiveModeEnabledState == true,
                onChange = { enabled ->
                    isImmersiveModeEnabledState = enabled
                    immersiveModeSaveRequests.trySend(enabled)
                },
                isVrEnabled = isVrModeEnabledState,
                onVrChange = { enabled ->
                    isVrModeEnabledState = enabled
                    vrModeSaveRequests.trySend(enabled)
                },
            ),
            onDownloadInstallClick = {
                if (app.gamenative.launch.LaunchReadiness.pending) {
                    showReadiness = true
                } else {
                    onDownloadInstallClick(context, libraryItem, onClickPlay)
                    uiScope.launch {
                        delay(100)
                        performStateRefresh(true)
                    }
                }
            },
            onPauseResumeClick = {
                isDownloadingState = !isDownloadingState
                onPauseResumeClick(context, libraryItem)
            },
            onDeleteDownloadClick = {
                onDeleteDownloadClick(context, libraryItem)
            },
            onUpdateClick = {
                onUpdateClick(context, libraryItem)
                uiScope.launch {
                    performStateRefresh(true)
                }
            },
            onBack = onBack,
            achievements = achievementsState,
            optionsMenu = optionsMenu,
            dialogOpen = showConfigDialog || communityConfigsRequested || manageModsRequested || importFilesRequested || exportFilesRequested || failedStorePageUrl != null,
            communityCompatibility = app.gamenative.ui.screen.library.CommunityCompatibilityUiState(
                summary = communityCompatibilityWithRatings,
                loading = communityCompatibilityLoading,
                loadError = communityCompatibilityError,
                onRetry = {
                    communityCompatibilityRetryKey += 1
                },
                onViewReports = {
                    val reportsTier = communityCompatibilityWithRatings.reportEvidenceTier
                        .takeIf { it != CommunityEvidenceTier.NONE }
                        ?: communityCompatibilityWithRatings.evidenceTier
                    val scope = when (reportsTier) {
                        CommunityEvidenceTier.SAME_DEVICE -> CommunityHardwareScope.CURRENT_DEVICE
                        CommunityEvidenceTier.SAME_SOC, CommunityEvidenceTier.SAME_GPU -> CommunityHardwareScope.CURRENT_GPU
                        CommunityEvidenceTier.COMPATIBLE_GPU_FAMILY -> CommunityHardwareScope.COMPATIBLE_GPUS
                        CommunityEvidenceTier.NONE -> CommunityHardwareScope.CURRENT_DEVICE
                    }
                    requestCommunityConfigs(appId, scope)
                },
            ),
        )

        failedStorePageUrl?.let { url ->
            ThemedAlertDialog(
                onDismissRequest = { failedStorePageUrl = null },
                title = { Text(stringResource(R.string.store_page_open_failed_title)) },
                text = { Text(stringResource(R.string.store_page_open_failed_message)) },
                confirmButton = {
                    RingTextButton(onClick = { failedStorePageUrl = null }) {
                        Text(stringResource(R.string.ok))
                    }
                },
                dismissButton = {
                    RingTextButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText(
                                        context.getString(R.string.store_page_link_clipboard_label),
                                        url,
                                    ),
                                )
                                SnackbarManager.show(context.getString(R.string.store_page_link_copied))
                            }
                            failedStorePageUrl = null
                        },
                    ) {
                        Text(stringResource(R.string.copy_link))
                    }
                },
            )
        }

        if (showReadiness && launchActivity != null) {
            app.gamenative.launch.LaunchReadiness.Prompt(launchActivity) {
                showReadiness = false
                if (!app.gamenative.launch.LaunchReadiness.pending) {
                    onDownloadInstallClick(context, libraryItem, onClickPlay)
                    uiScope.launch {
                        delay(100)
                        performStateRefresh(true)
                    }
                }
            }
        }

        // Show container config dialog if needed
        if (showConfigDialog) {
            ContainerConfigDialog(
                title = "${displayInfo.name} Config",
                initialConfig = containerData,
                onDismissRequest = { showConfigDialog = false },
                onSave = {
                    saveContainerConfig(context, libraryItem, it)
                    showConfigDialog = false
                },
                html5 = Html5DialogOptions(
                    appId = libraryItem.appId,
                    available = html5Available,
                    onSave = { newConfig, onComplete ->
                        // html5 has no per-language depot, so no store re-download on a language change.
                        uiScope.launch {
                            try {
                                if (ContainerUtils.applyToContainerGated(context, libraryItem.appId, newConfig)) {
                                    showConfigDialog = false
                                }
                            } finally {
                                onComplete()
                            }
                        }
                    },
                ),
            )
        }

        LaunchedEffect(appId, communityConfigsRequested, isInstalledState) {
            communityContainerData = if (communityConfigsRequested) {
                if (isInstalledState) {
                    withContext(Dispatchers.IO) {
                        ContainerUtils.mergeHtml5SidecarFields(loadContainerData(context, libraryItem), libraryItem.appId)
                    }
                } else {
                    ContainerData(envVars = "", execArgs = "")
                }
            } else {
                null
            }
        }

        if (communityConfigsRequested) {
            val currentContainerData = communityContainerData
            if (currentContainerData == null) {
                LoadingDialog(
                    visible = true,
                    onDismissRequest = { clearCommunityConfigsRequest(appId) },
                    progress = -1f,
                    message = stringResource(R.string.working),
                )
            } else {
                CommunityConfigsDialog(
                    visible = true,
                    gameName = displayInfo.name,
                    currentLaunchArguments = currentContainerData.execArgs,
                    currentEnvironmentVariables = currentContainerData.envVars,
                    initialHardwareScope = communityConfigsHardwareScope(appId),
                    canApply = isInstalledState,
                    onDismissRequest = { clearCommunityConfigsRequest(appId) },
                    onApply = { run, matchType, options ->
                        clearCommunityConfigsRequest(appId)
                        if (!isInstalledState) {
                            SnackbarManager.show(context.getString(R.string.community_config_install_before_apply))
                            return@CommunityConfigsDialog
                        }
                        uiScope.launch(Dispatchers.IO) {
                            applyCommunityConfigForLibraryItem(
                                context = context,
                                libraryItem = libraryItem,
                                configJson = run.config,
                                matchType = matchType,
                                matchedGpu = run.device.gpu,
                                storeMatch = run.gameStore.equals(libraryItem.gameSource.name, ignoreCase = true),
                                applyLaunchArguments = options.applyLaunchArguments,
                                applyEnvironmentVariables = options.applyEnvironmentVariables,
                            )
                        }
                    },
                )
            }
        }

        if (restoreSaveBackupRequested && saveBackups.isNotEmpty()) {
            SaveBackupRestoreDialog(
                backups = saveBackups,
                onRestore = { backup ->
                    clearRestoreSaveBackupRequest(appId)
                    if (isGameRunningForSaveRestore(libraryItem)) {
                        SnackbarManager.show(context.getString(R.string.save_backup_game_running))
                    } else {
                        uiScope.launch {
                            val restored = try {
                                withContext(NonCancellable + Dispatchers.IO) { CloudSaveBackupManager.restore(context, backup) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.e(e, "Failed to restore save backup for $appId")
                                false
                            }
                            saveBackupsRevision++
                            SnackbarManager.show(
                                context.getString(
                                    if (restored) R.string.save_backup_restored else R.string.save_backup_restore_failed,
                                ),
                            )
                        }
                    }
                },
                onDismiss = { clearRestoreSaveBackupRequest(appId) },
            )
        }

        LaunchedEffect(appId) { OptimizeController.surfaceCard(context, appId) }

        if (optimizeRequests[appId] == true) {
            OptimizeDialog(appId = appId, gameName = displayInfo.name, onDismiss = { optimizeRequests.remove(appId) })
        }

        // Per-game "Move Game": drive picker, then container migration with progress.
        if (shouldShowMoveGameDialog(appId)) {
            MoveGameDriveDialog(
                gameName = displayInfo.name,
                appId = appId,
                onMove = { moveEntry, volume ->
                    clearMoveGameDialog(appId)
                    uiScope.launch {
                        setMoveGameProgress(appId, 0f, moveEntry.displayName, 0, 1)
                        // A drive move is a long, non-idempotent file copy. Run it
                        // to completion regardless of UI cancellation (e.g. the user
                        // backs out of this screen) so a half-move can't strand the
                        // container on the wrong drive.
                        val result = withContext(NonCancellable) {
                            try {
                                ContainerStorageManager.moveGameAtomic(
                                    context = context,
                                    entry = moveEntry,
                                    target = if (volume == null) {
                                        ContainerStorageManager.MoveTarget.INTERNAL
                                    } else {
                                        ContainerStorageManager.MoveTarget.EXTERNAL
                                    },
                                    onProgressUpdate = { currentFile, fileProgress, movedFiles, totalFiles ->
                                        setMoveGameProgress(appId, fileProgress, currentFile, movedFiles, totalFiles)
                                    },
                                    targetRootOverride = volume,
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            } finally {
                                clearMoveGameProgress(appId)
                            }
                        }
                        SnackbarManager.show(
                            context.getString(
                                if (result.isSuccess) {
                                    R.string.container_storage_move_success
                                } else {
                                    R.string.container_storage_move_failed
                                },
                                moveEntry.displayName,
                                if (result.isSuccess) {
                                    context.getString(
                                        if (volume == null) {
                                            R.string.container_storage_location_internal
                                        } else {
                                            R.string.container_storage_location_external
                                        }
                                    )
                                } else {
                                    result.exceptionOrNull()?.message
                                        ?: context.getString(R.string.container_storage_unknown_error)
                                },
                            )
                        )
                    }
                },
                onDismiss = { clearMoveGameDialog(appId) },
            )
        }

        val moveGameProgress = getMoveGameProgress(appId)
        if (moveGameProgress != null) {
            GameMigrationDialog(
                progress = moveGameProgress.progress,
                currentFile = moveGameProgress.currentFile,
                movedFiles = moveGameProgress.movedFiles,
                totalFiles = moveGameProgress.totalFiles,
            )
        }

        if (importFilesRequested) {
            ImportFilesDialog(
                visible = true,
                gameName = libraryItem.name,
                gameRootDir = getInstallPath(context, libraryItem)?.let { File(it) },
                winePrefix = ModContainerResolver.getWinePrefix(context, libraryItem.appId),
                onDismissRequest = {
                    clearImportFilesRequest(appId)
                },
            )
        }

        if (exportFilesRequested) {
            ExportFilesDialog(
                visible = true,
                gameName = libraryItem.name,
                gameRootDir = getInstallPath(context, libraryItem)?.let { File(it) },
                winePrefix = ModContainerResolver.getWinePrefix(context, libraryItem.appId),
                onDismissRequest = {
                    clearExportFilesRequest(appId)
                },
            )
        }

        if (manageModsRequested) {
            NexusModsDialog(
                visible = true,
                libraryItem = libraryItem,
                gameRootDir = getInstallPath(context, libraryItem)?.let { File(it) },
                winePrefix = ModContainerResolver.getWinePrefix(context, libraryItem.appId),
                onDismissRequest = {
                    clearManageModsRequest(appId)
                },
            )
        }

        val gameId = libraryItem.gameId
        var knownConfigInstallState by remember(gameId) {
            mutableStateOf(getKnownConfigInstallState(gameId) ?: KnownConfigInstallState(false, -1f, ""))
        }

        LaunchedEffect(gameId) {
            snapshotFlow { getKnownConfigInstallState(gameId) }
                .collect { state ->
                    knownConfigInstallState = state ?: KnownConfigInstallState(false, -1f, "")
                }
        }

        LoadingDialog(
            visible = knownConfigInstallState.visible,
            progress = knownConfigInstallState.progress,
            message = if (knownConfigInstallState.label.isNotEmpty()) {
                context.getString(R.string.manifest_downloading_item, knownConfigInstallState.label)
            } else {
                context.getString(R.string.working)
            },
        )

        // missing components dialog — shown when config can't be applied
        val missingState = getMissingComponentsState(appId)
        if (missingState != null) {
            val missingScroll = rememberScrollState()
            ThemedAlertDialog(
                defaultFocus = DialogDefaultFocus.Confirm,
                onDismissRequest = {
                    hideMissingComponentsDialog(appId)
                },
                modifier = Modifier.dialogScrollKeys(missingScroll),
                title = { Text(stringResource(R.string.best_config_missing_components_title)) },
                text = {
                    Text(
                        text = stringResource(
                            R.string.best_config_missing_components_message,
                            missingState.components.joinToString("\n"),
                        ),
                        modifier = Modifier.verticalScroll(missingScroll),
                    )
                },
                confirmButton = {
                    RingTextButton(onClick = {
                        hideMissingComponentsDialog(appId)
                    }) {
                        Text(stringResource(R.string.ok))
                    }
                },
                dismissButton = if (missingState.onApplyAnyway != null) {
                    {
                        RingTextButton(onClick = {
                            hideMissingComponentsDialog(appId)
                            missingState.onApplyAnyway.invoke()
                        }) {
                            Text(stringResource(R.string.best_config_apply_anyway))
                        }
                    }
                } else {
                    null
                },
                containerColor = PluviaTheme.dialogContainerColor,
                titleContentColor = PluviaTheme.dialogTitleColor,
                textContentColor = PluviaTheme.dialogTextColor,
            )
        }

        // Render any additional dialogs
        // the steam html5 open-container install dialog launches via onClickPlay(true) once ImageFs is installed.
        AdditionalDialogs(libraryItem, onDismiss = {}, onEditContainer = onEditContainer, onBack = onBack, onClickPlay = onClickPlay)
    }

    /**
     * Check if container configuration editing is supported
     */
    abstract fun supportsContainerConfig(): Boolean

    /**
     * Observe download/install state changes for this app.
     * Return a lambda that will be invoked to clean up observers.
     */
    protected open fun observeGameState(
        context: Context,
        libraryItem: LibraryItem,
        onStateChanged: () -> Unit,
        onProgressChanged: (Float) -> Unit,
        onHasPartialDownloadChanged: ((Boolean) -> Unit)? = null,
    ): (() -> Unit)? {
        return null
    }

    /**
     * Get additional dialogs to show (e.g., loading, message dialogs).
     * Override this to add source-specific dialogs.
     */
    @Composable
    open fun AdditionalDialogs(
        libraryItem: LibraryItem,
        onDismiss: () -> Unit,
        onEditContainer: () -> Unit,
        onBack: () -> Unit,
        onClickPlay: (Boolean) -> Unit,
    ) {
        // Default: no additional dialogs
    }
}

data class SaveBackupTarget(val provider: String, val gameId: String)
