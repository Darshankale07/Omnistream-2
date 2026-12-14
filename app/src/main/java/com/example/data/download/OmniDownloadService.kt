package com.example.data.download

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import com.example.MainActivity
import com.example.OmniStreamApp
import com.example.R
import com.example.core.AppLogger
import kotlin.math.roundToInt

/**
 * Play-compliant, Android 13–16 safe foreground Media3 [DownloadService]
 * (`foregroundServiceType="dataSync"`) supporting:
 * - [PlatformScheduler] auto-resume when Wi-Fi / network requirements are satisfied.
 * - Live progress notification showing episode/movie title, percentage, and Pause / Cancel actions.
 * - Completed & failed notifications that deep-link directly into the Downloads screen.
 * - Graceful Android 15+ (API 35+) `onTimeout(startId, fgsType)` handling that pauses active
 *   downloads and stops the service cleanly before OS time-limit enforcement.
 */
@OptIn(UnstableApi::class)
class OmniDownloadService : DownloadService(
    FOREGROUND_NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    OmniDownloadEngine.DOWNLOAD_NOTIFICATION_CHANNEL_ID,
    R.string.download_notification_channel_name,
    R.string.download_notification_channel_desc,
) {
    private val engine: OmniDownloadEngine
        get() = (application as OmniStreamApp).container.omniDownloadEngine

    private var terminalNotificationListener: TerminalStateNotificationHelper? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ACTIVE -> {
                engine.pauseAllActiveDownloads(OmniDownloadEngine.STOP_REASON_USER_PAUSED)
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ACTIVE -> {
                val targetId = intent.getStringExtra(EXTRA_DOWNLOAD_ID)
                if (!targetId.isNullOrBlank()) {
                    runCatching { engine.downloadManager.removeDownload(targetId) }
                } else {
                    engine.downloadManager.currentDownloads
                        .filter { it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED }
                        .forEach { dl -> runCatching { engine.downloadManager.removeDownload(dl.request.id) } }
                }
                return START_NOT_STICKY
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun getDownloadManager(): DownloadManager {
        val manager = engine.downloadManager
        if (terminalNotificationListener == null) {
            val helper = TerminalStateNotificationHelper(
                context = applicationContext,
                engine = engine,
                notificationHelper = engine.notificationHelper,
                firstNotificationId = FOREGROUND_NOTIFICATION_ID + 1,
            )
            manager.addListener(helper)
            terminalNotificationListener = helper
        }
        return manager
    }

    override fun onDestroy() {
        terminalNotificationListener?.let { listener ->
            runCatching { engine.downloadManager.removeListener(listener) }
        }
        terminalNotificationListener = null
        super.onDestroy()
    }

    override fun getScheduler(): Scheduler? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            PlatformScheduler(this, JOB_ID)
        } else {
            null
        }

    /**
     * Android 15+ (API 35+) dataSync foreground service timeout handler:
     * pauses active downloads cleanly and stops the service instead of crashing with
     * ForegroundServiceDidNotStopInTimeException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLogger.w("OmniDownloadService", "FGS dataSync timeout reached (type=$fgsType); pausing downloads cleanly")
        runCatching {
            engine.pauseAllActiveDownloads(OmniDownloadEngine.STOP_REASON_FGS_TIMEOUT)
        }
        stopSelf(startId)
    }

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        val activeDownload = downloads.firstOrNull { it.state == Download.STATE_DOWNLOADING }
            ?: downloads.firstOrNull()
        val activeTitle = activeDownload?.let { engine.getDisplayTitleForNotification(it) }
        val pct = activeDownload?.percentDownloaded?.takeIf { it >= 0f && it <= 100f }?.roundToInt()

        val message = when {
            notMetRequirements != 0 -> getString(R.string.download_waiting_wifi)
            downloads.size == 1 && !activeTitle.isNullOrBlank() && pct != null ->
                "$activeTitle • $pct%"
            downloads.size == 1 && !activeTitle.isNullOrBlank() ->
                activeTitle
            downloads.size > 1 && !activeTitle.isNullOrBlank() ->
                "$activeTitle (+${downloads.size - 1} more)"
            else -> getString(R.string.download_in_progress_multiple, downloads.size.coerceAtLeast(1))
        }

        val contentIntent = buildOpenDownloadsPendingIntent(this)
        val baseNotification = engine.notificationHelper.buildProgressNotification(
            this,
            android.R.drawable.stat_sys_download,
            contentIntent,
            message,
            downloads,
            notMetRequirements,
        )

        // Attach Pause and Cancel quick actions cleanly on API 24+
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                val pauseIntent = PendingIntent.getService(
                    this,
                    REQUEST_CODE_PAUSE,
                    Intent(this, OmniDownloadService::class.java).setAction(ACTION_PAUSE_ACTIVE),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val cancelIntent = PendingIntent.getService(
                    this,
                    REQUEST_CODE_CANCEL,
                    Intent(this, OmniDownloadService::class.java)
                        .setAction(ACTION_CANCEL_ACTIVE)
                        .putExtra(EXTRA_DOWNLOAD_ID, activeDownload?.request?.id),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                Notification.Builder.recoverBuilder(this, baseNotification)
                    .addAction(
                        Notification.Action.Builder(
                            null,
                            getString(R.string.download_action_pause),
                            pauseIntent,
                        ).build(),
                    )
                    .addAction(
                        Notification.Action.Builder(
                            null,
                            getString(R.string.action_cancel),
                            cancelIntent,
                        ).build(),
                    )
                    .build()
            }.getOrDefault(baseNotification)
        } else {
            baseNotification
        }
    }

    private class TerminalStateNotificationHelper(
        private val context: Context,
        private val engine: OmniDownloadEngine,
        private val notificationHelper: DownloadNotificationHelper,
        firstNotificationId: Int,
    ) : DownloadManager.Listener {
        private var nextNotificationId = firstNotificationId

        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            if (download.state != Download.STATE_COMPLETED && download.state != Download.STATE_FAILED) {
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            val title = engine.getDisplayTitleForNotification(download)
            val contentIntent = buildOpenDownloadsPendingIntent(context)
            val notification = if (download.state == Download.STATE_COMPLETED) {
                notificationHelper.buildDownloadCompletedNotification(
                    context,
                    android.R.drawable.stat_sys_download_done,
                    contentIntent,
                    title,
                )
            } else {
                notificationHelper.buildDownloadFailedNotification(
                    context,
                    android.R.drawable.stat_notify_error,
                    contentIntent,
                    title,
                )
            }
            runCatching {
                NotificationManagerCompat.from(context).notify(nextNotificationId++, notification)
            }
        }
    }

    companion object {
        const val FOREGROUND_NOTIFICATION_ID = 4201
        const val EXTRA_OPEN_DOWNLOADS = "com.example.EXTRA_OPEN_DOWNLOADS"
        private const val EXTRA_DOWNLOAD_ID = "com.example.EXTRA_DOWNLOAD_ID"
        private const val ACTION_PAUSE_ACTIVE = "com.example.action.DOWNLOAD_PAUSE_ACTIVE"
        private const val ACTION_CANCEL_ACTIVE = "com.example.action.DOWNLOAD_CANCEL_ACTIVE"
        private const val JOB_ID = 4202
        private const val REQUEST_CODE_OPEN_DOWNLOADS = 4210
        private const val REQUEST_CODE_PAUSE = 4211
        private const val REQUEST_CODE_CANCEL = 4212

        fun buildOpenDownloadsPendingIntent(context: Context): PendingIntent {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_DOWNLOADS, true)
            }
            return PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_DOWNLOADS,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
