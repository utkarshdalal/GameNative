package app.gamenative.service.gog

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import app.gamenative.data.DownloadInfo
import app.gamenative.data.GOGCredentials
import app.gamenative.data.GOGGame
import app.gamenative.data.LaunchInfo
import app.gamenative.data.LibraryItem
import app.gamenative.events.AndroidEvent
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.service.cloud.PendingSaveUploads
import app.gamenative.enums.Marker
import app.gamenative.service.download.GameDownloadService
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.service.NotificationHelper
import app.gamenative.utils.CloudSaveBackupManager
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.InstallTarget
import app.gamenative.utils.StorageUtils
import app.gamenative.utils.LocaleHelper
import app.gamenative.utils.MarkerUtils
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.*
import timber.log.Timber


/**
 * GOG Service - thin abstraction layer that delegates to managers.
 *
 * Architecture:
 * - GOGApiClient: Api Layer for interacting with GOG's APIs
 * - GOGDownloadManager: Handles Download Logic for Games
 * - GOGConstants: Shared Constants for our GOG-related data
 * - GOGCloudSavesManager: Handler for Cloud Saves
 * - GOGAuthManager: Authentication and account management
 * - GOGManager: Game library, downloads, and installation
 * - GOGManifestParser: Parses and has utils for parsing/extracting/decompressing manifests.
 * - GOGDataMdoels: Data Models for GOG-related Data types such as API responses
 *
 */
@AndroidEntryPoint
class GOGService : Service() {

    override fun attachBaseContext(newBase: Context) {
        PrefManager.init(newBase)
        val languageCode = PrefManager.appLanguage
        val context = LocaleHelper.applyLanguage(newBase, languageCode)
        super.attachBaseContext(context)
    }

