package com.example.anime.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.core.UrlSecurity
import com.example.ui.player.SubtitleTimestampShifter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * Configures Media3 [DefaultHttpDataSource.Factory] so per-stream HTTP headers
 * (Cookie, Referer, Origin, User-Agent, and custom proxy headers) are propagated dynamically
 * to HLS, DASH, MP4, offline download, and external subtitle (.vtt / .srt) requests while
 * strictly enforcing HTTPS-only network URIs, optional read-only offline Media3 [Cache] playback,
 * and on-the-fly subtitle timing offset shifting.
 */
@OptIn(UnstableApi::class)
object AnimeHttpDataSourceBuilder {

    const val DEFAULT_USER_AGENT = "OmniStream/1.0 (Android; Media3)"

    private val RECOVERABLE_HTTP_CODES = setOf(403, 404, 410)
    private const val MAX_SUBTITLE_SHIFT_BYTES = 8 * 1024 * 1024

    fun buildRequestHeaders(headers: AnimeStreamHeaders): Map<String, String> {
        val sanitized = headers.sanitized()
        val props = sanitized.toRequestProperties().toMutableMap()
        if (!props.containsKey("User-Agent")) {
            props["User-Agent"] = DEFAULT_USER_AGENT
        }
        return props.toMap()
    }

    fun buildRequestHeaders(rawHeaders: Map<String, String>): Map<String, String> =
        buildRequestHeaders(AnimeStreamHeaders.fromRawMap(rawHeaders))

    fun createHttpDataSourceFactory(headers: AnimeStreamHeaders): DefaultHttpDataSource.Factory =
        createHttpDataSourceFactory(headers.toRequestProperties())

    fun createHttpDataSourceFactory(rawHeaders: Map<String, String>): DefaultHttpDataSource.Factory {
        val props = buildRequestHeaders(rawHeaders)
        val userAgent = props["User-Agent"] ?: DEFAULT_USER_AGENT
        return DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(props)
            .setAllowCrossProtocolRedirects(false)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
    }

    /**
     * Dynamic [DataSource.Factory] shared by BOTH live ExoPlayer playback and offline Media3
     * DownloadManager requests. Resolves per-stream HTTP headers on every [DataSource.open] call
     * so switching streams, servers, qualities, or downloading protected HLS/DASH segments never
     * leaks stale headers and always blocks non-HTTPS URIs.
     */
    fun createDynamicHttpDataSourceFactory(
        headersProvider: (Uri) -> Map<String, String>,
        readTimeoutMs: Int = 25_000,
    ): DataSource.Factory = DynamicPerStreamHttpDataSourceFactory(
        headersProvider = headersProvider,
        readTimeoutMs = readTimeoutMs,
    )

    /**
     * Wraps [DefaultHttpDataSource.Factory] inside [DefaultDataSource.Factory] with a strict URI
     * scheme guard, allowing https://, content://, and app-private offline subtitle files while
     * rejecting http://, untrusted file://, javascript:, data:, and intent: URIs.
     */
    fun createMediaDataSourceFactory(
        appContext: Context,
        headers: AnimeStreamHeaders,
        offlineCache: Cache? = null,
    ): DataSource.Factory = createUnifiedMediaDataSourceFactory(
        appContext = appContext,
        headersProvider = { headers.toRequestProperties() },
        offlineCache = offlineCache,
        subtitleOffsetMsProvider = { 0L },
    )

