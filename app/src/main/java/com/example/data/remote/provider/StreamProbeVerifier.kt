package com.example.data.remote.provider

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.ProtocolException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Suspends until this OkHttp [Call] completes and cancels the underlying socket immediately
 * if the parent coroutine is cancelled or hits a timeout.
 */
suspend fun Call.awaitCancellable(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response)
                } else {
                    runCatching { response.close() }
                }
            }
        },
    )
}

data class ActiveFilterRulesSnapshot(
    val blockedAddonIds: List<String>,
    val blockedHostKeywords: List<String>,
    val blockedTitleKeywords: List<String>,
    val minEpisodeDurationSec: Long,
    val minMovieDurationSec: Long,
    val probeTimeoutMs: Long,
)

/**
 * Deterministic filter blocking login-wall addons, dead NoTorrent entries, sign-in placeholder clips,
 * HTML error pages, and suspiciously short promo clips before they ever reach ExoPlayer.
 * Dynamically updated from remote/bundled `providers.json` without requiring an APK rebuild.
 */
object StreamContentFilter {

    private val DEFAULT_BLOCKED_ADDON_IDS = setOf(
        "penguplay",
        "notorrent",
        "desiflix",
    )

    private val DEFAULT_BLOCKED_ADDON_HOST_TOKENS = listOf(
        "pengu.uk",
        "penguplay",
        "notorrent2.workers.dev",
        "notorrent",
    )

    private val DEFAULT_BLOCKED_TITLE_KEYWORDS = listOf(
        "sign in",
        "login required",
        "configure addon",
        "debrid required",
        "subscribe to watch",
        "unavailable",
        "expired",
    )

    @Volatile
    private var dynamicBlockedAddonIds: Set<String> = emptySet()

    @Volatile
    private var dynamicBlockedHostTokens: Set<String> = emptySet()

    @Volatile
    private var dynamicBlockedTitleKeywords: Set<String> = emptySet()

    @Volatile
    private var dynamicMinEpisodeDurationSec: Long = MIN_VALID_FULL_STREAM_SECONDS

    @Volatile
    private var dynamicMinMovieDurationSec: Long = DEFAULT_MIN_MOVIE_DURATION_SECONDS

    @Volatile
    private var dynamicProbeTimeoutMs: Long = DEFAULT_CONFIG_PROBE_TIMEOUT_MS

    @Volatile
    private var dynamicPreferredAudioLanguages: List<String> = listOf("hi", "hin", "hindi", "en", "eng", "ja", "jpn")

    fun updateDynamicBlacklist(hosts: Collection<String>) {
        dynamicBlockedHostTokens = hosts
            .mapNotNull { it.trim().lowercase().takeIf { clean -> clean.isNotEmpty() } }
            .toSet()
    }

    fun updateDynamicFilters(
        blockedAddonIds: Collection<String> = emptyList(),
        blockedHostKeywords: Collection<String> = emptyList(),
        blockedTitleKeywords: Collection<String> = emptyList(),
        minEpisodeDurationSec: Long? = null,
        minMovieDurationSec: Long? = null,
        probeTimeoutMs: Long? = null,
        preferredAudioLanguages: Collection<String>? = null,
    ) {
        dynamicBlockedAddonIds = blockedAddonIds
            .mapNotNull { it.trim().lowercase().takeIf { clean -> clean.isNotEmpty() } }
            .toSet()
        dynamicBlockedHostTokens = blockedHostKeywords
            .mapNotNull { it.trim().lowercase().takeIf { clean -> clean.isNotEmpty() } }
            .toSet()
        dynamicBlockedTitleKeywords = blockedTitleKeywords
            .mapNotNull { it.trim().lowercase().takeIf { clean -> clean.isNotEmpty() } }
            .toSet()
        minEpisodeDurationSec?.takeIf { it in 30L..1800L }?.let { dynamicMinEpisodeDurationSec = it }
        minMovieDurationSec?.takeIf { it in 60L..3600L }?.let { dynamicMinMovieDurationSec = it }
        probeTimeoutMs?.takeIf { it in 1500L..22000L }?.let { dynamicProbeTimeoutMs = it }
        preferredAudioLanguages
            ?.mapNotNull { it.trim().lowercase().takeIf { clean -> clean.isNotEmpty() } }
            ?.takeIf { it.isNotEmpty() }
            ?.let { dynamicPreferredAudioLanguages = it }
    }

    fun activeProbeTimeoutMs(): Long = dynamicProbeTimeoutMs

    fun activeMinEpisodeDurationSec(): Long = dynamicMinEpisodeDurationSec

    fun activeMinMovieDurationSec(): Long = dynamicMinMovieDurationSec

    fun activePreferredAudioLanguages(): List<String> = dynamicPreferredAudioLanguages

