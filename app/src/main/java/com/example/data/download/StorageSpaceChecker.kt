package com.example.data.download

import android.os.StatFs
import java.io.File

/**
 * Checks available internal storage via [StatFs] before starting a Media3 offline download.
 */
object StorageSpaceChecker {
    const val MIN_REQUIRED_FREE_BYTES: Long = 500L * 1024L * 1024L // 500 MB

    fun getAvailableBytes(directory: File): Long = runCatching {
        val target = if (directory.exists()) directory else (directory.parentFile ?: directory)
        val statFs = StatFs(target.absolutePath)
        if (statFs.totalBytes > 0L) {
            statFs.availableBytes.coerceAtLeast(0L)
        } else {
            val usable = target.usableSpace
            if (usable > 0L) usable else Long.MAX_VALUE
        }
    }.getOrDefault(Long.MAX_VALUE)

    fun hasEnoughStorage(
        availableBytes: Long,
        minRequiredBytes: Long = MIN_REQUIRED_FREE_BYTES,
    ): Boolean = availableBytes >= minRequiredBytes

    fun formatFreeMb(bytes: Long): Long = (bytes / (1024L * 1024L)).coerceAtLeast(0L)
}

sealed interface DownloadEnqueueResult {
    data class Enqueued(val item: OfflineDownloadItem) : DownloadEnqueueResult
    data class InsufficientStorage(
        val availableBytes: Long,
        val requiredBytes: Long = StorageSpaceChecker.MIN_REQUIRED_FREE_BYTES,
    ) : DownloadEnqueueResult

    data class BlockedStream(
        val message: String = "This stream cannot be saved offline. Try another quality.",
    ) : DownloadEnqueueResult

    data object Failed : DownloadEnqueueResult
}