    /**
     * Unified Media3 [DataSource.Factory] used by the single consolidated ExoPlayer engine:
     * - Dynamically injects per-stream headers per request via [DefaultHttpDataSource.Factory]
     * - Enforces HTTPS / content:// / app-private subtitle URI safety
     * - Reads completed offline downloads from Media3 [Cache] when available
     * - Applies live WebVTT / SRT cue timestamp shifting whenever [subtitleOffsetMsProvider] != 0
     */
    fun createUnifiedMediaDataSourceFactory(
        appContext: Context,
        headersProvider: (Uri) -> Map<String, String>,
        offlineCache: Cache? = null,
        subtitleOffsetMsProvider: () -> Long = { 0L },
    ): DataSource.Factory {
        val httpFactory = createDynamicHttpDataSourceFactory(headersProvider = headersProvider)
        val defaultFactory = DefaultDataSource.Factory(appContext, httpFactory)
        val safeUpstream = wrapWithSafeUriGuard(defaultFactory, trustedSubtitlesDir(appContext))
        val cachedOrDirect = if (offlineCache == null) {
            safeUpstream
        } else {
            CacheDataSource.Factory()
                .setCache(offlineCache)
                .setUpstreamDataSourceFactory(safeUpstream)
                .setCacheWriteDataSinkFactory(null) // Read-only cache lookup during playback
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
        return SubtitleOffsetDataSourceFactory(
            delegate = cachedOrDirect,
            offsetMsProvider = subtitleOffsetMsProvider,
        )
    }

    fun trustedSubtitlesDir(context: Context): File =
        File(context.applicationContext.filesDir, "offline_subtitles")

    fun wrapWithSafeUriGuard(
        delegate: DataSource.Factory,
        trustedLocalDir: File? = null,
    ): DataSource.Factory = SafeMediaUriDataSourceFactory(delegate, trustedLocalDir)

    /**
     * Builds Media3 [MediaItem.SubtitleConfiguration] entries from API subtitle tracks
     * (and optionally app-private locally downloaded subtitle files), marking the first English
     * track with [C.SELECTION_FLAG_DEFAULT] for auto-selection.
     */
    fun buildSubtitleConfigurations(
        subtitles: List<AnimeSubtitleTrack>,
        trustedLocalDir: File? = null,
    ): List<MediaItem.SubtitleConfiguration> {
        val firstEnglishIndex = subtitles.indexOfFirst { it.isEnglish }
        return subtitles.mapIndexedNotNull { index, sub ->
            val resolvedUri = resolveSubtitleUri(sub.url, trustedLocalDir) ?: return@mapIndexedNotNull null
            val builder = MediaItem.SubtitleConfiguration.Builder(resolvedUri)
                .setMimeType(sub.mimeType)
                .setLabel(sub.label.ifBlank { sub.lang })
                .setLanguage(if (sub.isEnglish) "en" else sub.lang)
            if (index == firstEnglishIndex) {
                builder.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            }
            builder.build()
        }
    }

    private fun resolveSubtitleUri(rawUrlOrPath: String, trustedLocalDir: File?): Uri? {
        val https = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrlOrPath)
        if (https != null) return Uri.parse(https)
        if (trustedLocalDir != null) {
            val file = if (rawUrlOrPath.startsWith("file://")) {
                runCatching { File(Uri.parse(rawUrlOrPath).path.orEmpty()) }.getOrNull()
            } else {
                File(rawUrlOrPath)
            }
            if (file != null && isInsideTrustedDir(file, trustedLocalDir) && file.isFile) {
                return Uri.fromFile(file)
            }
        }
        return null
    }

    internal fun isInsideTrustedDir(candidate: File, trustedDir: File): Boolean = runCatching {
        val dirPath = trustedDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        val filePath = candidate.canonicalPath
        filePath.startsWith(dirPath)
    }.getOrDefault(false)

    internal fun isSubtitleUri(uri: Uri?): Boolean {
        val path = uri?.path?.lowercase().orEmpty()
        val raw = uri?.toString()?.lowercase().orEmpty()
        return path.endsWith(".vtt") ||
            path.endsWith(".srt") ||
            raw.contains(".vtt?") ||
            raw.contains(".srt?") ||
            raw.contains("opensubtitles-v3.strem.io") ||
            raw.contains("/subtitles/")
    }

    /**
     * Walks a [Throwable] cause chain to detect Media3 HTTP 403 / 404 / 410 errors that warrant
     * stream-cache invalidation and fresh re-fetch recovery.
     */
    fun extractRecoverableHttpStatusCode(error: Throwable?): Int? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is HttpDataSource.InvalidResponseCodeException) {
                if (current.responseCode in RECOVERABLE_HTTP_CODES) {
                    return current.responseCode
                }
            }
            current = current.cause
            depth++
        }
        return null
    }

    internal const val MAX_SHIFT_BYTES: Int = MAX_SUBTITLE_SHIFT_BYTES
}

@OptIn(UnstableApi::class)
private class DynamicPerStreamHttpDataSourceFactory(
    private val headersProvider: (Uri) -> Map<String, String>,
    private val readTimeoutMs: Int,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = DynamicPerStreamHttpDataSource(
        headersProvider = headersProvider,
        readTimeoutMs = readTimeoutMs,
    )
}

