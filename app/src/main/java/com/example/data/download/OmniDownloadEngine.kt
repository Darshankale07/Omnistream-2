package com.example.data.download

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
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
import com.example.data.remote.provider.StreamContentFilter
import com.example.domain.model.MediaSource
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * App-wide singleton Media3 offline download engine coordinating:
 * - Persistent [SimpleCache] in `getExternalFilesDir(null)/downloads` (or `filesDir/downloads` fallback)
 *   with [NoOpCacheEvictor] and [StandaloneDatabaseProvider] so saved titles are never evicted.
 * - DoH-enabled [OkHttpClient] (`OkHttpDataSource.Factory`) wrapped with dynamic per-stream header
 *   lookup from memory & Room (`customHeadersJson`, `Referer`, `Origin`, `User-Agent`, `Cookie`).
 * - [DownloadManager] configured with `maxParallelDownloads = 2`, `minRetryCount = 3`, and live
 *   Wi-Fi-only [Requirements] updates via [DownloadService.sendSetRequirements].
 * - Companion offline saving for standalone Hindi audio files (`filesDir/audio/{downloadId}/`),
 *   subtitles (`filesDir/subtitles/{downloadId}/`), and poster artwork (`filesDir/posters/`).
 * - Zero-orphan deletion across Media3 cache, local asset directories, and Room metadata.
 */
