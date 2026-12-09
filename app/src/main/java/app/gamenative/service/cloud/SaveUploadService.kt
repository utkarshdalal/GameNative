package app.gamenative.service.cloud

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.gamenative.NetworkMonitor
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.events.AndroidEvent
import app.gamenative.service.NotificationActionReceiver
import app.gamenative.service.NotificationHelper
import app.gamenative.service.SteamService
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

class SaveUploadService : Service() {

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var job: Job? = null
    private var localized: Context? = null

    private val onEndProcess: (AndroidEvent.EndProcess) -> Unit = { finish() }

    override fun onCreate() {
        super.onCreate()
        try {
            localized = LocaleHelper.applyLanguage(this, PrefManager.appLanguage)
            NotificationHelper.createServiceChannel(this)
        } catch (e: Exception) {
            Timber.tag(TAG).w("setup failed: ${e.javaClass.simpleName}")
        }
        PluviaApp.events.on<AndroidEvent.EndProcess, Unit>(onEndProcess)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(
                NotificationHelper.NOTIFICATION_ID_SAVE_UPLOAD,
                notification(null, R.string.save_upload_waiting),
            )
        } catch (e: Exception) {
            Timber.tag(TAG).w("startForeground failed: ${e.javaClass.simpleName}")
            PendingSaveUploads.waiting = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive != true) {
            job = scope.launch {
                drain()
                finish()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        finish()
    }

    override fun onDestroy() {
        PluviaApp.events.off<AndroidEvent.EndProcess, Unit>(onEndProcess)
        scope.cancel()
        PendingSaveUploads.waiting = false
        stopIdleStoreServices()
        super.onDestroy()
    }

    private fun finish() {
        job?.cancel()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Timber.tag(TAG).w("stopForeground failed: ${e.javaClass.simpleName}")
        }
        stopSelf()
    }

    private suspend fun drain() {
        while (true) {
            val pending = PendingSaveUploads.all(this)
            if (pending.isEmpty()) return
            val dropped = pending.filterNot {
                runCatching { ContainerUtils.hasContainer(this, it) && ExitCloudSync.canWait(this, it) }.getOrDefault(false)
            }
            if (dropped.isNotEmpty()) {
                dropped.forEach { PendingSaveUploads.remove(this, it) }
                continue
            }
            val appId = pending.firstOrNull { ExitCloudSync.isReady(this, it) }
            if (appId == null) {
                show(pending.first(), R.string.save_upload_waiting)
                awaitChange(pending)
                continue
            }
            show(appId, R.string.save_upload_uploading)
            Timber.tag(TAG).i("Uploading save for $appId")
            try {
                ExitCloudSync.run(applicationContext, appId)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.tag(TAG).w(t, "Save upload failed for $appId")
            }
            if (ExitCloudSync.isReady(this, appId)) PendingSaveUploads.remove(this, appId)
        }
    }

    private suspend fun awaitChange(pending: Set<String>) {
        if (!NetworkMonitor.hasInternet.value) {
            NetworkMonitor.hasInternet.first { it }
            return
        }
        if (pending.any { GameSource.STEAM.matches(it) } && !SteamService.isRunning) {
            try {
                startService(Intent(this, SteamService::class.java))
            } catch (e: Exception) {
                Timber.tag(TAG).w("Steam service start failed: ${e.javaClass.simpleName}")
            }
        }
        delay(RECHECK_MS)
    }

    private fun stopIdleStoreServices() {
        if (!SteamService.autoStopWhenIdle) return
        if (SteamService.isRunning && !SteamService.hasActiveOperations() && !SteamService.keepAlive &&
            !SteamService.isLoginInProgress && !SteamService.isImporting
        ) {
            SteamService.stop()
        }
        if (GOGService.isRunning && !GOGService.hasActiveOperations()) GOGService.stop()
        if (EpicService.isRunning && !EpicService.hasActiveOperations()) EpicService.stop()
    }

    private suspend fun show(appId: String, textRes: Int) {
        val built = withContext(Dispatchers.IO) { notification(appId, textRes) }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NotificationHelper.NOTIFICATION_ID_SAVE_UPLOAD, built)
    }

    private fun notification(appId: String?, textRes: Int): Notification {
        val context = localized ?: this
        val name = appId?.let { runCatching { ContainerUtils.resolveGameName(it) }.getOrNull() }
            .orEmpty().ifBlank { context.getString(R.string.app_name) }
        val text = context.getString(textRes)
        val cancelIntent = PendingIntent.getBroadcast(
            this,
            REQUEST_CANCEL,
            Intent(this, NotificationActionReceiver::class.java).setAction(NotificationHelper.ACTION_CANCEL_SAVE_UPLOAD),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, NotificationHelper.CHANNEL_SERVICE)
            .setContentTitle(name)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(if (PrefManager.useAltNotificationIcon) R.drawable.ic_notification_alt else R.drawable.ic_notification)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(0, 0, true)
            .addAction(0, context.getString(R.string.save_upload_cancel), cancelIntent)
            .build()
    }

    companion object {
        private const val TAG = "SaveUpload"
        private const val RECHECK_MS = 10_000L
        private const val REQUEST_CANCEL = 7311

        fun enqueue(context: Context, appId: String): Boolean {
            if (!ExitCloudSync.canWait(context, appId)) return false
            PendingSaveUploads.add(context, appId)
            start(context)
            return true
        }

        fun resume(context: Context) {
            if (PendingSaveUploads.all(context).isNotEmpty()) start(context)
        }

        fun cancel(context: Context) {
            PendingSaveUploads.clear(context)
            try {
                context.stopService(Intent(context, SaveUploadService::class.java))
            } catch (e: Exception) {
                Timber.tag(TAG).w("stop failed: ${e.javaClass.simpleName}")
            }
        }

        private fun start(context: Context) {
            try {
                val appContext = context.applicationContext
                ContextCompat.startForegroundService(appContext, Intent(appContext, SaveUploadService::class.java))
                PendingSaveUploads.waiting = true
            } catch (e: Exception) {
                Timber.tag(TAG).w("start failed: ${e.javaClass.simpleName}")
            }
        }
    }
}