@OptIn(UnstableApi::class)
private class DynamicPerStreamHttpDataSource(
    private val headersProvider: (Uri) -> Map<String, String>,
    private val readTimeoutMs: Int,
) : DataSource {
    private var delegate: DefaultHttpDataSource? = null
    private val transferListeners = mutableListOf<TransferListener>()

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val rawUri = dataSpec.uri.toString()
        if (UrlSecurity.sanitizeHttpsUrlOrNull(rawUri) == null) {
            throw IOException("Blocked unsafe or non-HTTPS HTTP URI: ${dataSpec.uri.scheme}")
        }
        val props = AnimeHttpDataSourceBuilder.buildRequestHeaders(headersProvider(dataSpec.uri))
        val userAgent = props["User-Agent"] ?: AnimeHttpDataSourceBuilder.DEFAULT_USER_AGENT
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(false)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(readTimeoutMs)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(props)
            .createDataSource()
        transferListeners.forEach { http.addTransferListener(it) }
        delegate = http
        return http.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            delegate?.close()
        } finally {
            delegate = null
        }
    }
}

@OptIn(UnstableApi::class)
private class SubtitleOffsetDataSourceFactory(
    private val delegate: DataSource.Factory,
    private val offsetMsProvider: () -> Long,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = SubtitleOffsetDataSource(
        delegate = delegate.createDataSource(),
        offsetMsProvider = offsetMsProvider,
    )
}

@OptIn(UnstableApi::class)
private class SubtitleOffsetDataSource(
    private val delegate: DataSource,
    private val offsetMsProvider: () -> Long,
) : DataSource {
    private var shiftedBytes: ByteArray? = null
    private var readCursor: Int = 0
    private var activeUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val offsetMs = offsetMsProvider()
        shiftedBytes = null
        readCursor = 0
        activeUri = dataSpec.uri

        if (offsetMs == 0L || !AnimeHttpDataSourceBuilder.isSubtitleUri(dataSpec.uri)) {
            return delegate.open(dataSpec)
        }

        // Read subtitle text fully, apply cue timestamp offset, and serve from memory
        delegate.open(dataSpec)
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        try {
            while (true) {
                val count = delegate.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                if (count > 0) {
                    if (out.size() + count > AnimeHttpDataSourceBuilder.MAX_SHIFT_BYTES) {
                        // Safety cap exceeded; abort shifting cleanly
                        break
                    }
                    out.write(buffer, 0, count)
                }
            }
        } finally {
            delegate.close()
        }

        val rawText = out.toByteArray().toString(Charsets.UTF_8)
        val transformed = SubtitleTimestampShifter.shiftSubtitleText(rawText, offsetMs)
            .toByteArray(Charsets.UTF_8)
        shiftedBytes = transformed
        readCursor = dataSpec.position.toInt().coerceIn(0, transformed.size)
        return (transformed.size - readCursor).toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val bytes = shiftedBytes ?: return delegate.read(buffer, offset, length)
        if (readCursor >= bytes.size) return C.RESULT_END_OF_INPUT
        val toRead = minOf(length, bytes.size - readCursor)
        System.arraycopy(bytes, readCursor, buffer, offset, toRead)
        readCursor += toRead
        return toRead
    }

    override fun getUri(): Uri? = activeUri ?: delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun close() {
        val wasMemoryBacked = shiftedBytes != null
        shiftedBytes = null
        readCursor = 0
        activeUri = null
        if (!wasMemoryBacked) {
            delegate.close()
        }
    }
}

@OptIn(UnstableApi::class)
private class SafeMediaUriDataSourceFactory(
    private val delegate: DataSource.Factory,
    private val trustedLocalDir: File?,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        SafeMediaUriDataSource(delegate.createDataSource(), trustedLocalDir)
}

@OptIn(UnstableApi::class)
private class SafeMediaUriDataSource(
    private val delegate: DataSource,
    private val trustedLocalDir: File?,
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val uriString = dataSpec.uri.toString()
        val isAllowed = UrlSecurity.isSafeMediaUriString(uriString) ||
            (
                trustedLocalDir != null &&
                    dataSpec.uri.scheme.equals("file", ignoreCase = true) &&
                    !dataSpec.uri.path.isNullOrBlank() &&
                    AnimeHttpDataSourceBuilder.isInsideTrustedDir(File(dataSpec.uri.path!!), trustedLocalDir)
                )
        if (!isAllowed) {
            throw IOException("Blocked unsafe media URI scheme: ${dataSpec.uri.scheme}")
        }
        return delegate.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate.read(buffer, offset, length)

    override fun getUri(): Uri? = delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun close() {
        delegate.close()
    }
}
