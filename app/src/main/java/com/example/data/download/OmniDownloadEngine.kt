package com.example.data.download

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.local.dao.OfflineDownloadDao
import com.example.data.local.entity.OfflineDownloadEntity
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Singleton Media3 offline download engine coordinating:
 * - SimpleCache (NoOpCacheEvictor) for HLS (.m3u8), DASH (.mpd), and progressive MP4 offline storage.
 * - Dynamic per-stream HTTP header injection (Cookie, Referer, Origin, User-Agent) into DefaultHttpDataSource.
 * - Room `offline_downloads` synchronization for live progress, pause, resume, cancel, and delete.
 * - WorkManager `SubtitleDownloadWorker` scheduling for matching .vtt/.srt captions.
 */
@OptIn(UnstableApi::class)
class OmniDownloadEngine(
    context: Context,
    private val offlineDownloadDao: OfflineDownloadDao,
    private val moshi: Moshi,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // In-memory header registry keyed by stream host/prefix so HLS/DASH segment requests inherit headers
    private val headersByUrl = ConcurrentHashMap<String, AnimeStreamHeaders>()
    private val headersByHost = ConcurrentHashMap<String, AnimeStreamHeaders>()

    @Volatile
    private var wifiOnlyEnabled: Boolean = true

    private var progressPollerJob: Job? = null

    val databaseProvider: StandaloneDatabaseProvider by lazy {
        StandaloneDatabaseProvider(appContext)
    }

    val downloadDirectory: File by lazy {
        File(appContext.filesDir, "offline_media_cache").apply {
            if (!exists()) mkdirs()
        }
    }

    val downloadCache: Cache by lazy {
        SimpleCache(downloadDirectory, NoOpCacheEvictor(), databaseProvider)
    }

    val notificationHelper: DownloadNotificationHelper by lazy {
        DownloadNotificationHelper(appContext, DOWNLOAD_NOTIFICATION_CHANNEL_ID)
    }

    private val upstreamDataSourceFactory: DataSource.Factory by lazy {
        AnimeHttpDataSourceBuilder.createDynamicHttpDataSourceFactory(
            headersProvider = { uri -> resolveHeadersForUri(uri)?.toRequestProperties().orEmpty() },
        )
    }

    val downloadManager: DownloadManager by lazy {
        DownloadManager(
            appContext,
            databaseProvider,
            downloadCache,
            upstreamDataSourceFactory,
            Executors.newFixedThreadPool(4),
        ).apply {
            maxParallelDownloads = 2
            minRetryCount = 2
            requirements = buildRequirements(wifiOnlyEnabled)
            addListener(downloadListener)
        }
    }

    private val downloadListener = object : DownloadManager.Listener {
        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            val mappedStatus = mapMedia3State(download.state)
            val bytes = download.bytesDownloaded.coerceAtLeast(0L)
            val total = download.contentLength.takeIf { it > 0L && it != C.LENGTH_UNSET.toLong() } ?: 0L
            scope.launch {
                offlineDownloadDao.updateProgress(
                    downloadId = download.request.id,
                    bytesDownloaded = bytes,
                    totalBytes = total,
                    status = mappedStatus.name,
                )
            }
            if (mappedStatus.isActive) {
                ensureProgressPollerRunning()
            }
        }

        override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
            scope.launch {
                offlineDownloadDao.deleteById(download.request.id)
                deleteLocalSubtitlesFolder(download.request.id)
            }
        }
    }

    private val pendingSubsAdapter by lazy {
        val type = Types.newParameterizedType(List::class.java, PendingSubtitleDownloadDto::class.java)
        moshi.adapter<List<PendingSubtitleDownloadDto>>(type)
    }

    init {
        // Hydrate known headers from persisted downloads so resumed/restarted downloads keep cookies & referers
        scope.launch {
            runCatching {
                offlineDownloadDao.getAll().forEach { entity ->
                    registerHeaders(
                        streamUrl = entity.streamUrl,
                        headers = AnimeStreamHeaders(
                            referer = entity.refererHeader,
                            origin = entity.originHeader,
                            userAgent = entity.userAgentHeader,
                            cookie = entity.cookieHeader,
                        ).sanitized(),
                    )
                }
            }
        }
    }

    fun isWifiOnlyEnabled(): Boolean = wifiOnlyEnabled

    fun setWifiOnlyDownloads(enabled: Boolean) {
        wifiOnlyEnabled = enabled
        runCatching {
            downloadManager.requirements = buildRequirements(enabled)
        }.onFailure { err ->
            AppLogger.w("OmniDownloadEngine", "Failed updating download requirements", err)
        }
    }

    suspend fun enqueueDownload(spec: DownloadRequestSpec): OfflineDownloadEntity? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(spec.streamUrl) ?: return null
        val sanitizedHeaders = spec.headers.sanitized()
        val downloadId = spec.buildDownloadId()
        val now = System.currentTimeMillis()
        val normalizedMime = normalizeMimeType(spec.mimeType, safeUrl)

        registerHeaders(safeUrl, sanitizedHeaders)

        val entity = OfflineDownloadEntity(
            downloadId = downloadId,
            mediaId = spec.mediaId.trim(),
            mediaType = spec.mediaType.name,
            mediaSource = spec.mediaSource.name,
            title = spec.title.trim().ifBlank { spec.mediaId },
            season = spec.season,
            episode = spec.episode,
            episodeId = spec.episodeId,
            posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(spec.posterUrl),
            streamUrl = safeUrl,
            mimeType = normalizedMime,
            qualityLabel = spec.qualityLabel.ifBlank { "720p" },
            audioLanguage = spec.audioLanguage.ifBlank { "Original" },
            refererHeader = sanitizedHeaders.referer,
            originHeader = sanitizedHeaders.origin,
            userAgentHeader = sanitizedHeaders.userAgent,
            cookieHeader = sanitizedHeaders.cookie,
            localSubtitlePaths = "[]",
            bytesDownloaded = 0L,
            totalBytes = spec.estimatedBytes.coerceAtLeast(0L),
            status = DownloadStatus.QUEUED.name,
            createdAt = now,
        )
        offlineDownloadDao.upsert(entity)

        val request = DownloadRequest.Builder(downloadId, Uri.parse(safeUrl))
            .setMimeType(normalizedMime)
            .build()

        runCatching {
            // Ensure DownloadManager is initialized before sending service command
            downloadManager.requirements = buildRequirements(wifiOnlyEnabled)
            DownloadService.sendAddDownload(
                appContext,
                OmniDownloadService::class.java,
                request,
                /* foreground = */ false,
            )
            ensureProgressPollerRunning()
        }.onFailure { err ->
            AppLogger.w("OmniDownloadEngine", "Foreground service add failed; falling back to direct manager", err)
            runCatching {
                downloadManager.addDownload(request)
                ensureProgressPollerRunning()
            }.onFailure { inner ->
                AppLogger.w("OmniDownloadEngine", "Direct DownloadManager add failed", inner)
                offlineDownloadDao.updateStatus(downloadId, DownloadStatus.FAILED.name)
            }
        }

        if (spec.subtitles.isNotEmpty()) {
            enqueueSubtitleWorker(downloadId, spec.subtitles, sanitizedHeaders)
        }

        return entity
    }

    suspend fun pauseDownload(downloadId: String) {
        offlineDownloadDao.updateStatus(downloadId, DownloadStatus.PAUSED.name)
        runCatching {
            DownloadService.sendSetStopReason(
                appContext,
                OmniDownloadService::class.java,
                downloadId,
                STOP_REASON_USER_PAUSED,
                /* foreground = */ false,
            )
        }.onFailure {
            runCatching { downloadManager.setStopReason(downloadId, STOP_REASON_USER_PAUSED) }
        }
    }

    suspend fun resumeDownload(downloadId: String) {
        val existing = offlineDownloadDao.getById(downloadId)
        if (existing != null) {
            registerHeaders(
                existing.streamUrl,
                AnimeStreamHeaders(
                    referer = existing.refererHeader,
                    origin = existing.originHeader,
                    userAgent = existing.userAgentHeader,
                    cookie = existing.cookieHeader,
                ).sanitized(),
            )
        }
        offlineDownloadDao.updateStatus(downloadId, DownloadStatus.QUEUED.name)
        runCatching {
            DownloadService.sendSetStopReason(
                appContext,
                OmniDownloadService::class.java,
                downloadId,
                Download.STOP_REASON_NONE,
                /* foreground = */ false,
            )
            ensureProgressPollerRunning()
        }.onFailure {
            runCatching {
                downloadManager.setStopReason(downloadId, Download.STOP_REASON_NONE)
                ensureProgressPollerRunning()
            }
        }
    }

    suspend fun cancelDownload(downloadId: String) {
        deleteDownload(downloadId)
    }

    suspend fun deleteDownload(downloadId: String) {
        offlineDownloadDao.deleteById(downloadId)
        deleteLocalSubtitlesFolder(downloadId)
        runCatching {
            DownloadService.sendRemoveDownload(
                appContext,
                OmniDownloadService::class.java,
                downloadId,
                /* foreground = */ false,
            )
        }.onFailure {
            runCatching { downloadManager.removeDownload(downloadId) }
        }
    }

    suspend fun deleteAllDownloads() {
        val existing = offlineDownloadDao.getAll()
        offlineDownloadDao.deleteAll()
        existing.forEach { deleteLocalSubtitlesFolder(it.downloadId) }
        runCatching {
            AnimeHttpDataSourceBuilder.trustedSubtitlesDir(appContext).listFiles()?.forEach { it.deleteRecursively() }
        }
        runCatching {
            DownloadService.sendRemoveAllDownloads(
                appContext,
                OmniDownloadService::class.java,
                /* foreground = */ false,
            )
        }.onFailure {
            runCatching { downloadManager.removeAllDownloads() }
        }
    }

    private fun enqueueSubtitleWorker(
        downloadId: String,
        subtitles: List<com.example.domain.model.ExternalSubtitleTrack>,
        headers: AnimeStreamHeaders,
    ) {
        val pending = subtitles.mapNotNull { sub ->
            val safe = UrlSecurity.sanitizeHttpsUrlOrNull(sub.url) ?: return@mapNotNull null
            PendingSubtitleDownloadDto(
                label = sub.label,
                url = safe,
                mimeType = sub.mimeType,
                language = sub.language,
            )
        }
        if (pending.isEmpty()) return

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnlyEnabled) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<SubtitleDownloadWorker>()
            .setConstraints(constraints)
            .setInputData(
                SubtitleDownloadWorker.buildInputData(
                    downloadId = downloadId,
                    subtitlesJson = pendingSubsAdapter.toJson(pending),
                    headers = headers,
                ),
            )
            .build()

        runCatching {
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "subtitle_dl_$downloadId",
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }.onFailure { err ->
            AppLogger.w("OmniDownloadEngine", "Failed scheduling SubtitleDownloadWorker", err)
        }
    }

    private fun ensureProgressPollerRunning() {
        if (progressPollerJob?.isActive == true) return
        progressPollerJob = scope.launch {
            while (isActive) {
                delay(PROGRESS_POLL_INTERVAL_MS)
                val currentDownloads = runCatching { downloadManager.currentDownloads }.getOrDefault(emptyList())
                if (currentDownloads.isEmpty()) break
                var anyActive = false
                currentDownloads.forEach { dl ->
                    val status = mapMedia3State(dl.state)
                    if (status.isActive) anyActive = true
                    val bytes = dl.bytesDownloaded.coerceAtLeast(0L)
                    val total = dl.contentLength.takeIf { it > 0L && it != C.LENGTH_UNSET.toLong() } ?: 0L
                    offlineDownloadDao.updateProgress(
                        downloadId = dl.request.id,
                        bytesDownloaded = bytes,
                        totalBytes = total,
                        status = status.name,
                    )
                }
                if (!anyActive) break
            }
        }
    }

    private fun registerHeaders(streamUrl: String, headers: AnimeStreamHeaders) {
        val props = headers.toRequestProperties()
        if (props.isEmpty()) return
        headersByUrl[streamUrl] = headers
        runCatching { Uri.parse(streamUrl).host?.lowercase() }.getOrNull()?.let { host ->
            headersByHost[host] = headers
        }
    }

    private fun resolveHeadersForUri(uri: Uri): AnimeStreamHeaders? {
        val full = uri.toString()
        headersByUrl[full]?.let { return it }
        val host = uri.host?.lowercase()
        if (host != null) {
            headersByHost[host]?.let { return it }
        }
        return null
    }

    private fun deleteLocalSubtitlesFolder(downloadId: String) {
        val safeFolderName = downloadId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        runCatching {
            File(AnimeHttpDataSourceBuilder.trustedSubtitlesDir(appContext), safeFolderName).deleteRecursively()
        }
    }

    private fun buildRequirements(wifiOnly: Boolean): Requirements =
        if (wifiOnly) Requirements(Requirements.NETWORK_UNMETERED) else Requirements(Requirements.NETWORK)

    private fun normalizeMimeType(rawMime: String, url: String): String {
        val lower = url.lowercase()
        return when {
            rawMime.equals(MimeTypes.APPLICATION_M3U8, ignoreCase = true) || lower.contains(".m3u8") ->
                MimeTypes.APPLICATION_M3U8
            rawMime.equals(MimeTypes.APPLICATION_MPD, ignoreCase = true) || lower.contains(".mpd") ->
                MimeTypes.APPLICATION_MPD
            rawMime.equals(MimeTypes.VIDEO_MP4, ignoreCase = true) || lower.contains(".mp4") ->
                MimeTypes.VIDEO_MP4
            else -> rawMime.ifBlank { MimeTypes.APPLICATION_M3U8 }
        }
    }

    companion object {
        const val DOWNLOAD_NOTIFICATION_CHANNEL_ID = "omnistream_downloads"
        const val STOP_REASON_USER_PAUSED = 1
        private const val PROGRESS_POLL_INTERVAL_MS = 1_000L

        fun mapMedia3State(state: Int): DownloadStatus = when (state) {
            Download.STATE_QUEUED -> DownloadStatus.QUEUED
            Download.STATE_DOWNLOADING, Download.STATE_RESTARTING -> DownloadStatus.DOWNLOADING
            Download.STATE_STOPPED -> DownloadStatus.PAUSED
            Download.STATE_COMPLETED -> DownloadStatus.COMPLETED
            Download.STATE_FAILED -> DownloadStatus.FAILED
            else -> DownloadStatus.QUEUED
        }
    }
}
