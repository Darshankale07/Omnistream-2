package com.example.anime.domain.model

import com.example.core.UrlSecurity

enum class AnimeFeedSection {
    TRENDING,
    TOP_RATED,
    CURRENTLY_AIRING,
    POPULAR_THIS_SEASON,
}

enum class AnimeStatus(val apiValue: String) {
    RELEASING("RELEASING"),
    FINISHED("FINISHED"),
    NOT_YET_RELEASED("NOT_YET_RELEASED"),
    CANCELLED("CANCELLED"),
    HIATUS("HIATUS"),
    ;

    companion object {
        fun fromApiOrNull(raw: String?): AnimeStatus? =
            entries.firstOrNull { it.apiValue.equals(raw, ignoreCase = true) }
    }
}

enum class AnimeCollectionStatus(val label: String) {
    WATCHING("Watching"),
    COMPLETED("Completed"),
    PLAN_TO_WATCH("Plan to Watch"),
    DROPPED("Dropped"),
    ;

    companion object {
        fun fromNameOrNull(raw: String?): AnimeCollectionStatus? =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
    }
}

enum class AnimeAudioTrack(
    val apiParam: String,
    val displayLabel: String,
    val shortLabel: String,
) {
    SUB("sub", "Japanese (SUB)", "Sub"),
    DUB("dub", "English (DUB)", "Eng Dub"),
    HINDI("hindi", "Hindi (DUB)", "Hindi"),
    ;

    companion object {
        fun fromNameOrDefault(raw: String?): AnimeAudioTrack {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.equals("hindi_dub", ignoreCase = true) || cleaned.equals("hi", ignoreCase = true)) {
                return HINDI
            }
            return entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) } ?: SUB
        }
    }
}

enum class VideoQualityOption(val label: String, val maxWidth: Int?, val maxHeight: Int?) {
    AUTO("Auto", null, null),
    P1080("1080p", 1920, 1080),
    P720("720p", 1280, 720),
    P480("480p", 854, 480),
    P360("360p Data Saver", 640, 360),
}

data class AnimeSearchFilter(
    val query: String = "",
    val genre: String? = null,
    val status: AnimeStatus? = null,
    val page: Int = 1,
    val perPage: Int = 24,
)

data class AnimeStreamingLink(
    val site: String,
    val url: String,
)

data class AnimeSeasonLink(
    val anilistId: Int,
    val title: String,
    val seasonLabel: String,
    val episodeCount: Int? = null,
    val seasonYear: Int? = null,
    val coverImageUrl: String? = null,
    val isCurrent: Boolean = false,
)

data class AnimeItem(
    val anilistId: Int,
    val title: String,
    val nativeTitle: String? = null,
    val coverImageUrl: String? = null,
    val bannerImageUrl: String? = null,
    val synopsis: String = "",
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val averageScore: Int? = null,
    val episodeCount: Int? = null,
    val airedEpisodeCount: Int? = null,
    val status: AnimeStatus? = null,
    val seasonYear: Int? = null,
    val format: String? = null,
    val studio: String? = null,
    val trailerYoutubeId: String? = null,
    val trailerSite: String? = null,
    val streamingLinks: List<AnimeStreamingLink> = emptyList(),
    val malId: Int? = null,
    val hasHindiDub: Boolean = false,
    val relatedSeasons: List<AnimeSeasonLink> = emptyList(),
    val logoUrl: String? = null,
    val ageRating: String? = null,
    val durationMinutes: Int? = null,
    val recommendations: List<AnimeItem> = emptyList(),
)

data class AnimeEpisode(
    val episodeId: String,
    val number: Int,
    val title: String,
    val thumbnailUrl: String? = null,
    val overview: String = "",
    val airDate: String? = null,
    val runtimeMinutes: Int? = null,
    val seasonNumber: Int? = null,
    val seasonEpisodeNumber: Int? = null,
    val isFiller: Boolean = false,
    val hasSub: Boolean = true,
    val hasDub: Boolean = false,
    val hasHindiDub: Boolean = false,
)

data class AnimeStreamQualitySource(
    val url: String,
    val quality: String = "auto",
    val isM3u8: Boolean = true,
)

/**
 * Per-stream HTTP headers required by HLS/DASH/MP4 CDNs for playlists, segments, and external subtitles.
 */