@OptIn(UnstableApi::class)
class OmniDownloadEngine(
    context: Context,
    private val offlineDownloadDao: OfflineDownloadDao,
    private val moshi: Moshi,
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val hostHeaderRulesProvider: ((String) -> Map<String, String>)? = null,
    private val freshStreamResolver: (suspend (OfflineDownloadEntity) -> RefreshedDownloadStream?)? = null,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // In-memory header registries keyed by downloadId, stream URL, and host (backed by Room fallback)
    private val headersByDownloadId = ConcurrentHashMap<String, Map<String, String>>()
    private val headersByUrl = ConcurrentHashMap<String, Map<String, String>>()
    private val headersByHost = ConcurrentHashMap<String, Map<String, String>>()
    private val titlesByDownloadId = ConcurrentHashMap<String, String>()
    private val activeAudioJobs = ConcurrentHashMap<String, Job>()
    private val supplantedDownloadUris = ConcurrentHashMap<String, MutableSet<String>>()

    @Volatile
    private var wifiOnlyEnabled: Boolean = true

    private var progressPollerJob: Job? = null

    val databaseProvider: StandaloneDatabaseProvider by lazy {
        StandaloneDatabaseProvider(appContext)
    }

    val downloadDirectory: File by lazy {
        val baseDir = appContext.getExternalFilesDir(null) ?: appContext.filesDir
        File(baseDir, "downloads").apply {
            if (!exists()) mkdirs()
        }
    }

    val downloadCache: Cache by lazy {
        getOrCreateSingletonCache(downloadDirectory, databaseProvider)
    }

    val notificationHelper: DownloadNotificationHelper by lazy {
        DownloadNotificationHelper(appContext, DOWNLOAD_NOTIFICATION_CHANNEL_ID)
    }

    private val customHeadersAdapter by lazy {
        moshi.adapter(DownloadCustomHeadersDto::class.java)
    }

    private val pendingSubsAdapter by lazy {
        val type = Types.newParameterizedType(List::class.java, PendingSubtitleDownloadDto::class.java)
        moshi.adapter<List<PendingSubtitleDownloadDto>>(type)
    }

    val upstreamDataSourceFactory: DataSource.Factory by lazy {
        AnimeHttpDataSourceBuilder.createDynamicHttpDataSourceFactory(
            headersProvider = { uri -> resolveHeadersForUri(uri) },
            okHttpClient = httpClient,
            hostHeaderRulesProvider = hostHeaderRulesProvider,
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
            maxParallelDownloads = MAX_PARALLEL_DOWNLOADS
            minRetryCount = MIN_RETRY_COUNT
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
            val id = download.request.id
            val removedUri = download.request.uri.toString()
            if (supplantedDownloadUris[id]?.remove(removedUri) == true) {
                // Intentional in-place URI replacement during download resume:
                // keep the Room record and already-saved companion files intact.
                return
            }
            activeAudioJobs.remove(id)?.cancel()
            headersByDownloadId.remove(id)
            titlesByDownloadId.remove(id)
            scope.launch {
                offlineDownloadDao.deleteById(id)
                deleteCompanionFilesForDownload(id)
            }
        }
    }

    init {
        // Hydrate known per-stream headers and titles from Room so resumed/restarted downloads
        // immediately attach Referer, Origin, User-Agent, and Cookie headers.
        scope.launch {
            runCatching {
                offlineDownloadDao.getAll().forEach { entity ->
                    val merged = extractEntityHeadersMap(entity)
                    registerHeaders(entity.downloadId, entity.streamUrl, merged)
                    titlesByDownloadId[entity.downloadId] = entity.title
                }
            }
        }
    }

    fun isWifiOnlyEnabled(): Boolean = wifiOnlyEnabled

    fun getDisplayTitleForNotification(download: Download): String {
        titlesByDownloadId[download.request.id]?.takeIf { it.isNotBlank() }?.let { return it }
        val encoded = runCatching {
            download.request.data.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8)?.trim()
        }.getOrNull()
        if (!encoded.isNullOrBlank()) {
            titlesByDownloadId[download.request.id] = encoded
            return encoded
        }
        return download.request.id
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        wifiOnlyEnabled = enabled
        val newRequirements = buildRequirements(enabled)
        runCatching {
            downloadManager.requirements = newRequirements
            DownloadService.sendSetRequirements(
                appContext,
                OmniDownloadService::class.java,
                newRequirements,
                /* foreground = */ false,
            )
        }.onFailure { err ->
            AppLogger.w("OmniDownloadEngine", "Falling back to direct DownloadManager requirements update", err)
            runCatching { downloadManager.requirements = newRequirements }
        }
    }

    /**
     * Validates that a stream URL and title represent a direct downloadable media stream
     * rather than a login wall, configure-addon placeholder, or blocked host.
     */
    fun isDownloadableStream(streamUrl: String, title: String? = null): Boolean {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(streamUrl) ?: return false
        if (StreamContentFilter.isBlockedAddonHost(safeUrl)) return false
        if (StreamContentFilter.hasBlockedStreamMetadata(title, null, null)) return false
        if (safeUrl.contains("youtube.com", ignoreCase = true) || safeUrl.contains("youtu.be", ignoreCase = true)) {
            return false
        }
        return true
    }

    /**
     * Builds a Media3 [DownloadRequest] preserving selected HLS/DASH [StreamKey]s and UTF-8 title metadata.
     */
    fun buildMedia3DownloadRequest(spec: DownloadRequestSpec): DownloadRequest {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(spec.streamUrl)
            ?: throw IllegalArgumentException("Non-HTTPS stream URL cannot be downloaded")
        val downloadId = spec.buildDownloadId()
        val normalizedMime = normalizeMimeType(spec.mimeType, safeUrl)
        val builder = DownloadRequest.Builder(downloadId, Uri.parse(safeUrl))
            .setMimeType(normalizedMime)
            .setData(spec.title.trim().ifBlank { spec.mediaId }.toByteArray(Charsets.UTF_8))
        if (spec.streamKeys.isNotEmpty()) {
            builder.setStreamKeys(
                spec.streamKeys.map { StreamKey(it.periodIndex, it.groupIndex, it.streamIndex) },
            )
        }
        return builder.build()
    }

    suspend fun enqueueDownload(spec: DownloadRequestSpec): OfflineDownloadEntity? {
        if (!isDownloadableStream(spec.streamUrl, spec.title)) return null
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(spec.streamUrl) ?: return null
        val sanitizedHeaders = spec.headers.sanitized()
        val mergedHeadersMap = spec.effectiveHeadersMap()
        val customHeadersJson = serializeHeadersMap(mergedHeadersMap)
        val downloadId = spec.buildDownloadId()
        val now = System.currentTimeMillis()
        val normalizedMime = normalizeMimeType(spec.mimeType, safeUrl)
        val safeStandaloneAudio = spec.standaloneAudioUrl?.let { UrlSecurity.sanitizeHttpsUrlOrNull(it) }
        val safePoster = UrlSecurity.sanitizeHttpsUrlOrNull(spec.posterUrl)
        val cleanTitle = spec.title.trim().ifBlank { spec.mediaId }
        val cleanSeriesTitle = spec.seriesTitle?.trim()?.takeIf { it.isNotBlank() }

        registerHeaders(downloadId, safeUrl, mergedHeadersMap)
        if (safeStandaloneAudio != null) {
            registerHeaders(downloadId, safeStandaloneAudio, mergedHeadersMap)
        }
        titlesByDownloadId[downloadId] = cleanTitle

        val entity = OfflineDownloadEntity(
            downloadId = downloadId,
            mediaId = spec.mediaId.trim(),
            mediaType = spec.mediaType.name,
            mediaSource = spec.mediaSource.name,
            title = cleanTitle,
            seriesTitle = cleanSeriesTitle,
            season = spec.season,
            episode = spec.episode,
            episodeId = spec.episodeId,
            posterUrl = safePoster,
            localPosterPath = null,
            streamUrl = safeUrl,
            mimeType = normalizedMime,
            qualityLabel = spec.qualityLabel.ifBlank { "720p" },
            audioLanguage = spec.audioLanguage.ifBlank { "Hindi" },
            refererHeader = sanitizedHeaders.referer,
            originHeader = sanitizedHeaders.origin,
            userAgentHeader = sanitizedHeaders.userAgent,
            cookieHeader = sanitizedHeaders.cookie,
            customHeadersJson = customHeadersJson,
            localSubtitlePaths = "[]",
            standaloneAudioUrl = safeStandaloneAudio,
            localAudioPath = null,
            bytesDownloaded = 0L,
            totalBytes = spec.estimatedBytes.coerceAtLeast(0L),
            audioDownloadedBytes = 0L,
            audioTotalBytes = 0L,
            status = DownloadStatus.QUEUED.name,
            createdAt = now,
        )
        offlineDownloadDao.upsert(entity)

        val request = buildMedia3DownloadRequest(spec)

        runCatching {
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

        // Save companion offline assets in background (subtitles, standalone Hindi audio, poster artwork)
        if (spec.subtitles.isNotEmpty()) {
            enqueueSubtitleWorker(downloadId, spec.subtitles, sanitizedHeaders)
        }
        if (safeStandaloneAudio != null) {
            launchStandaloneAudioDownload(downloadId, safeStandaloneAudio, mergedHeadersMap)
        }
        if (safePoster != null) {
            launchPosterArtworkDownload(downloadId, safePoster)
        }

        return entity
    }

    suspend fun pauseDownload(downloadId: String) {
        activeAudioJobs.remove(downloadId)?.cancel()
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

    /**
     * Pauses all active downloads cleanly (used by Android 15+ `OmniDownloadService.onTimeout`
     * and notification Pause action so background downloads never crash on OS time limits).
     */
    fun pauseAllActiveDownloads(stopReason: Int = STOP_REASON_FGS_TIMEOUT) {
        activeAudioJobs.values.forEach { it.cancel() }
        activeAudioJobs.clear()
        val current = runCatching { downloadManager.currentDownloads }.getOrDefault(emptyList())
        current.forEach { dl ->
            if (dl.state == Download.STATE_DOWNLOADING || dl.state == Download.STATE_QUEUED) {
                runCatching { downloadManager.setStopReason(dl.request.id, stopReason) }
                scope.launch {
                    offlineDownloadDao.updateStatus(dl.request.id, DownloadStatus.PAUSED.name)
                }
            }
        }
    }

    suspend fun resumeDownload(downloadId: String): DownloadResumeResult {
        val existing = offlineDownloadDao.getById(downloadId)
            ?: return DownloadResumeResult.NotFound

        if (DownloadStatus.fromNameOrDefault(existing.status) == DownloadStatus.COMPLETED) {
            return DownloadResumeResult.AlreadyCompleted
        }

        val isStaticDirectSource = existing.mediaSource == MediaSource.ARCHIVE_MOVIE.name ||
            existing.streamUrl.startsWith("content://", ignoreCase = true) ||
            existing.mediaId.startsWith("direct_", ignoreCase = true)

        val resolver = freshStreamResolver
        if (isStaticDirectSource || resolver == null) {
            val headersMap = extractEntityHeadersMap(existing)
            registerHeaders(existing.downloadId, existing.streamUrl, headersMap)
            titlesByDownloadId[existing.downloadId] = existing.title
            if (!existing.standaloneAudioUrl.isNullOrBlank() && existing.localAudioPath.isNullOrBlank()) {
                launchStandaloneAudioDownload(existing.downloadId, existing.standaloneAudioUrl, headersMap)
            }
            offlineDownloadDao.updateStatus(downloadId, DownloadStatus.QUEUED.name)
            resumeMedia3Download(downloadId)
            return DownloadResumeResult.Resumed
        }

        val refreshed = runCatching { resolver.invoke(existing) }.getOrNull()
            ?: return DownloadResumeResult.Failed(RESUME_REFRESH_FAILED_MESSAGE)

        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(refreshed.streamUrl)
            ?.takeIf { isDownloadableStream(it, existing.title) }
            ?: return DownloadResumeResult.Failed(RESUME_REFRESH_FAILED_MESSAGE)

        val normalizedMime = normalizeMimeType(refreshed.mimeType, safeUrl)
        val sanitizedHeaders = refreshed.headers.sanitized()
        val mergedHeadersMap = LinkedHashMap<String, String>().apply {
            putAll(sanitizedHeaders.toRequestProperties())
            putAll(refreshed.customHeaders.filterKeys { it.isNotBlank() }.filterValues { it.isNotBlank() })
        }
        val customHeadersJson = serializeHeadersMap(mergedHeadersMap)
        val safeStandaloneAudio = refreshed.standaloneAudioUrl?.let { UrlSecurity.sanitizeHttpsUrlOrNull(it) }
        val uriChanged = !safeUrl.equals(existing.streamUrl, ignoreCase = true)
        val audioUrlChanged = safeStandaloneAudio != existing.standaloneAudioUrl

        activeAudioJobs.remove(downloadId)?.cancel()
        if (uriChanged) {
            headersByUrl.remove(existing.streamUrl)
            supplantedDownloadUris.getOrPut(downloadId) { ConcurrentHashMap.newKeySet() }.add(existing.streamUrl)
        }
        registerHeaders(downloadId, safeUrl, mergedHeadersMap)
        if (safeStandaloneAudio != null) {
            registerHeaders(downloadId, safeStandaloneAudio, mergedHeadersMap)
        }
        titlesByDownloadId[downloadId] = existing.title

        offlineDownloadDao.updateResolvedStream(
            downloadId = downloadId,
            streamUrl = safeUrl,
            mimeType = normalizedMime,
            refererHeader = sanitizedHeaders.referer,
            originHeader = sanitizedHeaders.origin,
            userAgentHeader = sanitizedHeaders.userAgent,
            cookieHeader = sanitizedHeaders.cookie,
            customHeadersJson = customHeadersJson,
            standaloneAudioUrl = safeStandaloneAudio,
            localAudioPath = if (audioUrlChanged) null else existing.localAudioPath,
            bytesDownloaded = if (uriChanged) 0L else existing.bytesDownloaded,
            totalBytes = if (uriChanged) 0L else existing.totalBytes,
            audioDownloadedBytes = if (audioUrlChanged) 0L else existing.audioDownloadedBytes,
            audioTotalBytes = if (audioUrlChanged) 0L else existing.audioTotalBytes,
            status = DownloadStatus.QUEUED.name,
        )

        if (uriChanged) {
            // Remove the stale incomplete Media3 download entry and any cached spans for the expired URI
            // before enqueueing the freshly resolved DownloadRequest.
            runCatching { downloadManager.removeDownload(downloadId) }
            runCatching { downloadCache.removeResource(existing.streamUrl) }

            val freshRequest = DownloadRequest.Builder(downloadId, Uri.parse(safeUrl))
                .setMimeType(normalizedMime)
                .setData(existing.title.trim().ifBlank { existing.mediaId }.toByteArray(Charsets.UTF_8))
                .build()
            runCatching {
                downloadManager.requirements = buildRequirements(wifiOnlyEnabled)
                downloadManager.addDownload(freshRequest)
                downloadManager.setStopReason(downloadId, Download.STOP_REASON_NONE)
                ensureProgressPollerRunning()
            }.onFailure { inner ->
                AppLogger.w("OmniDownloadEngine", "Direct DownloadManager add failed on resume", inner)
                offlineDownloadDao.updateStatus(downloadId, DownloadStatus.FAILED.name)
            }
            runCatching {
                DownloadService.sendSetStopReason(
                    appContext,
                    OmniDownloadService::class.java,
                    downloadId,
                    Download.STOP_REASON_NONE,
                    /* foreground = */ false,
                )
            }
        } else {
            resumeMedia3Download(downloadId)
        }

        val needsAudioFetch = safeStandaloneAudio != null &&
            (audioUrlChanged || existing.localAudioPath.isNullOrBlank())
        if (needsAudioFetch && safeStandaloneAudio != null) {
            launchStandaloneAudioDownload(downloadId, safeStandaloneAudio, mergedHeadersMap)
        }
        if (refreshed.subtitles.isNotEmpty() && existing.localSubtitlePaths == "[]") {
            enqueueSubtitleWorker(downloadId, refreshed.subtitles, sanitizedHeaders)
        }

        return DownloadResumeResult.Resumed
    }

    private suspend fun enqueueMedia3DownloadRequest(downloadId: String, request: DownloadRequest) {
        runCatching {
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
    }

    private fun resumeMedia3Download(downloadId: String) {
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
        activeAudioJobs.remove(downloadId)?.cancel()
        val existing = offlineDownloadDao.getById(downloadId)
        offlineDownloadDao.deleteById(downloadId)
        headersByDownloadId.remove(downloadId)
        titlesByDownloadId.remove(downloadId)
        deleteCompanionFilesForDownload(downloadId)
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
        // Also explicitly remove any cached spans for this download's stream URL
        existing?.streamUrl?.let { url ->
            runCatching { downloadCache.removeResource(url) }
        }
    }

    suspend fun deleteAllDownloads() {
        activeAudioJobs.values.forEach { it.cancel() }
        activeAudioJobs.clear()
        val existing = offlineDownloadDao.getAll()
        offlineDownloadDao.deleteAll()
        headersByDownloadId.clear()
        headersByUrl.clear()
        headersByHost.clear()
        titlesByDownloadId.clear()

        existing.forEach { deleteCompanionFilesForDownload(it.downloadId) }

        // Wipe all companion asset directories so zero orphan files remain
        listOf(
            AnimeHttpDataSourceBuilder.trustedSubtitlesDir(appContext),
            AnimeHttpDataSourceBuilder.legacySubtitlesDir(appContext),
            AnimeHttpDataSourceBuilder.trustedAudioDir(appContext),
            AnimeHttpDataSourceBuilder.trustedPostersDir(appContext),
        ).forEach { dir ->
            runCatching {
                dir.listFiles()?.forEach { it.deleteRecursively() }
            }
        }

        // Remove all Media3 DownloadManager entries and purge SimpleCache keys
        runCatching {
            DownloadService.sendRemoveAllDownloads(
                appContext,
                OmniDownloadService::class.java,
                /* foreground = */ false,
            )
        }.onFailure {
            runCatching { downloadManager.removeAllDownloads() }
        }
        runCatching {
            val keys = downloadCache.keys.toList()
            keys.forEach { key ->
                runCatching { downloadCache.removeResource(key) }
            }
        }
    }

    /**
     * Resolves per-stream HTTP headers for a download URI by checking in-memory registries first
     * and falling back to Room (`customHeadersJson` + header columns) so protected CDNs never
     * return HTTP 403 after process restarts.
     */
    internal fun resolveHeadersForUri(uri: Uri): Map<String, String> {
        val full = uri.toString()
        headersByUrl[full]?.let { if (it.isNotEmpty()) return it }
        val host = uri.host?.lowercase()
        if (host != null) {
            headersByHost[host]?.let { if (it.isNotEmpty()) return it }
        }
        // Cold-restart fallback: only query Room synchronously off the main thread (Media3 I/O worker)
        val isMainThread = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
        if (!isMainThread) {
            val dbEntity = try {
                offlineDownloadDao.getByStreamUrlSync(full)
                    ?: host?.let { h ->
                        offlineDownloadDao.getAllSync().firstOrNull { entity ->
                            runCatching { Uri.parse(entity.streamUrl).host?.equals(h, ignoreCase = true) == true }
                                .getOrDefault(false)
                        }
                    }
            } catch (e: Exception) {
                AppLogger.w("OmniDownloadEngine", "Failed synchronous Room header lookup for $host", e)
                null
            }
            if (dbEntity != null) {
                val resolved = extractEntityHeadersMap(dbEntity)
                if (resolved.isNotEmpty()) {
                    registerHeaders(dbEntity.downloadId, dbEntity.streamUrl, resolved)
                    return resolved
                }
            }
        }
        return emptyMap()
    }

    private fun launchStandaloneAudioDownload(
        downloadId: String,
        audioUrl: String,
        headersMap: Map<String, String>,
    ) {
        activeAudioJobs.remove(downloadId)?.cancel()
        val job = scope.launch {
            runCatching {
                val safeFolder = sanitizeFolderName(downloadId)
                val targetDir = File(AnimeHttpDataSourceBuilder.trustedAudioDir(appContext), safeFolder).apply {
                    if (!exists()) mkdirs()
                }
                val lower = audioUrl.lowercase()
                val ext = when {
                    lower.contains(".m4a") -> "m4a"
                    lower.contains(".mp3") -> "mp3"
                    lower.contains(".opus") -> "opus"
                    else -> "aac"
                }
                val outFile = File(targetDir, "audio.$ext")
                val reqBuilder = Request.Builder().url(audioUrl).get()
                AnimeHttpDataSourceBuilder.buildRequestHeaders(headersMap).forEach { (k, v) ->
                    reqBuilder.header(k, v)
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body ?: return@use
                    val total = body.contentLength().coerceAtLeast(0L)
                    var written = 0L
                    var lastReported = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                written += read
                                if (written - lastReported >= 64 * 1024) {
                                    lastReported = written
                                    offlineDownloadDao.updateAudioProgress(downloadId, written, total)
                                }
                            }
                        }
                    }
                    if (isActive && written > 0L) {
                        offlineDownloadDao.updateAudioProgress(
                            downloadId = downloadId,
                            audioDownloadedBytes = written,
                            audioTotalBytes = total.coerceAtLeast(written),
                        )
                        offlineDownloadDao.updateLocalAudioPath(downloadId, outFile.canonicalPath)
                    }
                }
            }.onFailure { err ->
                AppLogger.w("OmniDownloadEngine", "Standalone Hindi audio download failed for $downloadId", err)
            }
        }
        activeAudioJobs[downloadId] = job
    }

    private fun launchPosterArtworkDownload(
        downloadId: String,
        posterUrl: String,
    ) {
        scope.launch {
            runCatching {
                val postersDir = AnimeHttpDataSourceBuilder.trustedPostersDir(appContext).apply {
                    if (!exists()) mkdirs()
                }
                val outFile = File(postersDir, "${sanitizeFolderName(downloadId)}.jpg")
                val request = Request.Builder()
                    .url(posterUrl)
                    .header("User-Agent", AnimeHttpDataSourceBuilder.DEFAULT_USER_AGENT)
                    .get()
                    .build()
                httpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bytes = resp.body?.bytes() ?: return@use
                    if (bytes.isEmpty() || bytes.size > MAX_POSTER_BYTES) return@use
                    outFile.writeBytes(bytes)
                    offlineDownloadDao.updateLocalPosterPath(downloadId, outFile.canonicalPath)
                }
            }.onFailure { err ->
                AppLogger.w("OmniDownloadEngine", "Offline poster cache skipped for $downloadId", err)
            }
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

    private fun registerHeaders(downloadId: String, streamUrl: String, headers: Map<String, String>) {
        if (headers.isEmpty()) return
        headersByDownloadId[downloadId] = headers
        headersByUrl[streamUrl] = headers
        runCatching { Uri.parse(streamUrl).host?.lowercase() }.getOrNull()?.let { host ->
            headersByHost[host] = headers
        }
    }

    private fun serializeHeadersMap(headers: Map<String, String>): String =
        runCatching { customHeadersAdapter.toJson(DownloadCustomHeadersDto(headers)) }
            .getOrDefault("{}")

    internal fun extractEntityHeadersMap(entity: OfflineDownloadEntity): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        merged.putAll(
            AnimeStreamHeaders(
                referer = entity.refererHeader,
                origin = entity.originHeader,
                userAgent = entity.userAgentHeader,
                cookie = entity.cookieHeader,
            ).sanitized().toRequestProperties(),
        )
        runCatching {
            customHeadersAdapter.fromJson(entity.customHeadersJson)?.headers.orEmpty()
        }.getOrDefault(emptyMap()).forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) merged[k] = v
        }
        return merged
    }

    private fun deleteCompanionFilesForDownload(downloadId: String) {
        val safeFolderName = sanitizeFolderName(downloadId)
        runCatching {
            File(AnimeHttpDataSourceBuilder.trustedSubtitlesDir(appContext), safeFolderName).deleteRecursively()
        }
        runCatching {
            File(AnimeHttpDataSourceBuilder.legacySubtitlesDir(appContext), safeFolderName).deleteRecursively()
        }
        runCatching {
            File(AnimeHttpDataSourceBuilder.trustedAudioDir(appContext), safeFolderName).deleteRecursively()
        }
        runCatching {
            File(AnimeHttpDataSourceBuilder.trustedPostersDir(appContext), "$safeFolderName.jpg").delete()
        }
    }

    private fun sanitizeFolderName(downloadId: String): String =
        downloadId.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    private fun normalizeMimeType(rawMime: String, url: String): String {
        val lower = url.lowercase()
        return when {
            rawMime.equals(MimeTypes.APPLICATION_M3U8, ignoreCase = true) || lower.contains(".m3u8") ->
                MimeTypes.APPLICATION_M3U8
            rawMime.equals(MimeTypes.APPLICATION_MPD, ignoreCase = true) || lower.contains(".mpd") ->
                MimeTypes.APPLICATION_MPD
            rawMime.equals(MimeTypes.VIDEO_MATROSKA, ignoreCase = true) || lower.contains(".mkv") ->
                MimeTypes.VIDEO_MATROSKA
            rawMime.equals(MimeTypes.VIDEO_MP4, ignoreCase = true) || lower.contains(".mp4") ->
                MimeTypes.VIDEO_MP4
            else -> rawMime.ifBlank { MimeTypes.APPLICATION_M3U8 }
        }
    }

    companion object {
        const val DOWNLOAD_NOTIFICATION_CHANNEL_ID = "omnistream_downloads"
        const val STOP_REASON_USER_PAUSED = 1
        const val STOP_REASON_FGS_TIMEOUT = 2
        const val MAX_PARALLEL_DOWNLOADS = 2
        const val MIN_RETRY_COUNT = 3
        private const val PROGRESS_POLL_INTERVAL_MS = 1_000L
        private const val MAX_POSTER_BYTES = 5 * 1024 * 1024 // 5 MB safety cap
        const val RESUME_REFRESH_FAILED_MESSAGE =
            "Could not refresh download link. Check your internet connection and try again."

        private val singletonCaches = ConcurrentHashMap<String, Cache>()

        @Synchronized
        internal fun getOrCreateSingletonCache(
            directory: File,
            databaseProvider: StandaloneDatabaseProvider,
        ): Cache {
            val key = runCatching { directory.canonicalPath }.getOrDefault(directory.absolutePath)
            return singletonCaches.getOrPut(key) {
                SimpleCache(directory, NoOpCacheEvictor(), databaseProvider)
            }
        }

        fun buildRequirements(wifiOnly: Boolean): Requirements =
            if (wifiOnly) Requirements(Requirements.NETWORK_UNMETERED) else Requirements(Requirements.NETWORK)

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