    fun activeFilterSnapshot(): ActiveFilterRulesSnapshot = ActiveFilterRulesSnapshot(
        blockedAddonIds = (DEFAULT_BLOCKED_ADDON_IDS + dynamicBlockedAddonIds).sorted(),
        blockedHostKeywords = (DEFAULT_BLOCKED_ADDON_HOST_TOKENS + dynamicBlockedHostTokens).distinct().sorted(),
        blockedTitleKeywords = (DEFAULT_BLOCKED_TITLE_KEYWORDS + dynamicBlockedTitleKeywords).distinct().sorted(),
        minEpisodeDurationSec = dynamicMinEpisodeDurationSec,
        minMovieDurationSec = dynamicMinMovieDurationSec,
        probeTimeoutMs = dynamicProbeTimeoutMs,
    )

    private val BLOCKED_METADATA_PATTERNS = listOf(
        Regex("""\bsign[\s-]?in\b""", RegexOption.IGNORE_CASE),
        Regex("""\blog[\s-]?in\b""", RegexOption.IGNORE_CASE),
        Regex("""\baccount\s+required\b""", RegexOption.IGNORE_CASE),
        Regex("""\bcreate\s+(?:an?\s+)?account\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsubscription\s+required\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsubscribe\s+to\s+watch\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdebrid\s+required\b""", RegexOption.IGNORE_CASE),
        Regex("""\bconfigure\s+addon\b""", RegexOption.IGNORE_CASE),
        Regex("""\bunavailable\b""", RegexOption.IGNORE_CASE),
        Regex("""\bnot\s+available\b""", RegexOption.IGNORE_CASE),
        Regex("""\bno\s+streams?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bpenguplay\b""", RegexOption.IGNORE_CASE),
        Regex("""\bother\s*[-–—]\s*notorrent\b""", RegexOption.IGNORE_CASE),
        Regex("""\bnotorrent\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdead\s+link\b""", RegexOption.IGNORE_CASE),
        Regex("""\bplaceholder\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:stream|playback|video|server)\s+error\b""", RegexOption.IGNORE_CASE),
        Regex("""\berror\s+(?:loading|playing|fetching)\b""", RegexOption.IGNORE_CASE),
    )

    private val PLAYABLE_CONTENT_TYPE_PREFIXES = listOf(
        "video/",
        "application/mp4",
        "application/x-matroska",
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "audio/mpegurl",
        "audio/x-mpegurl",
        "application/dash+xml",
    )

    private val REJECTED_CONTENT_TYPE_PREFIXES = listOf(
        "text/html",
        "application/xhtml",
        "application/json",
        "image/",
    )

