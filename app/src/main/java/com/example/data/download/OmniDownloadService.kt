package com.example.data.download

import android.app.Notification
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import com.example.OmniStreamApp
import com.example.R

/**
 * Play-compliant foreground Media3 DownloadService (`foregroundServiceType="dataSync"`)
 * displaying live download notification progress and supporting pause, resume, cancel, and delete.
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

    override fun getDownloadManager(): DownloadManager = engine.downloadManager

    override fun getScheduler(): Scheduler? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            PlatformScheduler(this, JOB_ID)
        } else {
            null
        }

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        val message = when {
            notMetRequirements != 0 -> getString(R.string.download_waiting_wifi)
            downloads.size == 1 -> getString(R.string.download_in_progress_single)
            else -> getString(R.string.download_in_progress_multiple, downloads.size)
        }
        return engine.notificationHelper.buildProgressNotification(
            this,
            android.R.drawable.stat_sys_download,
            /* contentIntent = */ null,
            message,
            downloads,
            notMetRequirements,
        )
    }

    companion object {
        const val FOREGROUND_NOTIFICATION_ID = 4201
        private const val JOB_ID = 4202
    }
}