    companion object {
        private const val ACTION_SYNC_LIBRARY = "app.gamenative.GOG_SYNC_LIBRARY"
        private const val ACTION_MANUAL_SYNC = "app.gamenative.GOG_MANUAL_SYNC"
        private const val SYNC_THROTTLE_MILLIS = 15 * 60 * 1000L // 15 minutes

        private var instance: GOGService? = null

        // Sync tracking variables
        private var syncInProgress: Boolean = false
        private var backgroundSyncJob: Job? = null
        private var lastSyncTimestamp: Long = 0L
        private var hasPerformedInitialSync: Boolean = false

        val isRunning: Boolean
            get() = instance != null

        fun start(context: Context) {
            // If already running, do nothing
            if (isRunning) {
                Timber.d("[GOGService] Service already running, skipping start")
                return
            }

            // First-time start: always sync without throttle
            if (!hasPerformedInitialSync) {
                Timber.i("[GOGService] First-time start - starting service with initial sync")
                val intent = Intent(context, GOGService::class.java)
                intent.action = ACTION_SYNC_LIBRARY
                context.startForegroundService(intent)
                return
            }

            // Subsequent starts: always start service, but check throttle for sync
            val now = System.currentTimeMillis()
            val timeSinceLastSync = now - lastSyncTimestamp

            val intent = Intent(context, GOGService::class.java)
            if (timeSinceLastSync >= SYNC_THROTTLE_MILLIS) {
                Timber.i("[GOGService] Starting service with automatic sync (throttle passed)")
                intent.action = ACTION_SYNC_LIBRARY
            } else {
                val remainingMinutes = (SYNC_THROTTLE_MILLIS - timeSinceLastSync) / 1000 / 60
                Timber.d("[GOGService] Starting service without sync - throttled (${remainingMinutes}min remaining)")
                // Start service without sync action
            }
            context.startForegroundService(intent)
        }

        fun triggerLibrarySync(context: Context) {
            Timber.i("[GOGService] Triggering manual library sync (bypasses throttle)")
            val intent = Intent(context, GOGService::class.java)
            intent.action = ACTION_MANUAL_SYNC
            context.startForegroundService(intent)
        }

        fun stop() {
            instance?.let { service ->
                service.stopSelf()
            }
        }

        // ==========================================================================
        // AUTHENTICATION - Delegate to GOGAuthManager
        // ==========================================================================

        suspend fun authenticateWithCode(context: Context, authorizationCode: String): Result<GOGCredentials> {
            return GOGAuthManager.authenticateWithCode(context, authorizationCode)
        }

        fun hasStoredCredentials(context: Context): Boolean {
            return GOGAuthManager.hasStoredCredentials(context)
        }

        suspend fun getStoredCredentials(context: Context): Result<GOGCredentials> {
            return GOGAuthManager.getStoredCredentials(context)
        }

        suspend fun validateCredentials(context: Context): Result<Boolean> {
            return GOGAuthManager.validateCredentials(context)
        }

        fun clearStoredCredentials(context: Context): Boolean {
            return GOGAuthManager.clearStoredCredentials(context)
        }

        /**
         * Logout from GOG - clears credentials, database, and stops service
         */
        suspend fun logout(context: Context): Result<Unit> {
            return withContext(Dispatchers.IO) {
                try {
                    Timber.i("[GOGService] Logging out from GOG...")

                    // Get instance first before stopping the service
                    val instance = getInstance()
                    if (instance == null) {
                        Timber.w("[GOGService] Service instance not available during logout")
                        return@withContext Result.failure(Exception("Service not running"))
                    }

                    // Clear stored credentials
                    val credentialsCleared = clearStoredCredentials(context)
                    if (!credentialsCleared) {
                        Timber.w("[GOGService] Failed to clear credentials during logout")
                    }

                    // Clear all non-installed GOG games from database
                    instance.gogManager.deleteAllNonInstalledGames()
                    Timber.i("[GOGService] All non-installed GOG games removed from database")

                    // Hidden-game metadata and the owned-id list belong to the logged-out account.
                    instance.gogManager.clearHiddenFlags()
                    PrefManager.gogOwnedProductIds = emptySet()

                    // Stop the service
                    stop()

                    Timber.i("[GOGService] Logout completed successfully")
                    Result.success(Unit)
                } catch (e: Exception) {
                    Timber.e(e, "[GOGService] Error during logout")
                    Result.failure(e)
                }
            }
        }

        // ==========================================================================
        // SYNC & OPERATIONS
        // ==========================================================================

        fun hasActiveOperations(): Boolean {
            return syncInProgress || backgroundSyncJob?.isActive == true || hasActiveDownload() ||
                PendingSaveUploads.has(GameSource.GOG)
        }

        private fun setSyncInProgress(inProgress: Boolean) {
            syncInProgress = inProgress
            if (inProgress) getInstance()?.notifierOrNull?.showSyncing(NotificationHelper.NOTIFICATION_ID_GOG)
            else getInstance()?.notifierOrNull?.showIdle(NotificationHelper.NOTIFICATION_ID_GOG)
        }

        fun isSyncInProgress(): Boolean = syncInProgress

        fun getInstance(): GOGService? = instance

        // ==========================================================================
        // DOWNLOAD OPERATIONS - Delegate to instance GOGManager
        // ==========================================================================

        fun hasActiveDownload(): Boolean {
            return getInstance()?.activeDownloads?.isNotEmpty() ?: false
        }

        fun getCurrentlyDownloadingGame(): String? {
            return getInstance()?.activeDownloads?.keys?.firstOrNull()
        }

        fun getDownloadInfo(gameId: String): DownloadInfo? {
            return getInstance()?.activeDownloads?.get(gameId)
        }

        fun getActiveDownloads(): Map<String, DownloadInfo> =
            getInstance()?.activeDownloads?.let { HashMap(it) } ?: emptyMap()

        private fun hasPartialDownload(game: GOGGame): Boolean {
            if (game.isInstalled) return false
            val title = game.title.ifBlank { return false }
            val installPath = GOGConstants.getGameInstallPath(title)
            if (MarkerUtils.hasPartialInstall(installPath)) return true
            // A paused partial may sit on a non-default mounted drive (56850): scan every
            // install root so Resume is offered instead of a fresh-install dialog.
            return findPartialDownloadTarget(title) != null
        }

        fun hasPartialDownload(gameId: String, fallbackTitle: String? = null): Boolean {
            getGOGGameOf(gameId)?.let { return hasPartialDownload(it) }
            val title = fallbackTitle?.ifBlank { null } ?: return false
            val installPath = GOGConstants.getGameInstallPath(title)
            if (MarkerUtils.hasPartialInstall(installPath)) return true
            return findPartialDownloadTarget(title) != null
        }

        /**
         * Locate the volume that currently holds a paused GOG download of [title],
         * by checking the per-drive install path on the internal drive and every
         * mounted external volume. Returns null when no partial exists on any drive.
         * Used so a paused download resumes on the drive it was started on (5645)
         * instead of always falling back to the default install drive.
         */
        fun findPartialDownloadTarget(title: String): InstallTarget? {
            val context = GOGConstants.applicationContext ?: return null
            val candidates = buildList {
                add(InstallTarget.Internal)
                addAll(StorageUtils.getExternalInstallTargets(context)
                    .map { InstallTarget.External(StorageUtils.preferredInstallRoot(it)) })
            }.distinct()
            for (target in candidates) {
                val path = GOGConstants.getGameInstallPath(target, title)
                if (MarkerUtils.hasPartialInstall(path)) {
                    Timber.i("GOG resume: paused partial for '$title' found on $target ($path)")
                    return target
                }
            }
            return null
        }

        private fun getPartialInstallPaths(): Set<String> {
            val roots = buildList {
                add(GOGConstants.internalGOGGamesPath)
                if (app.gamenative.PrefManager.externalStoragePath.isNotBlank()) {
                    add(GOGConstants.externalGOGGamesPath)
                }
            }.distinct()

            return roots.asSequence()
                .flatMap { root -> app.gamenative.utils.MarkerUtils.findResumablePartialInstalls(root).asSequence() }
                .toSet()
        }

        suspend fun getPartialDownloads(): List<String> {
            val instance = getInstance() ?: return emptyList()
            val partialInstallPaths = getPartialInstallPaths()
            if (partialInstallPaths.isEmpty()) return emptyList()

            return instance.gogManager.getNonInstalledGames()
                .asSequence()
                .filter { game -> !instance.activeDownloads.containsKey(game.id) }
                .filter { game ->
                    val title = game.title.ifBlank { return@filter false }
                    partialInstallPaths.contains(GOGConstants.getGameInstallPath(title))
                }
                .map { it.id }
                .toList()
        }

        fun cleanupDownload(gameId: String) {
            getInstance()?.activeDownloads?.remove(gameId)
        }

        fun cancelDownload(gameId: String): Boolean {
            val instance = getInstance()
            val downloadInfo = instance?.activeDownloads?.get(gameId)

            return if (downloadInfo != null) {
                Timber.i("Cancelling download for game: $gameId")
                downloadInfo.cancel()
                instance.activeDownloads.remove(gameId)
                Timber.d("Download cancelled for game: $gameId")
                true
            } else {
                Timber.w("No active download found for game: $gameId")
                false
            }
        }

        // ==========================================================================
        // GAME & LIBRARY OPERATIONS - Delegate to instance GOGManager
        // ==========================================================================

        fun getGOGGameOf(gameId: String): GOGGame? {
            return runBlocking(Dispatchers.IO) {
                getInstance()?.gogManager?.getGameFromDbById(gameId)
            }
        }

        suspend fun updateGOGGame(game: GOGGame) {
            getInstance()?.gogManager?.updateGame(game)
        }

        fun isGameInstalled(gameId: String): Boolean {
            return runBlocking(Dispatchers.IO) {
                val game = getInstance()?.gogManager?.getGameFromDbById(gameId)
                if (game?.isInstalled != true) {
                    return@runBlocking false
                }

                // Verify the installation is actually valid
                val (isValid, errorMessage) = getInstance()?.gogManager?.verifyInstallation(gameId)
                    ?: Pair(false, "Service not available")
                if (!isValid) {
                    Timber.w("Game $gameId marked as installed but verification failed: $errorMessage")
                }
                isValid
            }
        }

        /** Installed and its install folder has the download-complete marker, so a cancelled download keeps the game. */
        fun isCompletedInstall(gameId: String): Boolean {
            if (!isGameInstalled(gameId)) return false
            val installPath = getInstallPath(gameId)?.takeIf { it.isNotBlank() } ?: return false
            return MarkerUtils.hasMarker(installPath, Marker.DOWNLOAD_COMPLETE_MARKER)
        }

        fun getInstallPath(gameId: String): String? {
            return runBlocking(Dispatchers.IO) {
                val game = getInstance()?.gogManager?.getGameFromDbById(gameId)
                if (game?.isInstalled == true) game.installPath else null
            }
        }

        fun updateInstallPath(gameId: String, path: String) {
            runBlocking(Dispatchers.IO) {
                val manager = getInstance()?.gogManager ?: return@runBlocking
                val game = manager.getGameFromDbById(gameId) ?: return@runBlocking
                if (game.installPath != path) manager.updateGame(game.copy(installPath = path))
            }
        }

        fun verifyInstallation(gameId: String): Pair<Boolean, String?> {
            return getInstance()?.gogManager?.verifyInstallation(gameId)
                ?: Pair(false, "Service not available")
        }

        suspend fun getInstalledExe(libraryItem: LibraryItem): String {
            return getInstance()?.gogManager?.getInstalledExe(libraryItem)
                ?: ""
        }

        /**
         * Resolves the effective launch executable for a GOG game (container config or auto-detected).
         * Returns empty string if no executable can be found.
         */
        suspend fun getLaunchExecutable(appId: String, container: com.winlator.container.Container): String {
            return getInstance()?.gogManager?.getLaunchExecutable(appId, container) ?: ""
        }

        fun getGogWineStartCommand(
            libraryItem: LibraryItem,
            container: com.winlator.container.Container,
            bootToContainer: Boolean,
            appLaunchInfo: LaunchInfo?,
            envVars: com.winlator.core.envvars.EnvVars,
            guestProgramLauncherComponent: com.winlator.xenvironment.components.GuestProgramLauncherComponent,
            gameId: Int,
        ): String {
            return getInstance()?.gogManager?.getGogWineStartCommand(
                libraryItem, container, bootToContainer, appLaunchInfo, envVars, guestProgramLauncherComponent, gameId,
            ) ?: "\"explorer.exe\""
        }

        suspend fun refreshLibrary(context: Context): Result<Int> {
            return getInstance()?.gogManager?.refreshLibrary(context)
                ?: Result.failure(Exception("Service not available"))
        }

        private const val PENDING_DLC_IDS_FILE = ".pending_dlc_ids"

        /** New DLC ids of an unfinished download, kept beside it so a resume after a restart still installs them. */
        private fun readPendingDlcIds(installPath: String): Set<String> =
            File(installPath, PENDING_DLC_IDS_FILE).takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.toSet().orEmpty()

        private fun writePendingDlcIds(installPath: String, dlcIds: Set<String>) {
            try {
                File(installPath).mkdirs()
                File(installPath, PENDING_DLC_IDS_FILE).writeText(dlcIds.joinToString("\n"))
            } catch (e: Exception) {
                Timber.tag("GOG").w(e, "Failed to save pending DLC ids for $installPath")
            }
        }

        private fun clearPendingDlcIds(installPath: String) {
            File(installPath, PENDING_DLC_IDS_FILE).delete()
        }

        /**
         * @param dlcIds DLC product ids to install with the base game. The DLCs already installed
         * ([GOGManager.getInstalledDlcIds]) are always kept; null adds only the selection of an
         * unfinished download, for verify, language change and resume. DLCs are recorded as
         * installed only once the download succeeds, and only those the download actually planned.
         */
        fun downloadGame(
            context: Context,
            gameId: String,
            installPath: String,
            containerLanguage: String,
            dlcIds: Set<String>? = null,
        ): Result<DownloadInfo?> {
            val instance = getInstance() ?: return Result.failure(Exception("Service not available"))
            // The passed context may follow the OS locale; resolve user-facing strings in the app's language.
            val localizedContext = LocaleHelper.applyLanguage(context, PrefManager.appLanguage)

            // Create DownloadInfo for progress tracking
            val downloadInfo = DownloadInfo(jobCount = 1, gameId = 0, downloadingAppIds = CopyOnWriteArrayList<Int>())
            downloadInfo.setPersistencePath(installPath)

            val persistedBytes = downloadInfo.loadPersistedBytesDownloaded(installPath)
            if (persistedBytes > 0L) {
                downloadInfo.initializeBytesDownloaded(persistedBytes)
            }

            // Track in activeDownloads first
            instance.activeDownloads[gameId] = downloadInfo
            instance.notifierOrNull?.trackDownload(downloadInfo, "", NotificationHelper.NOTIFICATION_ID_GOG)

            // Register with centralized queue and auto-pause other downloads
            GameDownloadService.registerDownload(
                gameSource = GameSource.GOG,
                gameId = gameId,
                downloadInfo = downloadInfo,
                installPath = installPath,
                containerLanguage = containerLanguage,
            )

            // Launch download in service scope so it runs independently
            val job = instance.scope.launch {
                try {
                    Timber.d("[Download] Starting download for game $gameId")
                    val commonRedistDir = File(installPath, "_CommonRedist")
                    Timber.tag("GOG").d("Will install dependencies to _CommonRedist")

                    val wasInstalled = instance.gogManager.getGameFromDbById(gameId)?.isInstalled == true
                    val installedDlcIds = instance.gogManager.getInstalledDlcIds(gameId)
                    val recordedDlcIds = instance.gogManager.getRecordedDlcIds(gameId)
                    val newDlcIds = (dlcIds ?: readPendingDlcIds(installPath)) - recordedDlcIds
                    if (newDlcIds.isEmpty()) clearPendingDlcIds(installPath) else writePendingDlcIds(installPath, newDlcIds)
                    val result = instance.gogDownloadManager.downloadGame(
                        gameId = gameId,
                        installPath = File(installPath),
                        downloadInfo = downloadInfo,
                        language = containerLanguage,
                        dlcIds = installedDlcIds + newDlcIds,
                        supportDir = commonRedistDir,
                    )

                    if (result.isFailure) {
                        val error = result.exceptionOrNull()
                        Timber.e(error, "[Download] Failed for game $gameId")
                        downloadInfo.setProgress(-1.0f)

                        SnackbarManager.show(localizedContext.getString(R.string.manifest_download_failed, error?.message ?: "Unknown error"))
                    } else {
                        Timber.i("[Download] Completed successfully for game $gameId")

                        val plannedDlcIds = result.getOrDefault(emptySet())
                        if (wasInstalled && recordedDlcIds.isNotEmpty()) {
                            instance.gogManager.addInstalledDlcIds(gameId, plannedDlcIds - recordedDlcIds)
                        } else {
                            instance.gogManager.setInstalledDlcIds(gameId, plannedDlcIds)
                        }
                        val addedDlcIds = plannedDlcIds intersect newDlcIds
                        if (addedDlcIds.isNotEmpty()) {
                            MarkerUtils.removeMarker(installPath, Marker.GOG_SCRIPT_INSTALLED)
                            MarkerUtils.removeMarker(installPath, Marker.GOG_SUPPORT_INSTALLED)
                        }
                        clearPendingDlcIds(installPath)

                        // Transfer is complete - unregister from GameDownloadService
                        GameDownloadService.unregisterDownload(context, GameSource.GOG, gameId)

                        // Download cloud saves so they're ready before first launch.
                        // Status message keeps isDownloading() true so Play stays hidden during sync.
                        // A DLC added to an installed game leaves its saves to the launch sync.
                        val appId = "GOG_$gameId"
                        val numericGameId = gameId.toIntOrNull()
                        val addedDlcToInstall = wasInstalled && addedDlcIds.isNotEmpty()
                        try {
                            val gogGame = instance.gogManager.getGameFromDbById(gameId)
                            val locations = if (gogGame != null) instance.gogManager.getSaveDirectoryPath(context, appId, gogGame.title) else null
                            if (!addedDlcToInstall && numericGameId != null && !locations.isNullOrEmpty() && !ContainerUtils.isLocalSavesOnly(context, appId)) {
                                try {
                                    downloadInfo.setPostInstallSyncing(true)
                                    PluviaApp.events.emit(AndroidEvent.PostInstallSyncStatusChanged(numericGameId, true))
                                    downloadInfo.updateStatusMessage(localizedContext.getString(R.string.library_syncing_saves))
                                    syncCloudSaves(context, appId, preferredAction = "download")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Timber.e(e, "[PostInstallSync] Cloud save sync failed for game $gameId")
                                } finally {
                                    downloadInfo.setPostInstallSyncing(false)
                                    downloadInfo.updateStatusMessage(null)
                                    PluviaApp.events.emit(AndroidEvent.PostInstallSyncStatusChanged(numericGameId, false))
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.e(e, "[PostInstallSync] Cloud save sync failed for game $gameId")
                        }

                        SnackbarManager.show(localizedContext.getString(R.string.library_download_completed, instance.gogManager.getGameFromDbById(gameId)?.title?.takeIf { it.isNotBlank() } ?: gameId))
                        downloadInfo.setProgress(1.0f)
                    }
                } catch (e: CancellationException) {
                    downloadInfo.setPostInstallSyncing(false)
                    downloadInfo.updateStatusMessage(null)
                    PluviaApp.events.emit(AndroidEvent.PostInstallSyncStatusChanged(gameId.toIntOrNull() ?: -1, false))
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "[Download] Exception for game $gameId")
                    downloadInfo.setPostInstallSyncing(false)
                    downloadInfo.updateStatusMessage(null)
                    PluviaApp.events.emit(AndroidEvent.PostInstallSyncStatusChanged(gameId.toIntOrNull() ?: -1, false))

                    SnackbarManager.show(localizedContext.getString(R.string.library_download_error, e.message ?: "Unknown error"))
                } finally {
                    // Remove from activeDownloads for both success and failure
                    // so UI knows download is complete and to prevent stale entries
                    instance.activeDownloads.remove(gameId)
                    PluviaApp.events.emitJava(AndroidEvent.DownloadStatusChanged(gameId.toIntOrNull() ?: 0, false))
                    Timber.d("[Download] Finished for game $gameId, progress: ${downloadInfo.getProgress()}, active: ${downloadInfo.isActive()}")
                }
            }
            downloadInfo.setDownloadJob(job)

            return Result.success(downloadInfo)
        }

        suspend fun getDlcOptions(context: Context, gameId: String, language: String): Result<GogContentOptions> {
            val instance = getInstance() ?: return Result.failure(Exception("Service not available"))
            return instance.gogDownloadManager.getDlcOptions(context, gameId, language)
        }

        /** Whether the installed build of [gameId] differs from the latest build on its branch; see [GOGDownloadManager.isUpdatePending]. */
        suspend fun isUpdatePending(gameId: String): Boolean {
            val instance = getInstance() ?: return false
            val game = instance.gogManager.getGameFromDbById(gameId) ?: return false
            if (!game.isInstalled || game.installPath.isEmpty()) return false
            return instance.gogDownloadManager.isUpdatePending(gameId, File(game.installPath))
        }

        suspend fun refreshSingleGame(gameId: String, context: Context): Result<GOGGame?> {
            return getInstance()?.gogManager?.refreshSingleGame(gameId, context)
                ?: Result.failure(Exception("Service not available"))
        }

        /**
         * Delete/uninstall a GOG game
         * Delegates to GOGManager.deleteGame
         */
        suspend fun deleteGame(context: Context, libraryItem: LibraryItem): Result<Unit> {
            // the close-time upload reads the dir we are about to delete; see CloseSyncTracker.
            // derive the key the same way the reserve side does -- a container id can carry a
            // duplicate suffix ("GOG_123(1)") that keyOf strips, and a raw id would then miss the wait.
            app.gamenative.service.cloud.CloseSyncTracker.awaitIdle(
                app.gamenative.service.cloud.CloseSyncTracker.keyOf(GameSource.GOG, libraryItem.gameId),
            )
            val gogManager = getInstance()?.gogManager ?: return Result.failure(Exception("Service not available"))
            app.gamenative.shadercache.FossilizeManager.dropStagedPool(context, "gog", libraryItem.gameId.toString())
            return gogManager.deleteGame(context, libraryItem)
        }

        /**
         * Sync GOG cloud saves for a game
         * @param context Android context
         * @param appId Game app ID (e.g., "gog_123456")
         * @param preferredAction Preferred sync action: "download", "upload", or "none"
         * @return true if sync succeeded, false otherwise
         */
        suspend fun syncCloudSaves(
            context: Context,
            appId: String,
            preferredAction: String = "none",
            // false keeps wine cloud accretive; see GOGCloudSavesManager.syncSaves.
            chromiumProfileSync: Boolean = false,
        ): Boolean = withContext(Dispatchers.IO) {
            try {
                Timber.tag("GOG").d("[Cloud Saves] syncCloudSaves called for $appId with action: $preferredAction")

                // Check if there's already a sync in progress for this appId
                val serviceInstance = getInstance()
                if (serviceInstance == null) {
                    Timber.tag("GOG").e("[Cloud Saves] Service instance not available for sync start")
                    return@withContext false
                }

                if (!serviceInstance.gogManager.startSync(appId)) {
                    Timber.tag("GOG").w("[Cloud Saves] Sync already in progress for $appId, skipping duplicate sync")
                    return@withContext false
                }

                try {
                    val instance = getInstance()
                    if (instance == null) {
                        Timber.tag("GOG").e("[Cloud Saves] Service instance not available")
                        return@withContext false
                    }

                    if (!GOGAuthManager.hasStoredCredentials(context)) {
                        Timber.tag("GOG").e("[Cloud Saves] Cannot sync saves: not authenticated")
                        return@withContext false
                    }

                    val authConfigPath = GOGAuthManager.getAuthConfigPath(context)
                    Timber.tag("GOG").d("[Cloud Saves] Using auth config path: $authConfigPath")

                    // Get game info
                    val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
                    Timber.tag("GOG").d("[Cloud Saves] Extracted game ID: $gameId from appId: $appId")
                    val game = instance.gogManager.getGameFromDbById(gameId.toString())

                    if (game == null) {
                        Timber.tag("GOG").e("[Cloud Saves] Game not found for appId: $appId")
                        return@withContext false
                    }
                    Timber.tag("GOG").d("[Cloud Saves] Found game: ${game.title}")

                    // Get save directory paths (Android runs games through Wine, so always Windows)
                    Timber.tag("GOG").d("[Cloud Saves] Resolving save directory paths for $appId")
                    val saveLocations = instance.gogManager.getSaveDirectoryPath(context, appId, game.title)

                    if (saveLocations == null || saveLocations.isEmpty()) {
                        Timber.tag("GOG").w("[Cloud Saves] No save locations found for game $appId (cloud saves may not be enabled)")
                        return@withContext false
                    }
                    Timber.tag("GOG").i("[Cloud Saves] Found ${saveLocations.size} save location(s) for $appId")

                    var allSucceeded = true
                    val backupSession = CloudSaveBackupManager.session(context, CloudSaveBackupManager.PROVIDER_GOG, gameId.toString()) {
                        saveLocations.map { CloudSaveBackupManager.BackupRoot(it.name, java.io.File(it.location)) }
                    }

                    // Sync each save location
                    for ((index, location) in saveLocations.withIndex()) {
                        try {
                            Timber.tag("GOG").d("[Cloud Saves] Processing location ${index + 1}/${saveLocations.size}: '${location.name}'")

                            // Log directory state BEFORE sync
                            try {
                                val saveDir = java.io.File(location.location)
                                Timber.tag("GOG").d("[Cloud Saves] [BEFORE] Checking directory: ${location.location}")
                                Timber.tag("GOG").d("[Cloud Saves] [BEFORE] Directory exists: ${saveDir.exists()}, isDirectory: ${saveDir.isDirectory}")
                                if (saveDir.exists() && saveDir.isDirectory) {
                                    val filesBefore = saveDir.listFiles()
                                    if (filesBefore != null && filesBefore.isNotEmpty()) {
                                        Timber.tag("GOG").i(
                                            "[Cloud Saves] [BEFORE] ${filesBefore.size} files in '${location.name}': ${filesBefore.joinToString(", ") {
                                                it.name
                                            }}",
                                        )
                                    } else {
                                        Timber.tag("GOG").i("[Cloud Saves] [BEFORE] Directory '${location.name}' is empty")
                                    }
                                } else {
                                    Timber.tag("GOG").i("[Cloud Saves] [BEFORE] Directory '${location.name}' does not exist yet")
                                }
                            } catch (e: Exception) {
                                Timber.tag("GOG").e(e, "[Cloud Saves] [BEFORE] Failed to check directory")
                            }

                            // Get stored timestamp for this location
                            val timestampStr = instance.gogManager.getCloudSaveSyncTimestamp(appId, location.name)
                            val timestamp = timestampStr.toLongOrNull() ?: 0L

                            Timber.tag("GOG").i("[Cloud Saves] Syncing '${location.name}' for game $gameId (clientId: ${location.clientId}, path: ${location.location}, timestamp: $timestamp, action: $preferredAction)")

                            // Validate clientSecret is available
                            if (location.clientSecret.isEmpty()) {
                                Timber.tag("GOG").e("[Cloud Saves] Missing clientSecret for '${location.name}', skipping sync")
                                continue
                            }

                            val cloudSavesManager = GOGCloudSavesManager(context)
                            val newTimestamp = cloudSavesManager.syncSaves(
                                clientId = location.clientId,
                                clientSecret = location.clientSecret,
                                localPath = location.location,
                                dirname = location.name,
                                lastSyncTimestamp = timestamp,
                                preferredAction = preferredAction,
                                beforeOverwrite = { backupSession.ensure() },
                                chromiumProfileSync = chromiumProfileSync,
                            )

                            if (newTimestamp != timestamp) {
                                if (newTimestamp > 0) {
                                    // Success - store new timestamp
                                    instance.gogManager.setCloudSaveSyncTimestamp(appId, location.name, newTimestamp.toString())
                                    Timber.tag("GOG").d("[Cloud Saves] Updated timestamp for '${location.name}': $newTimestamp")

                                    // Log the save files in the directory after sync
                                    try {
                                        val saveDir = java.io.File(location.location)
                                        if (saveDir.exists() && saveDir.isDirectory) {
                                            val files = saveDir.listFiles()
                                            if (files != null && files.isNotEmpty()) {
                                                val fileList = files.joinToString(", ") { it.name }
                                                Timber.tag("GOG")
                                                    .i("[Cloud Saves] [$preferredAction] Files in '${location.name}': $fileList (${files.size} files)")

                                                // Log detailed file info
                                                files.forEach { file ->
                                                    val size = if (file.isFile) "${file.length()} bytes" else "directory"
                                                    Timber.tag("GOG").d("[Cloud Saves] [$preferredAction]   - ${file.name} ($size)")
                                                }
                                            } else {
                                                Timber.tag("GOG")
                                                    .w("[Cloud Saves] [$preferredAction] Directory '${location.name}' is empty at: ${location.location}")
                                            }
                                        } else {
                                            Timber.tag("GOG")
                                                .w("[Cloud Saves] [$preferredAction] Directory not found: ${location.location}")
                                        }
                                    } catch (e: Exception) {
                                        Timber.tag("GOG").e(e, "[Cloud Saves] Failed to list files in directory: ${location.location}")
                                    }

                                    Timber.tag("GOG")
                                        .i("[Cloud Saves] Successfully synced save location '${location.name}' for game $gameId")
                                } else {
                                    Timber.tag("GOG")
                                        .e("[Cloud Saves] Failed to sync save location '${location.name}' for game $gameId (timestamp: $newTimestamp)")
                                    allSucceeded = false
                                }
                            } else {
                                Timber.tag("GOG").i("[Cloud Saves] No save changes found for $appId")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.tag("GOG").e(e, "[Cloud Saves] Exception syncing save location '${location.name}' for game $gameId")
                            allSucceeded = false
                        }
                    }

                    if (allSucceeded) {
                        Timber.tag("GOG").i("[Cloud Saves] All save locations synced successfully for $appId")
                        return@withContext true
                    } else {
                        Timber.tag("GOG").w("[Cloud Saves] Some save locations failed to sync for $appId")
                        return@withContext false
                    }
                } finally {
                    // Always end the sync, even if an exception occurred
                    getInstance()?.gogManager?.endSync(appId)
                    Timber.tag("GOG").d("[Cloud Saves] Sync completed and lock released for $appId")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag("GOG").e(e, "[Cloud Saves] Failed to sync cloud saves for App ID: $appId")
                return@withContext false
            }
        }

        data class GogConflict(
            val localTimestamp: Long,
            val remoteTimestamp: Long,
        )

        /**
         * Check every save location for a conflict (both local and cloud changed since the last
         * sync) WITHOUT uploading or downloading anything. Returns the first conflicting location's
         * timestamps (millis), or null if there is no conflict.
         *
         * Takes the per-app sync lock (startSync/endSync) for the duration of the read so it never
         * observes a half-synced snapshot: a concurrent syncSaves mutates local files, remote
         * metadata, and the stored timestamp, any of which would otherwise yield a wrong result.
         * If a sync is already running for this app, skips detection and returns null — that sync
         * reconciles state, and a real conflict surfaces on a later launch.
         */
        suspend fun detectCloudSaveConflict(
            context: Context,
            appId: String,
            // true only from the html5 pre-launch path.
            chromiumProfileSync: Boolean = false,
        ): GogConflict? = withContext(Dispatchers.IO) {
            val instance = getInstance() ?: return@withContext null
            if (!GOGAuthManager.hasStoredCredentials(context)) return@withContext null

            if (!instance.gogManager.startSync(appId)) {
                Timber.tag("GOG").d("[Cloud Saves] Sync already in progress for $appId, skipping conflict detection")
                return@withContext null
            }
            try {
                val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
                val game = instance.gogManager.getGameFromDbById(gameId.toString()) ?: return@withContext null
                val saveLocations = instance.gogManager.getSaveDirectoryPath(context, appId, game.title)
                    ?: return@withContext null
                val manager = GOGCloudSavesManager(context)

                for (location in saveLocations) {
                    if (location.clientSecret.isEmpty()) continue
                    val timestamp = instance.gogManager
                        .getCloudSaveSyncTimestamp(appId, location.name).toLongOrNull() ?: 0L
                    val conflict = manager.detectConflict(
                        chromiumProfileSync = chromiumProfileSync,
                        clientId = location.clientId,
                        clientSecret = location.clientSecret,
                        localPath = location.location,
                        dirname = location.name,
                        lastSyncTimestamp = timestamp,
                    )
                    if (conflict != null) {
                        Timber.tag("GOG").i("[Cloud Saves] Conflict in '${location.name}' for $appId")
                        return@withContext GogConflict(conflict.localTimestamp, conflict.remoteTimestamp)
                    }
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag("GOG").e(e, "[Cloud Saves] Conflict detection failed for $appId")
                null
            } finally {
                instance.gogManager.endSync(appId)
            }
        }
    }

    private lateinit var notificationHelper: NotificationHelper

    private val notifierOrNull: NotificationHelper? get() = if (::notificationHelper.isInitialized) notificationHelper else null

    @Inject
    lateinit var gogManager: GOGManager

    @Inject
    lateinit var gogDownloadManager: GOGDownloadManager

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Track active downloads by game ID
    private val activeDownloads = ConcurrentHashMap<String, DownloadInfo>()

    private val onEndProcess: (AndroidEvent.EndProcess) -> Unit = { stop() }

    // GOGManager is injected by Hilt
    override fun onCreate() {
        super.onCreate()
        instance = this

        // Initialize notification helper for foreground service
        notificationHelper = NotificationHelper(applicationContext)
        PluviaApp.events.on<AndroidEvent.EndProcess, Unit>(onEndProcess)
        PluviaApp.events.emit(AndroidEvent.ServiceReady)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Timber.d("[GOGService] onStartCommand() - action: ${intent?.action}")

        // Start as foreground service
        val notification = notificationHelper.createServiceNotification(NotificationHelper.NOTIFICATION_ID_GOG, "Connected")
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                startForeground(NotificationHelper.NOTIFICATION_ID_GOG, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NotificationHelper.NOTIFICATION_ID_GOG, notification)
            }
            notificationHelper.markActive(NotificationHelper.NOTIFICATION_ID_GOG)
        } catch (e: Exception) {
            Timber.w(e, "[GOGService] startForeground not allowed, continuing as a background service")
        }

        // Determine if we should sync based on the action
        val shouldSync = when (intent?.action) {
            ACTION_MANUAL_SYNC -> {
                Timber.i("[GOGService] Manual sync requested - bypassing throttle")
                true
            }

            ACTION_SYNC_LIBRARY -> {
                Timber.i("[GOGService] Automatic sync requested")
                true
            }

            null -> {
                // Service restarted by Android with null intent (START_STICKY behavior)
                // Only sync if we haven't done initial sync yet, or if it's been a while
                val timeSinceLastSync = System.currentTimeMillis() - lastSyncTimestamp
                val shouldResync = !hasPerformedInitialSync || timeSinceLastSync >= SYNC_THROTTLE_MILLIS

                if (shouldResync) {
                    Timber.i("[GOGService] Service restarted by Android - performing sync (hasPerformedInitialSync=$hasPerformedInitialSync, timeSinceLastSync=${timeSinceLastSync}ms)")
                    true
                } else {
                    Timber.d("[GOGService] Service restarted by Android - skipping sync (throttled)")
                    false
                }
            }

            else -> {
                // Service started without sync action (e.g., just to keep it alive)
                Timber.d("[GOGService] Service started without sync action")
                false
            }
        }

        // Start background library sync if requested
        if (shouldSync && (backgroundSyncJob == null || backgroundSyncJob?.isActive != true)) {
            Timber.i("[GOGService] Starting background library sync")
            backgroundSyncJob?.cancel() // Cancel any existing job
            backgroundSyncJob = scope.launch {
                try {
                    setSyncInProgress(true)
                    Timber.d("[GOGService]: Starting background library sync")

                    val syncResult = gogManager.startBackgroundSync(applicationContext)
                    if (syncResult.isFailure) {
                        Timber.w("[GOGService]: Failed to start background sync: ${syncResult.exceptionOrNull()?.message}")
                    } else {
                        Timber.i("[GOGService]: Background library sync completed successfully")
                        // Update last sync timestamp on successful sync
                        lastSyncTimestamp = System.currentTimeMillis()
                        // Mark that initial sync has been performed
                        hasPerformedInitialSync = true
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "[GOGService]: Exception starting background sync")
                } finally {
                    setSyncInProgress(false)
                }
            }
        } else if (shouldSync) {
            Timber.d("[GOGService] Background sync already in progress, skipping")
        }

        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        Timber.w("[GOGService] Foreground service timeout reached, restarting...")
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        PluviaApp.events.off<AndroidEvent.EndProcess, Unit>(onEndProcess)

        // Cancel sync operations
        backgroundSyncJob?.cancel()
        setSyncInProgress(false)

        scope.cancel() // Cancel any ongoing operations
        stopForeground(STOP_FOREGROUND_REMOVE)
        notificationHelper.cancel(NotificationHelper.NOTIFICATION_ID_GOG)
        instance = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!hasActiveOperations()) {
            Timber.tag("GOG").i("Task removed and no active work — stopping service")
            stopSelf()
        } else {
            Timber.tag("GOG").i("Task removed but active work exists — keeping service alive")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