    private val EXTINF_DURATION_REGEX = Regex("""#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
    private val DASH_DURATION_REGEX = Regex(
        """mediaPresentationDuration\s*=\s*"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?"""",
        RegexOption.IGNORE_CASE,
    )
    private val MM_SS_DURATION_REGEX = Regex("""\b(\d{1,2}):(\d{2})\b""")
    private val SHORT_MINUTES_REGEX = Regex("""\b(\d+)\s*(?:min|mins|minute|minutes)\b""", RegexOption.IGNORE_CASE)
    private val SHORT_SECONDS_REGEX = Regex("""\b(\d+)\s*(?:sec|secs|second|seconds)\b""", RegexOption.IGNORE_CASE)

    /** Minimum acceptable VOD duration (2 minutes) for full episodes. */
    const val MIN_VALID_FULL_STREAM_SECONDS: Long = 120L

    /** Default minimum acceptable VOD duration (5 minutes) for movies. */
    const val DEFAULT_MIN_MOVIE_DURATION_SECONDS: Long = 300L

    /** Default probe timeout (5 seconds) matching providers.json defaults. */
    const val DEFAULT_CONFIG_PROBE_TIMEOUT_MS: Long = 5_000L

    /** Expected duration threshold (20 minutes) above which short clips are rejected as promos/placeholders. */
    const val FULL_EPISODE_THRESHOLD_SECONDS: Long = 1_200L

    /** Minimum Content-Length for progressive video files (256 KB) to reject tiny error clips. */
    const val MIN_PROGRESSIVE_VIDEO_BYTES: Long = 256L * 1024L

    fun isBlockedAddonId(id: String?): Boolean {
        val lower = id?.trim()?.lowercase().orEmpty()
        if (lower.isEmpty()) return false
        return DEFAULT_BLOCKED_ADDON_IDS.any { lower == it || lower.contains(it) } ||
            dynamicBlockedAddonIds.any { lower == it || lower.contains(it) }
    }

    fun isBlockedAddonHost(urlOrId: String?): Boolean {
        val lower = urlOrId?.trim()?.lowercase().orEmpty()
        if (lower.isEmpty()) return false
        return DEFAULT_BLOCKED_ADDON_HOST_TOKENS.any { lower.contains(it) } ||
            dynamicBlockedHostTokens.any { lower.contains(it) } ||
            isBlockedAddonId(lower)
    }

    fun isBlockedAddonEndpoint(id: String?, url: String?): Boolean =
        isBlockedAddonId(id) || isBlockedAddonHost(id) || isBlockedAddonHost(url)

    fun hasBlockedStreamMetadata(
        name: String?,
        title: String?,
        description: String? = null,
    ): Boolean {
        val combined = listOfNotNull(name, title, description)
            .joinToString(" ")
            .trim()
        if (combined.isEmpty()) return false
        if (BLOCKED_METADATA_PATTERNS.any { it.containsMatchIn(combined) }) return true
        val lower = combined.lowercase()
        return dynamicBlockedTitleKeywords.any { keyword ->
            keyword.isNotEmpty() && lower.contains(keyword)
        }
    }

    /**
     * Rejects placeholder/promo clips (e.g. < 2 minutes for episodes or < 5 minutes for movies).
     */
    fun isPlaceholderDuration(
        actualDurationSeconds: Long?,
        expectedDurationSeconds: Long?,
        isLive: Boolean = false,
        isMovie: Boolean = false,
    ): Boolean {
        if (isLive) return false
        if (actualDurationSeconds == null || actualDurationSeconds <= 0L) return false
        val minSeconds = if (isMovie || (expectedDurationSeconds != null && expectedDurationSeconds >= 3_600L)) {
            dynamicMinMovieDurationSec
        } else {
            dynamicMinEpisodeDurationSec
        }
        if (expectedDurationSeconds != null && expectedDurationSeconds >= FULL_EPISODE_THRESHOLD_SECONDS) {
            return actualDurationSeconds < minSeconds
        }
        // Even without explicit expected duration, non-live movies/episodes under minimum threshold are promo/nag clips
        if (expectedDurationSeconds == null) {
            return actualDurationSeconds < minSeconds
        }
        return false
    }

    /**
     * Extracts explicit short duration clues from stream metadata if provided (e.g. "0:45", "1 min").
     */
    fun parseDurationSecondsFromMetadata(text: String?): Long? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null

        val colonMatch = MM_SS_DURATION_REGEX.find(raw)
        if (colonMatch != null) {
            val mins = colonMatch.groupValues[1].toLongOrNull() ?: return null
            val secs = colonMatch.groupValues[2].toLongOrNull() ?: return null
            if (secs < 60L) {
                return mins * 60L + secs
            }
        }
        val minsMatch = SHORT_MINUTES_REGEX.find(raw)
        if (minsMatch != null) {
            val mins = minsMatch.groupValues[1].toLongOrNull()
            if (mins != null && mins > 0L) return mins * 60L
        }
        val secsMatch = SHORT_SECONDS_REGEX.find(raw)
        if (secsMatch != null) {
            val secs = secsMatch.groupValues[1].toLongOrNull()
            if (secs != null && secs > 0L) return secs
        }
        return null
    }

    /**
     * Sums `#EXTINF` segment durations for VOD HLS playlists (only when `#EXT-X-ENDLIST` is present).
     * Returns null for master playlists (`#EXT-X-STREAM-INF`) or live rolling playlists.
     */
    fun parseHlsVodDurationSeconds(manifestBody: String): Long? {
        if (!manifestBody.contains("#EXT-X-ENDLIST", ignoreCase = true)) return null
        if (manifestBody.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return null
        var totalSeconds = 0.0
        var count = 0
        EXTINF_DURATION_REGEX.findAll(manifestBody).forEach { match ->
            val seg = match.groupValues.getOrNull(1)?.toDoubleOrNull()
            if (seg != null && seg > 0.0) {
                totalSeconds += seg
                count++
            }
        }
        return if (count > 0) totalSeconds.toLong().coerceAtLeast(1L) else null
    }

    fun parseDashDurationSeconds(mpdBody: String): Long? {
        val match = DASH_DURATION_REGEX.find(mpdBody) ?: return null
        val hours = match.groupValues.getOrNull(1)?.toLongOrNull() ?: 0L
        val mins = match.groupValues.getOrNull(2)?.toLongOrNull() ?: 0L
        val secs = match.groupValues.getOrNull(3)?.toDoubleOrNull()?.toLong() ?: 0L
        val total = hours * 3600L + mins * 60L + secs
        return total.takeIf { it > 0L }
    }

    fun isLikelyHtmlBody(snippet: String): Boolean {
        val trimmed = snippet.trimStart().lowercase()
        if (trimmed.isEmpty()) return false
        return trimmed.startsWith("<!doctype") ||
            trimmed.startsWith("<html") ||
            trimmed.startsWith("<head") ||
            trimmed.startsWith("<body") ||
            trimmed.contains("<html") ||
            trimmed.contains("<title>")
    }

    fun isPlayableContentType(contentType: String?): Boolean {
        val normalized = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return false
        return PLAYABLE_CONTENT_TYPE_PREFIXES.any { normalized.startsWith(it) }
    }

    fun isRejectedContentType(contentType: String?): Boolean {
        val normalized = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return false
        return REJECTED_CONTENT_TYPE_PREFIXES.any { normalized.startsWith(it) }
    }

    fun isValidHlsManifest(body: String): Boolean {
        val trimmed = body.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return trimmed.startsWith("#EXTM3U", ignoreCase = true)
    }

    fun isValidDashManifest(body: String): Boolean =
        body.contains("<MPD", ignoreCase = true)
}

sealed interface StreamProbeResult {
    data class Verified(
        val latencyMs: Long,
        val resolvedUrl: String,
        val detectedMimeType: String? = null,
        val reportedDurationSeconds: Long? = null,
    ) : StreamProbeResult

    data class Rejected(
        val reason: String,
        val httpStatus: Int? = null,
        val errorBodySnippet: String? = null,
        val isHtmlErrorPage: Boolean = false,
        val isJsonOrErrorPayload: Boolean = false,
    ) : StreamProbeResult {
        /**
         * Some streaming CDNs / protected HLS proxies return HTTP 403 to lightweight
         * pre-probe requests while still playing cleanly in ExoPlayer with full session headers.
         * Keep non-HTML, non-JSON/error 403 rejections eligible for soft-fallback when 0 strictly
         * verified streams pass.
         */
        val isSoftFallback403Eligible: Boolean
            get() = httpStatus == 403 && !isHtmlErrorPage && !isJsonOrErrorPayload
    }
}

interface StreamCandidateVerifier {
    suspend fun verify(
        streamUrl: String,
        headers: Map<String, String> = emptyMap(),
        expectedDurationSeconds: Long? = null,
        isLive: Boolean = false,
    ): StreamProbeResult
}

/**
 * Lightweight pre-playback stream probe verifier using OkHttp:
 * - Confirms HTTP 200/206 (rejects 403, 404, 429 Busy, 5xx, redirect loops, non-HTTPS redirects)
 * - Confirms playable video/HLS/DASH content-type & manifest structure (never HTML error pages)
 * - Rejects login-wall/dummy addon hosts & short promo clips (<2 min for full episodes/movies)
 * - Measures verification latency so StreamOrchestrator can rank fastest healthy servers first.
 */
class HttpStreamProbeVerifier(
    baseHttpClient: OkHttpClient,
    private val probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : StreamCandidateVerifier {

    private val probeClient: OkHttpClient = baseHttpClient.newBuilder()
        .apply {
            // Remove retry interceptors so probing fails fast and never stalls behind backoff loops
            interceptors().removeAll { it.javaClass.simpleName.contains("Retry", ignoreCase = true) }
        }
        .connectTimeout(probeTimeoutMs.coerceAtMost(5_000L), TimeUnit.MILLISECONDS)
        .readTimeout(probeTimeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
        .writeTimeout(3_000L, TimeUnit.MILLISECONDS)
        .callTimeout(probeTimeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun verify(
        streamUrl: String,
        headers: Map<String, String>,
        expectedDurationSeconds: Long?,
        isLive: Boolean,
    ): StreamProbeResult = withContext(Dispatchers.IO) {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(streamUrl)
            ?: return@withContext StreamProbeResult.Rejected("Non-HTTPS or unsafe stream URL")

        if (StreamContentFilter.isBlockedAddonHost(safeUrl)) {
            return@withContext StreamProbeResult.Rejected("Blocked login-wall or dead addon host")
        }

        val lower = safeUrl.lowercase()
        val looksLikeManifest = lower.contains(".m3u8") || lower.contains(".mpd") || lower.contains("m3u8")

        val startedAt = clock()
        try {
            if (looksLikeManifest) {
                probeManifestStream(
                    url = safeUrl,
                    headers = headers,
                    expectedDurationSeconds = expectedDurationSeconds,
                    isLive = isLive,
                    startedAt = startedAt,
                )
            } else {
                probeProgressiveOrUnknownStream(
                    url = safeUrl,
                    headers = headers,
                    expectedDurationSeconds = expectedDurationSeconds,
                    isLive = isLive,
                    startedAt = startedAt,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (pe: ProtocolException) {
            AppLogger.w("StreamProbeVerifier", "Redirect loop / protocol error probing $safeUrl: ${pe.message}")
            StreamProbeResult.Rejected("Redirect loop or protocol error")
        } catch (e: Exception) {
            AppLogger.d("StreamProbeVerifier", "Probe failed for $safeUrl: ${e.message}")
            StreamProbeResult.Rejected(e.message ?: "Network probe error")
        }
    }

    private suspend fun probeManifestStream(
        url: String,
        headers: Map<String, String>,
        expectedDurationSeconds: Long?,
        isLive: Boolean,
        startedAt: Long,
    ): StreamProbeResult {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.apple.mpegurl, application/x-mpegurl, application/dash+xml, */*")
            .get()
        applySanitizedHeaders(
            builder = reqBuilder,
            headers = headers,
            defaultAccept = "application/vnd.apple.mpegurl, application/x-mpegurl, application/dash+xml, */*",
        )

        executeFollowingRedirects(reqBuilder.build()).use { response ->
            val finalUrl = response.request.url.toString()
            if (!UrlSecurity.isSafeHttpsUrl(finalUrl) || StreamContentFilter.isBlockedAddonHost(finalUrl)) {
                return StreamProbeResult.Rejected("Redirected to unsafe or blocked host", response.code)
            }
            if (response.code != 200 && response.code != 206) {
                return buildHttpStatusRejection(response)
            }
            val contentType = response.header("Content-Type")
            if (StreamContentFilter.isRejectedContentType(contentType)) {
                return StreamProbeResult.Rejected("Non-media content-type: $contentType", response.code)
            }
            val rawBytes = readBoundedBytes(response, MAX_MANIFEST_PROBE_BYTES)
            if (rawBytes.isEmpty()) {
                return StreamProbeResult.Rejected("Empty manifest response", response.code)
            }
            val snippet = rawBytes.decodeToString()
            if (StreamContentFilter.isLikelyHtmlBody(snippet)) {
                return StreamProbeResult.Rejected("HTML error page returned instead of manifest", response.code)
            }

            val isHls = StreamContentFilter.isValidHlsManifest(snippet)
            val isDash = !isHls && StreamContentFilter.isValidDashManifest(snippet)
            if (!isHls && !isDash) {
                // Allow redirected progressive binary video payloads even under text/plain or octet-stream
                if (looksLikeVideoMagicBytes(rawBytes) ||
                    (StreamContentFilter.isPlayableContentType(contentType) &&
                        contentType?.lowercase()?.startsWith("video/") == true)
                ) {
                    val latency = (clock() - startedAt).coerceAtLeast(1L)
                    return StreamProbeResult.Verified(
                        latencyMs = latency,
                        resolvedUrl = finalUrl,
                        detectedMimeType = contentType
                            ?.substringBefore(';')
                            ?.trim()
                            ?.takeIf { it.startsWith("video/", ignoreCase = true) }
                            ?: "video/mp4",
                    )
                }
                return StreamProbeResult.Rejected("Invalid HLS/DASH manifest payload", response.code)
            }

            // Only enforce VOD duration checks when we received a complete playlist (HTTP 200, not truncated 206)
            val isCompleteManifest = response.code == 200 && rawBytes.size < MAX_MANIFEST_PROBE_BYTES
            val parsedDuration = if (isCompleteManifest) {
                if (isHls) {
                    StreamContentFilter.parseHlsVodDurationSeconds(snippet)
                } else {
                    StreamContentFilter.parseDashDurationSeconds(snippet)
                }
            } else {
                null
            }

            if (isCompleteManifest &&
                StreamContentFilter.isPlaceholderDuration(parsedDuration, expectedDurationSeconds, isLive)
            ) {
                return StreamProbeResult.Rejected(
                    "Short promo/placeholder clip detected (${parsedDuration}s)",
                    response.code,
                )
            }

            val latency = (clock() - startedAt).coerceAtLeast(1L)
            return StreamProbeResult.Verified(
                latencyMs = latency,
                resolvedUrl = finalUrl,
                detectedMimeType = if (isHls) "application/x-mpegURL" else "application/dash+xml",
                reportedDurationSeconds = parsedDuration,
            )
        }
    }

    private suspend fun probeProgressiveOrUnknownStream(
        url: String,
        headers: Map<String, String>,
        expectedDurationSeconds: Long?,
        isLive: Boolean,
        startedAt: Long,
    ): StreamProbeResult {
        // 1. Lightweight HEAD probe first
        val headBuilder = Request.Builder().url(url).head()
        applySanitizedHeaders(headBuilder, headers)

        var shouldFallbackToRangeGet = false
        executeFollowingRedirects(headBuilder.build()).use { response ->
            val finalUrl = response.request.url.toString()
            if (!UrlSecurity.isSafeHttpsUrl(finalUrl) || StreamContentFilter.isBlockedAddonHost(finalUrl)) {
                return StreamProbeResult.Rejected("Redirected to unsafe or blocked host", response.code)
            }
            when (response.code) {
                200, 206 -> {
                    val contentType = response.header("Content-Type")
                    if (StreamContentFilter.isRejectedContentType(contentType)) {
                        return StreamProbeResult.Rejected("Non-media content-type: $contentType", response.code)
                    }
                    val normalizedType = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                    if (normalizedType.contains("mpegurl") || normalizedType.contains("dash+xml")) {
                        // Verify actual manifest contents and VOD duration!
                        shouldFallbackToRangeGet = true
                    } else if (StreamContentFilter.isPlayableContentType(contentType)) {
                        val contentLength = response.header("Content-Length")?.trim()?.toLongOrNull()
                        if (!isLive && contentLength != null && contentLength in 1L until StreamContentFilter.MIN_PROGRESSIVE_VIDEO_BYTES) {
                            return StreamProbeResult.Rejected("Video file too small ($contentLength bytes)", response.code)
                        }
                        val latency = (clock() - startedAt).coerceAtLeast(1L)
                        return StreamProbeResult.Verified(
                            latencyMs = latency,
                            resolvedUrl = finalUrl,
                            detectedMimeType = normalizedType.ifBlank { null },
                        )
                    } else {
                        // Ambiguous content-type (e.g. application/octet-stream or missing): confirm via byte-range GET
                        shouldFallbackToRangeGet = true
                    }
                }

                400, 403, 405, 501 -> {
                    // Many streaming CDNs/proxies reject HEAD with 403 or 405 while allowing byte-range GET
                    shouldFallbackToRangeGet = true
                }

                else -> {
                    return buildHttpStatusRejection(response)
                }
            }
        }

        if (!shouldFallbackToRangeGet) {
            return StreamProbeResult.Rejected("Unverified progressive stream")
        }

        // 2. Lightweight byte-range GET (`Range: bytes=0-1023`) to confirm HLS/DASH manifest or video magic bytes
        val getBuilder = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-1023")
            .get()
        applySanitizedHeaders(getBuilder, headers)

        executeFollowingRedirects(getBuilder.build()).use { response ->
            val finalUrl = response.request.url.toString()
            if (!UrlSecurity.isSafeHttpsUrl(finalUrl) || StreamContentFilter.isBlockedAddonHost(finalUrl)) {
                return StreamProbeResult.Rejected("Redirected to unsafe or blocked host", response.code)
            }
            if (response.code != 200 && response.code != 206) {
                return buildHttpStatusRejection(response)
            }
            val contentType = response.header("Content-Type")
            if (StreamContentFilter.isRejectedContentType(contentType)) {
                return StreamProbeResult.Rejected("Non-media content-type: $contentType", response.code)
            }

            val bytes = readBoundedBytes(response, MAX_RANGE_PROBE_BYTES)
            if (bytes.isEmpty()) {
                return StreamProbeResult.Rejected("Empty response body", response.code)
            }

            val textPreview = bytes.decodeToString()
            if (StreamContentFilter.isLikelyHtmlBody(textPreview)) {
                return StreamProbeResult.Rejected("HTML error page returned", response.code)
            }

            // Accept HLS manifests even under text/plain or application/octet-stream or short EXT-X-TARGETDURATION
            if (StreamContentFilter.isValidHlsManifest(textPreview)) {
                val isCompleteManifest = response.code == 200 && bytes.size < MAX_RANGE_PROBE_BYTES
                val parsedDuration = if (isCompleteManifest) {
                    StreamContentFilter.parseHlsVodDurationSeconds(textPreview)
                } else {
                    null
                }
                if (isCompleteManifest &&
                    StreamContentFilter.isPlaceholderDuration(parsedDuration, expectedDurationSeconds, isLive)
                ) {
                    return StreamProbeResult.Rejected("Short HLS promo clip (${parsedDuration}s)", response.code)
                }
                val latency = (clock() - startedAt).coerceAtLeast(1L)
                return StreamProbeResult.Verified(
                    latencyMs = latency,
                    resolvedUrl = finalUrl,
                    detectedMimeType = "application/x-mpegURL",
                    reportedDurationSeconds = parsedDuration,
                )
            }
            if (StreamContentFilter.isValidDashManifest(textPreview)) {
                val isCompleteManifest = response.code == 200 && bytes.size < MAX_RANGE_PROBE_BYTES
                val parsedDuration = if (isCompleteManifest) {
                    StreamContentFilter.parseDashDurationSeconds(textPreview)
                } else {
                    null
                }
                if (isCompleteManifest &&
                    StreamContentFilter.isPlaceholderDuration(parsedDuration, expectedDurationSeconds, isLive)
                ) {
                    return StreamProbeResult.Rejected("Short DASH promo clip (${parsedDuration}s)", response.code)
                }
                val latency = (clock() - startedAt).coerceAtLeast(1L)
                return StreamProbeResult.Verified(
                    latencyMs = latency,
                    resolvedUrl = finalUrl,
                    detectedMimeType = "application/dash+xml",
                    reportedDurationSeconds = parsedDuration,
                )
            }

            val normalizedType = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val isBinaryVideoContainer = looksLikeVideoMagicBytes(bytes)
            val isOctetOrGenericBinary = normalizedType == "application/octet-stream" ||
                normalizedType == "binary/octet-stream" ||
                normalizedType.isEmpty()
            val totalBytes = parseTotalBytesFromRangeOrLength(response)
            val isTrustedDirectMediaBinary = isOctetOrGenericBinary &&
                !looksLikeJsonOrXmlText(textPreview) &&
                (
                    isBinaryVideoContainer ||
                        looksLikeDirectVideoUrl(finalUrl) ||
                        (totalBytes != null && totalBytes >= StreamContentFilter.MIN_PROGRESSIVE_VIDEO_BYTES)
                    )

            if (StreamContentFilter.isPlayableContentType(contentType) ||
                isTrustedDirectMediaBinary ||
                (isBinaryVideoContainer && normalizedType == "text/plain")
            ) {
                if (!isLive && totalBytes != null && totalBytes in 1L until StreamContentFilter.MIN_PROGRESSIVE_VIDEO_BYTES) {
                    return StreamProbeResult.Rejected("Video file too small ($totalBytes bytes)", response.code)
                }
                val latency = (clock() - startedAt).coerceAtLeast(1L)
                val inferredMime = when {
                    StreamContentFilter.isPlayableContentType(contentType) -> normalizedType
                    isMatroskaMagicBytes(bytes) || finalUrl.lowercase().contains(".mkv") -> "video/x-matroska"
                    finalUrl.lowercase().contains(".webm") -> "video/webm"
                    else -> "video/mp4"
                }
                return StreamProbeResult.Verified(
                    latencyMs = latency,
                    resolvedUrl = finalUrl,
                    detectedMimeType = inferredMime,
                )
            }

            return StreamProbeResult.Rejected("Unrecognized non-media stream payload", response.code)
        }
    }

    private fun looksLikeDirectVideoUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains(".mp4") ||
            lower.contains(".mkv") ||
            lower.contains(".webm") ||
            lower.contains(".ts") ||
            lower.contains("videoplayback") ||
            lower.contains("googleusercontent.com") ||
            lower.contains("googlevideo.com") ||
            lower.contains("pixeldrain.com/api/file") ||
            lower.contains("hubcloud") ||
            lower.contains("fsl-lover") ||
            lower.contains("r2.dev")
    }

    private fun looksLikeJsonOrXmlText(snippet: String): Boolean {
        val trimmed = snippet.trimStart()
        if (trimmed.isEmpty()) return false
        return (trimmed.startsWith("{") && trimmed.contains("\":")) ||
            trimmed.startsWith("<?xml", ignoreCase = true) ||
            trimmed.startsWith("<error", ignoreCase = true)
    }

    private fun isMatroskaMagicBytes(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()

    private fun buildHttpStatusRejection(response: Response): StreamProbeResult.Rejected {
        val contentType = response.header("Content-Type")?.lowercase().orEmpty()
        val rawBody = runCatching {
            readBoundedBytes(response, MAX_ERROR_BODY_PROBE_BYTES).decodeToString()
        }.getOrDefault("")
        val normalizedSnippet = rawBody
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_ERROR_SNIPPET_CHARS)
            .ifBlank { null }
        val trimmedBody = rawBody.trimStart()
        val lowerBody = rawBody.lowercase()
        val isHtmlPage = contentType.startsWith("text/html") ||
            contentType.startsWith("application/xhtml") ||
            StreamContentFilter.isLikelyHtmlBody(rawBody) ||
            lowerBody.contains("sign in") ||
            lowerBody.contains("log in") ||
            lowerBody.contains("just a moment") ||
            lowerBody.contains("cf-challenge") ||
            lowerBody.contains("captcha")
        val isJsonOrErrorPayload = contentType.startsWith("application/json") ||
            trimmedBody.startsWith("{") ||
            lowerBody.contains("invalid or expired") ||
            lowerBody.contains("\"error\"") ||
            lowerBody.contains("error")
        val reason = when {
            response.code == 403 && isHtmlPage -> "HTTP 403 (HTML/login challenge page)"
            response.code == 403 && isJsonOrErrorPayload -> "HTTP 403 (JSON/error payload)"
            else -> "HTTP ${response.code}"
        }
        return StreamProbeResult.Rejected(
            reason = reason,
            httpStatus = response.code,
            errorBodySnippet = normalizedSnippet,
            isHtmlErrorPage = isHtmlPage,
            isJsonOrErrorPayload = isJsonOrErrorPayload,
        )
    }

    private fun applySanitizedHeaders(
        builder: Request.Builder,
        headers: Map<String, String>,
        defaultAccept: String = "*/*",
    ) {
        var hasUserAgent = false
        var hasAccept = false
        headers.forEach { (k, v) ->
            if (!k.equals("Range", ignoreCase = true) && !k.equals("Host", ignoreCase = true)) {
                if (k.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                if (k.equals("Accept", ignoreCase = true)) hasAccept = true
                runCatching { builder.header(k, v) }
            }
        }
        if (!hasUserAgent) {
            builder.header("User-Agent", DEFAULT_PROBE_USER_AGENT)
        }
        if (!hasAccept && defaultAccept.isNotBlank()) {
            builder.header("Accept", defaultAccept)
        }
    }

    private fun readBoundedText(response: okhttp3.Response, maxBytes: Int): String =
        readBoundedBytes(response, maxBytes).decodeToString()

    private fun readBoundedBytes(response: okhttp3.Response, maxBytes: Int): ByteArray {
        val source = response.body?.source() ?: return ByteArray(0)
        source.request(maxBytes.toLong())
        val buffer = source.buffer
        val count = buffer.size.coerceAtMost(maxBytes.toLong()).toInt()
        if (count <= 0) return ByteArray(0)
        val baos = java.io.ByteArrayOutputStream(count)
        buffer.copyTo(baos, 0L, count.toLong())
        return baos.toByteArray()
    }

    /**
     * Executes [initialRequest] while following up to 5 HTTP 301/302/303/307/308 redirects.
     * OkHttp handles redirects at the transport layer, and this explicit loop ensures redirected
     * `.m3u8` / `.mp4` final URLs are captured consistently even when custom interceptors or
     * proxy gateways return raw 3xx responses.
     */
    private suspend fun executeFollowingRedirects(initialRequest: Request, maxRedirects: Int = 5): okhttp3.Response {
        var currentRequest = initialRequest
        var redirects = 0
        while (true) {
            val response = probeClient.newCall(currentRequest).awaitCancellable()
            val code = response.code
            val location = response.header("Location")?.trim()
            if ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308) &&
                !location.isNullOrEmpty() &&
                redirects < maxRedirects
            ) {
                val resolvedHttpUrl = currentRequest.url.resolve(location)
                if (resolvedHttpUrl == null || !UrlSecurity.isSafeHttpsUrl(resolvedHttpUrl.toString())) {
                    return response
                }
                response.close()
                currentRequest = currentRequest.newBuilder()
                    .url(resolvedHttpUrl)
                    .build()
                redirects++
                continue
            }
            return response
        }
    }

    private fun parseTotalBytesFromRangeOrLength(response: okhttp3.Response): Long? {
        val contentRange = response.header("Content-Range")
        if (!contentRange.isNullOrBlank() && contentRange.contains('/')) {
            val totalPart = contentRange.substringAfterLast('/').trim()
            totalPart.toLongOrNull()?.let { return it }
        }
        // On HTTP 206 Partial Content, Content-Length is only the requested range chunk (e.g. 1024 bytes), not total file size.
        return if (response.code == 200) {
            response.header("Content-Length")?.trim()?.toLongOrNull()
        } else {
            null
        }
    }

    private fun looksLikeVideoMagicBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        // MP4/MOV ISO BMFF ("ftyp" at offset 4)
        if (bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        ) return true
        // Matroska / WebM EBML header (0x1A 0x45 0xDF 0xA3)
        if (bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()
        ) return true
        // MPEG-TS sync byte (0x47)
        if (bytes[0] == 0x47.toByte()) return true
        // OggS / FLV / RIFF AVI
        if (bytes[0] == 'F'.code.toByte() && bytes[1] == 'L'.code.toByte() && bytes[2] == 'V'.code.toByte()) return true
        if (bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() && bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()) return true
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()) return true
        return false
    }

    companion object {
        const val DEFAULT_PROBE_TIMEOUT_MS: Long = 5_000L
        private const val MAX_MANIFEST_PROBE_BYTES: Int = 64 * 1024
        private const val MAX_RANGE_PROBE_BYTES: Int = 64 * 1024
        private const val MAX_ERROR_BODY_PROBE_BYTES: Int = 4 * 1024
        private const val MAX_ERROR_SNIPPET_CHARS: Int = 200
        private const val DEFAULT_PROBE_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