data class AnimeStreamHeaders(
    val referer: String? = null,
    val origin: String? = null,
    val userAgent: String? = null,
    val cookie: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    fun toRequestProperties(): Map<String, String> = buildMap {
        extraHeaders.forEach { (k, v) ->
            val safeKey = sanitizeHeaderName(k)
            val safeVal = sanitizeHeaderValue(v)
            if (safeKey != null && safeVal != null) {
                put(safeKey, safeVal)
            }
        }
        sanitizeHeaderUrl(referer)?.let { put("Referer", it) }
        sanitizeHeaderUrl(origin)?.let { put("Origin", it) }
        sanitizeHeaderValue(userAgent)?.let { put("User-Agent", it) }
        sanitizeHeaderValue(cookie)?.let { put("Cookie", it) }
    }

    fun sanitized(): AnimeStreamHeaders = AnimeStreamHeaders(
        referer = sanitizeHeaderUrl(referer),
        origin = sanitizeHeaderUrl(origin),
        userAgent = sanitizeHeaderValue(userAgent),
        cookie = sanitizeHeaderValue(cookie),
        extraHeaders = buildMap {
            extraHeaders.forEach { (k, v) ->
                val safeKey = sanitizeHeaderName(k)
                val safeVal = sanitizeHeaderValue(v)
                if (safeKey != null && safeVal != null) {
                    put(safeKey, safeVal)
                }
            }
        },
    )

    companion object {
        private val SAFE_HEADER_NAME_REGEX = Regex("^[A-Za-z0-9-]+$")
        private val FORBIDDEN_EXTRA_HEADERS = setOf("host", "content-length", "transfer-encoding", "connection")

        fun fromRawMap(raw: Map<String, String>?, explicitCookie: String? = null): AnimeStreamHeaders {
            var ref: String? = null
            var org: String? = null
            var ua: String? = null
            var ck: String? = explicitCookie
            val extras = linkedMapOf<String, String>()
            raw.orEmpty().forEach { (k, v) ->
                val lower = k.trim().lowercase()
                when (lower) {
                    "referer", "referrer" -> ref = v
                    "origin" -> org = v
                    "user-agent" -> ua = v
                    "cookie", "set-cookie", "signcookie" -> if (ck.isNullOrBlank()) ck = v
                    else -> {
                        val safeKey = sanitizeHeaderName(k)
                        val safeVal = sanitizeHeaderValue(v)
                        if (safeKey != null && safeVal != null) {
                            extras[safeKey] = safeVal
                        }
                    }
                }
            }
            return AnimeStreamHeaders(
                referer = sanitizeHeaderUrl(ref),
                origin = sanitizeHeaderUrl(org),
                userAgent = sanitizeHeaderValue(ua),
                cookie = sanitizeHeaderValue(ck),
                extraHeaders = extras.toMap(),
            )
        }

        private fun sanitizeHeaderName(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (!SAFE_HEADER_NAME_REGEX.matches(trimmed)) return null
            if (trimmed.lowercase() in FORBIDDEN_EXTRA_HEADERS) return null
            return trimmed
        }

        private fun sanitizeHeaderUrl(raw: String?): String? {
            val cleaned = sanitizeHeaderValue(raw) ?: return null
            return UrlSecurity.sanitizeHttpsUrlOrNull(cleaned)
        }

        private fun sanitizeHeaderValue(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            // Block CRLF header injection characters
            if (trimmed.contains('\r') || trimmed.contains('\n')) return null
            return trimmed
        }
    }
}

data class AnimeSubtitleTrack(
    val url: String,
    val lang: String,
    val label: String = lang,
    val mimeType: String = "text/vtt",
) {
    val isEnglish: Boolean
        get() {
            val langLower = lang.trim().lowercase()
            val labelLower = label.trim().lowercase()
            return langLower == "en" ||
                langLower.startsWith("en-") ||
                langLower.startsWith("eng") ||
                labelLower.contains("english")
        }
}

data class AnimeAudioVariant(
    val id: String,
    val label: String,
    val languageCode: String? = null,
    val audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    val streamUrl: String,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val requestHeaders: Map<String, String> = headers.toRequestProperties(),
)

data class AnimeVerifiedBackupStream(
    val streamUrl: String,
    val providerId: String,
    val quality: String = "Auto",
    val isM3u8: Boolean = true,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val subtitles: List<AnimeSubtitleTrack> = emptyList(),
    val latencyMs: Long = 0L,
    val standaloneAudioUrl: String? = null,
    val standaloneAudioLanguage: String? = null,
    val audioLanguages: List<String> = emptyList(),
)

data class AnimeResolvedStream(
    val anilistId: Int,
    val episodeNumber: Int = 1,
    val episodeId: String,
    val audioTrack: AnimeAudioTrack,
    val providerId: String,
    val primaryUrl: String,
    val sources: List<AnimeStreamQualitySource>,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val subtitles: List<AnimeSubtitleTrack> = emptyList(),
    val availableAudioVariants: List<AnimeAudioVariant> = emptyList(),
    val availableServers: List<String> = emptyList(),
    val requestHeaders: Map<String, String> = headers.toRequestProperties(),
    val verifiedBackups: List<AnimeVerifiedBackupStream> = emptyList(),
    val standaloneAudioUrl: String? = null,
    val standaloneAudioLanguage: String? = null,
    val audioLanguages: List<String> = emptyList(),
)

data class AnimeCollectionEntry(
    val anilistId: Int,
    val title: String,
    val coverImageUrl: String? = null,
    val bannerImageUrl: String? = null,
    val totalEpisodes: Int? = null,
    val status: AnimeCollectionStatus,
    val lastWatchedEpisodeNumber: Int = 0,
    val lastWatchedEpisodeId: String? = null,
    val lastPositionMs: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class ProviderHealthResult(
    val providerId: String,
    val isHealthy: Boolean,
    val latencyMs: Long = 0L,
    val statusReason: ProviderHealthStatus,
)

enum class ProviderHealthStatus {
    CONNECTED,
    NOT_CONFIGURED,
    INVALID_HTTPS_URL,
    UNREACHABLE,
    UNEXPECTED_STATUS,
}

enum class AnimeErrorReason {
    NETWORK_ERROR,
    RATE_LIMITED,
    NOT_FOUND,
    PROVIDER_NOT_CONFIGURED,
    NO_PLAYABLE_STREAM,
    NON_HTTPS_BLOCKED,
    INVALID_RESPONSE,
}

sealed interface AnimeServiceResult<out T> {
    data class Success<T>(
        val data: T,
        val fromCache: Boolean = false,
        val rateLimitedRetryAfterSeconds: Int? = null,
    ) : AnimeServiceResult<T>

    data class Failure(
        val reason: AnimeErrorReason,
        val retryAfterSeconds: Int? = null,
    ) : AnimeServiceResult<Nothing>
}
