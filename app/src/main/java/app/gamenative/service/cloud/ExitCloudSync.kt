package app.gamenative.service.cloud

import android.content.Context
import app.gamenative.NetworkMonitor
import app.gamenative.data.GameSource
import app.gamenative.enums.PathType
import app.gamenative.service.SteamService
import app.gamenative.service.epic.EpicCloudSavesManager
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.service.store.StoreGames
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.SteamUtils
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

object ExitCloudSync {

    fun isReady(context: Context, appId: String): Boolean = isReady(
        source = ContainerUtils.extractGameSourceFromContainerId(appId),
        hasInternet = NetworkMonitor.hasInternet.value,
        steamLoggedIn = SteamService.isConnected && SteamService.isLoggedIn,
        gogRunning = GOGService.isRunning,
        epicRunning = EpicService.isRunning,
    )

    internal fun isReady(
        source: GameSource,
        hasInternet: Boolean,
        steamLoggedIn: Boolean,
        gogRunning: Boolean,
        epicRunning: Boolean,
    ): Boolean = hasInternet && when (source) {
        GameSource.STEAM -> steamLoggedIn
        GameSource.GOG -> gogRunning
        GameSource.EPIC -> epicRunning
        else -> true
    }

    fun canWait(context: Context, appId: String): Boolean {
        val source = ContainerUtils.extractGameSourceFromContainerId(appId)
        return when (source) {
            GameSource.STEAM -> SteamUtils.hasStoredCredentials()
            GameSource.GOG -> GOGService.hasStoredCredentials(context)
            GameSource.EPIC -> EpicService.hasStoredCredentials(context)
            else -> StoreGames.isStore(source) && StoreGames.isSignedIn(context, source)
        }
    }

    suspend fun run(context: Context, appId: String) {
        val gameSource = ContainerUtils.extractGameSourceFromContainerId(appId)
        val gameId = ContainerUtils.extractGameIdFromContainerId(appId)
        val storeGame = if (StoreGames.isStore(gameSource)) StoreGames.game(gameId) else null
        if (storeGame != null) {
            try {
                withContext(Dispatchers.IO) {
                    StoreGames.adapter(storeGame)?.afterExit(context, ContainerUtils.getContainer(context, appId), storeGame)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.tag("Exit").w(t, "Store exit handling failed for $appId")
            }
            return
        }

        if (gameSource == GameSource.GOG) {
            Timber.tag("GOG").i("[Cloud Saves] GOG Game detected for $appId — syncing cloud saves after close")
            withContext(Dispatchers.IO) {
                try {
                    // mirror-delete only for html5; wine stays accretive.
                    val isHtml5 = app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId)
                    val syncSuccess = GOGService.syncCloudSaves(
                        context = context,
                        appId = appId,
                        preferredAction = "upload",
                        chromiumProfileSync = isHtml5,
                    )
                    if (syncSuccess) {
                        Timber.tag("GOG").i("[Cloud Saves] Upload sync completed successfully for $appId")
                    } else {
                        Timber.tag("GOG").w("[Cloud Saves] Upload sync failed for $appId")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag("GOG").e(e, "[Cloud Saves] Exception during upload sync for $appId")
                }
            }
            return
        }

        if (gameSource == GameSource.EPIC) {
            Timber.tag("Epic").i("[Cloud Saves] Epic Game detected for $appId — syncing cloud saves after close")
            withContext(Dispatchers.IO) {
                try {
                    // mirror-delete + chromium-internal filter only for html5; wine stays unfiltered.
                    val isHtml5 = app.gamenative.html5.host.Html5Routing.isHtml5App(context, appId)
                    val syncSuccess = EpicCloudSavesManager.syncCloudSaves(
                        context = context,
                        appId = gameId,
                        preferredAction = "upload",
                        chromiumProfileSync = isHtml5,
                    )
                    if (syncSuccess) {
                        Timber.tag("Epic").i("[Cloud Saves] Upload sync completed successfully for $gameId")
                    } else {
                        Timber.tag("Epic").w("[Cloud Saves] Upload sync failed for $gameId")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag("Epic").e(e, "[Cloud Saves] Exception during upload sync for $gameId")
                }
            }
            return
        }

        if (gameSource == GameSource.STEAM) {
            try {
                val container = withContext(Dispatchers.IO) {
                    ContainerUtils.getContainer(context, appId)
                }
                // leveldb churns files on compaction; propagate deletes so cloud doesn't keep stale
                // .ldb/MANIFEST-* that break desktop. wine keeps the accretive default.
                val isHtml5 = container.runtime == com.winlator.container.Container.RUNTIME_WEBVIEW
                SteamService.closeApp(context, gameId, isOffline = false, chromiumProfileSync = isHtml5) { prefix ->
                    PathType.from(prefix).toAbsPath(container, gameId, SteamService.userSteamId!!.accountID)
                }.await()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.tag("Steam").e(t, "[Cloud Saves] Exception during close app sync for $gameId")
            }
            pushEaCloudSaves(context, appId, gameId)
            pushRockstarCloudSaves(context, appId, gameId)
            pushUbisoftCloudSaves(context, appId, gameId)
        }
    }

    private suspend fun pushEaCloudSaves(context: Context, appId: String, gameId: Int) {
        try {
            withContext(Dispatchers.IO) {
                val container = ContainerUtils.getContainer(context, appId)
                app.gamenative.service.ea.EaCloudSavesManager.syncAfterExit(context, container, gameId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.tag("EA").w("Cloud save push failed for $gameId: ${t.javaClass.simpleName}")
        }
    }

    private suspend fun pushRockstarCloudSaves(context: Context, appId: String, gameId: Int) {
        try {
            withContext(Dispatchers.IO) {
                val gameDir = File(SteamService.getAppDirPath(gameId))
                if (!app.gamenative.service.rockstar.RockstarLaunchSupport.isRockstarTitle(gameDir)) return@withContext
                val container = ContainerUtils.getContainer(context, appId)
                app.gamenative.service.rockstar.RockstarCloudSavesManager.syncAfterExit(context, container, gameDir)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.tag("RockstarCloud").w("Cloud save push failed for $gameId: ${t.javaClass.simpleName}")
        }
    }

    private suspend fun pushUbisoftCloudSaves(context: Context, appId: String, gameId: Int) {
        try {
            withContext(Dispatchers.IO) {
                if (!app.gamenative.service.ubisoft.UbisoftLaunchSupport.isUbisoftTitle(File(SteamService.getAppDirPath(gameId)))) return@withContext
                val container = ContainerUtils.getContainer(context, appId)
                app.gamenative.service.ubisoft.UbisoftCloudSavesManager.syncAfterExit(context, container, gameId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.tag("UbisoftCloud").w("Cloud save push failed for $gameId: ${t.javaClass.simpleName}")
        }
    }
}
