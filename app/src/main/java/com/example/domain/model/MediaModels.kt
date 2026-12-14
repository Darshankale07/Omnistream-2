package com.example.domain.model

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeStreamHeaders

enum class MediaSource {
    CINEMETA_MOVIE,
    CINEMETA_SERIES,
    TMDB_MOVIE,
    TMDB_TV,
    TVMAZE_TV,
    ARCHIVE_MOVIE,
    IPTV_CHANNEL,
    ANIME,
    ;

    val isPlayableInApp: Boolean
        get() = this == ARCHIVE_MOVIE || this == IPTV_CHANNEL

    val supportsStreamAdapter: Boolean
        get() = this == CINEMETA_MOVIE ||
            this == CINEMETA_SERIES ||
            this == TMDB_MOVIE ||
            this == TMDB_TV ||
            this == TVMAZE_TV ||
            this == ANIME

    val isSeries: Boolean
        get() = this == CINEMETA_SERIES || this == TMDB_TV || this == TVMAZE_TV

    val isAnime: Boolean
        get() = this == ANIME

    val isEpisodic: Boolean
        get() = isSeries || isAnime

    val isMovie: Boolean
        get() = this == CINEMETA_MOVIE || this == TMDB_MOVIE || this == ARCHIVE_MOVIE

    val isLive: Boolean
        get() = this == IPTV_CHANNEL

    companion object {
        fun fromNameOrNull(value: String): MediaSource? =
            entries.firstOrNull { it.name == value }
    }
}

/**
 * Category of media played by the single unified PlayerScreen / PlayerViewModel.
 */
enum class PlaybackType {
    ARCHIVE_VOD,
    LIVE_TV,
    OFFLINE_DOWNLOAD,
    LOCAL_FILE,
    DIRECT_URL,
    SERIES,
    ANIME,
    ;

    companion object {
        fun infer(source: MediaSource, rawStreamUrl: String?): PlaybackType {
            val trimmed = rawStreamUrl?.trim().orEmpty()
            return when {
                trimmed.startsWith("content://", ignoreCase = true) -> LOCAL_FILE
                trimmed.startsWith("https://", ignoreCase = true) && source == MediaSource.ARCHIVE_MOVIE && rawStreamUrl != null -> DIRECT_URL
                source == MediaSource.IPTV_CHANNEL -> LIVE_TV
                source == MediaSource.ARCHIVE_MOVIE -> ARCHIVE_VOD
                source == MediaSource.ANIME -> ANIME
                source.isSeries -> SERIES
                else -> ARCHIVE_VOD
            }
        }
    }
}

/**
 * Single unified playback request shared by Archive.org, IPTV-org live TV,
 * downloaded files, local device files, direct HTTPS links, series, and anime.
 */
data class PlaybackRequest(
    val source: MediaSource,
    val exactId: String,
    val title: String,
    val expectedDurationSec: Long? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val animeEpisodeId: String? = null,
    val animeAudioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    val directMediaUri: String? = null,
    val localSubtitleUri: String? = null,
    val posterUrl: String? = null,
    val streamUrl: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
    val standaloneAudioUrl: String? = null,
    val type: PlaybackType = PlaybackType.infer(source, streamUrl ?: directMediaUri),
) {
    val id: String
        get() = exactId

    val effectiveStreamUrl: String?
        get() = streamUrl?.takeIf { it.isNotBlank() } ?: directMediaUri?.takeIf { it.isNotBlank() }

    val anilistIdOrNull: Int?
        get() = if (source == MediaSource.ANIME) exactId.toIntOrNull() else null
}

enum class HomeSection {
    TRENDING,
    POPULAR,
    IMDB_TOP_CHARTS,
    FREE_TO_WATCH,
    LIVE_TV,
}

enum class MediaCollectionStatus(val displayLabel: String) {
    WATCHING("Watching"),
    COMPLETED("Completed"),
    PLAN_TO_WATCH("Plan to Watch"),
    DROPPED("Dropped"),
    ;

    companion object {
        fun fromNameOrDefault(raw: String?): MediaCollectionStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PLAN_TO_WATCH
    }
}

enum class MediaCollectionCategory {
    MOVIE,
    SERIES,
    ;

    companion object {
        fun fromSource(source: MediaSource): MediaCollectionCategory =
            if (source.isSeries) SERIES else MOVIE

        fun fromNameOrDefault(raw: String?, source: MediaSource): MediaCollectionCategory =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: fromSource(source)
    }
}

enum class LanguageFilterOption(
    val label: String,
    val tmdbLanguageParam: String?,
    val tvMazeLanguageNames: Set<String> = emptySet(),
    val matchKeywords: Set<String> = emptySet(),
) {
    ALL("All", null),
    HINDI("Hindi", "hi", setOf("hindi"), setOf("hindi", "hi", "bollywood", "india")),
    ENGLISH("English", "en", setOf("english"), setOf("english", "en", "usa", "uk")),
    TAMIL("Tamil", "ta", setOf("tamil"), setOf("tamil", "ta", "kollywood")),
    TELUGU("Telugu", "te", setOf("telugu"), setOf("telugu", "te", "tollywood")),
    KOREAN("Korean", "ko", setOf("korean"), setOf("korean", "ko", "korea", "k-drama")),
    JAPANESE("Japanese", "ja", setOf("japanese"), setOf("japanese", "ja", "japan", "anime")),
}

enum class IptvLanguageFilter(
    val label: String,
    val languageCodes: Set<String> = emptySet(),
    val countryCodes: Set<String> = emptySet(),
    val keywords: Set<String> = emptySet(),
) {
    ALL("All"),
    HINDI("Hindi", setOf("hin", "hi"), setOf("IN"), setOf("hindi", "aaj tak", "ndtv", "zee", "sony", "star", "dd ")),
    ENGLISH("English", setOf("eng", "en"), setOf("US", "GB", "AU", "CA"), setOf("english", "bbc", "cnn", "news", "abc", "bloomberg")),
    TAMIL("Tamil", setOf("tam", "ta"), setOf("IN"), setOf("tamil", "sun", "vijay", "jaya", "polimer", "puthiya")),
    TELUGU("Telugu", setOf("tel", "te"), setOf("IN"), setOf("telugu", "etv", "maa", "tv9 telugu", "gemini", "sakshi")),
    MARATHI("Marathi", setOf("mar", "mr"), setOf("IN"), setOf("marathi", "abp majha", "zee 24 taas", "lokshahi", "saam")),
}

enum class AudioLanguagePreference(
    val label: String,
    val isoCodes: Set<String>,
    val variantKey: String,
) {
    AUTO("Auto (Original)", emptySet(), "auto"),
    HINDI("Hindi", setOf("hi", "hin", "hindi"), "dub-hi"),
    ENGLISH("English", setOf("en", "eng", "english"), "dub-en"),
    TAMIL("Tamil", setOf("ta", "tam", "tamil"), "dub-ta"),
    TELUGU("Telugu", setOf("te", "tel", "telugu"), "dub-te"),
    MALAYALAM("Malayalam", setOf("ml", "mal", "malayalam"), "dub-ml"),
    KANNADA("Kannada", setOf("kn", "kan", "kannada"), "dub-kn"),
    KOREAN("Korean", setOf("ko", "kor", "korean"), "dub-ko"),
    JAPANESE("Japanese", setOf("ja", "jpn", "japanese"), "sub"),
    ;

    val code: String
        get() = isoCodes.firstOrNull() ?: "auto"

    fun matchesLanguage(rawCodeOrLabel: String?): Boolean {
        if (this == AUTO || rawCodeOrLabel.isNullOrBlank()) return false
        val normalized = rawCodeOrLabel.trim().lowercase()
        return normalized == variantKey ||
            isoCodes.any { code ->
                normalized == code ||
                    normalized.startsWith("$code-") ||
                    normalized.startsWith("${code}_") ||
                    normalized.contains(code) && code.length >= 3
            }
    }

    companion object {
        fun fromNameOrDefault(raw: String?): AudioLanguagePreference =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO

        fun fromCodeOrDefault(raw: String?): AudioLanguagePreference {
            if (raw.isNullOrBlank()) return AUTO
            val trimmed = raw.trim()
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
                ?: entries.firstOrNull { it != AUTO && it.matchesLanguage(trimmed) }
                ?: AUTO
        }
    }
}

enum class SubtitleLanguagePreference(
    val label: String,
    val isoCodes: Set<String>,
) {
    ENGLISH("English", setOf("en", "eng", "english")),
    HINDI("Hindi", setOf("hi", "hin", "hindi")),
    TAMIL("Tamil", setOf("ta", "tam", "tamil")),
    TELUGU("Telugu", setOf("te", "tel", "telugu")),
    MALAYALAM("Malayalam", setOf("ml", "mal", "malayalam")),
    KANNADA("Kannada", setOf("kn", "kan", "kannada")),
    OFF("Off", emptySet()),
    ;

    val code: String
        get() = isoCodes.firstOrNull() ?: "off"

    fun matchesLanguage(rawCodeOrLabel: String?): Boolean {
        if (this == OFF || rawCodeOrLabel.isNullOrBlank()) return false
        val normalized = rawCodeOrLabel.trim().lowercase()
        return isoCodes.any { code ->
            normalized == code ||
                normalized.startsWith("$code-") ||
                normalized.startsWith("${code}_") ||
                (code.length >= 3 && normalized.contains(code))
        }
    }

    companion object {
        fun fromNameOrDefault(raw: String?): SubtitleLanguagePreference =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ENGLISH

        fun fromCodeOrDefault(raw: String?): SubtitleLanguagePreference {
            if (raw.isNullOrBlank()) return ENGLISH
            val trimmed = raw.trim()
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
                ?: entries.firstOrNull { it != OFF && it.matchesLanguage(trimmed) }
                ?: ENGLISH
        }
    }
}

enum class GenreFilterOption(
    val label: String,
    val tmdbMovieGenreId: Int?,
    val tmdbTvGenreId: Int?,
    val tvMazeGenreNames: Set<String> = emptySet(),
) {
    ALL("All Genres", null, null),
    ACTION("Action", 28, 10759, setOf("action", "adventure")),
    THRILLER("Thriller", 53, 9648, setOf("thriller", "mystery")),
    SCIFI("Sci-Fi", 878, 10765, setOf("science-fiction", "fantasy")),
    DRAMA("Drama", 18, 18, setOf("drama")),
    COMEDY("Comedy", 35, 35, setOf("comedy")),
    CRIME("Crime", 80, 80, setOf("crime")),
    HORROR("Horror", 27, 9648, setOf("horror", "supernatural")),
}

data class MediaItem(
    val exactId: String,
    val source: MediaSource,
    val title: String,
    val subtitle: String = "",
    val overview: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String? = null,
    val rating: Double? = null,
    val durationSeconds: Long? = null,
    val originalLanguage: String? = null,
    val genreIds: List<Int> = emptyList(),
    val hasHindiDub: Boolean = false,
) {
    val mediaKey: String
        get() = buildMediaKey(source, exactId)

    companion object {
        fun buildMediaKey(source: MediaSource, exactId: String): String = "${source.name}:$exactId"
    }
}

data class CastMember(
    val id: String,
    val name: String,
    val character: String,
    val profileUrl: String?,
)

data class WatchProvider(
    val id: Int,
    val name: String,
    val logoUrl: String?,
    val category: WatchProviderCategory,
    val deepLinkUrl: String? = null,
    val priceLabel: String? = null,
    val qualityLabel: String? = null,
)

enum class WatchProviderCategory {
    STREAM,
    FREE,
    RENT,
    BUY,
}

data class WatchProvidersInfo(
    val regionCode: String,
    val justWatchLink: String?,
    val providers: List<WatchProvider>,
    val isEnrichedDeepLinks: Boolean = false,
)

data class MultiSourceRatings(
    val imdbId: String? = null,
    val imdbRating: Double? = null,
    val imdbVotes: String? = null,
    val rottenTomatoesTomatometer: Int? = null,
    val rottenTomatoesAudience: Int? = null,
    val metacriticScore: Int? = null,
    val letterboxdRating: Double? = null,
    val episodeImdbRatings: Map<String, Double> = emptyMap(),
) {
    fun hasAnyExternalScore(): Boolean =
        imdbRating != null ||
            rottenTomatoesTomatometer != null ||
            metacriticScore != null ||
            letterboxdRating != null

    fun ratingForEpisode(seasonNumber: Int, episodeNumber: Int): Double? =
        episodeImdbRatings[episodeKey(seasonNumber, episodeNumber)]

    companion object {
        fun episodeKey(seasonNumber: Int, episodeNumber: Int): String =
            "S${seasonNumber}E${episodeNumber}"
    }
}

data class TvUpcomingEpisode(
    val showKey: String,
    val showTitle: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val episodeTitle: String,
    val airDate: String? = null,
    val airEpochSeconds: Long? = null,
    val networkName: String? = null,
)

data class AnimeAiringScheduleEntry(
    val anilistId: Int,
    val title: String,
    val coverImageUrl: String? = null,
    val episodeNumber: Int,
    val airingAtEpochSeconds: Long,
    val source: String = "anilist",
)

data class TvSeasonSummary(
    val seasonNumber: Int,
    val name: String,
    val episodeCount: Int,
    val airDate: String? = null,
    val posterUrl: String? = null,
    val overview: String = "",
)

data class TvEpisode(
    val seasonNumber: Int,
    val episodeNumber: Int,
    val title: String,
    val overview: String = "",
    val stillUrl: String? = null,
    val runtimeMinutes: Int? = null,
    val airDate: String? = null,
    val rating: Double? = null,
    val imdbRating: Double? = null,
)

data class TvEpisodeProgress(
    val episodeKey: String,
    val mediaKey: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val episodeTitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val watched: Boolean = false,
    val updatedAt: Long = 0L,
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            if (watched) 1f else 0f
        }

    companion object {
        fun buildEpisodeKey(mediaKey: String, seasonNumber: Int, episodeNumber: Int): String =
            "$mediaKey:S${seasonNumber.coerceAtLeast(1)}:E${episodeNumber.coerceAtLeast(1)}"
    }
}

data class FranchiseCollection(
    val id: Long,
    val name: String,
    val overview: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val parts: List<MediaItem> = emptyList(),
)

data class MediaCollectionEntry(
    val mediaKey: String,
    val exactId: String,
    val source: MediaSource,
    val category: MediaCollectionCategory,
    val title: String,
    val subtitle: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String? = null,
    val rating: Double? = null,
    val status: MediaCollectionStatus = MediaCollectionStatus.PLAN_TO_WATCH,
    val lastWatchedSeason: Int = 1,
    val lastWatchedEpisode: Int = 1,
    val lastPositionMs: Long = 0L,
    val lastDurationMs: Long = 0L,
    val totalEpisodes: Int? = null,
    val updatedAt: Long = 0L,
) {
    val progressFraction: Float
        get() = if (lastDurationMs > 0L) {
            (lastPositionMs.toFloat() / lastDurationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    fun toMediaItem(): MediaItem = MediaItem(
        exactId = exactId,
        source = source,
        title = title,
        subtitle = subtitle,
        posterUrl = posterUrl,
        backdropUrl = backdropUrl,
        year = year,
        rating = rating,
        durationSeconds = if (lastDurationMs > 0L) lastDurationMs / 1000L else null,
    )
}

data class MediaDetails(
    val item: MediaItem,
    val imdbId: String? = null,
    val genres: List<String> = emptyList(),
    val cast: List<CastMember> = emptyList(),
    val similar: List<MediaItem> = emptyList(),
    val watchProviders: WatchProvidersInfo? = null,
    val ratings: MultiSourceRatings? = null,
    val upcomingEpisode: TvUpcomingEpisode? = null,
    val seasons: List<TvSeasonSummary> = emptyList(),
    val initialSeasonEpisodes: List<TvEpisode> = emptyList(),
    val franchiseCollection: FranchiseCollection? = null,
    val numberOfSeasons: Int? = null,
    val numberOfEpisodes: Int? = null,
    val channelCountry: String? = null,
    val channelCategory: String? = null,
    val isTvMazeFallback: Boolean = false,
    val trailerYoutubeId: String? = null,
    val logoUrl: String? = null,
    val ageRating: String? = null,
)

data class ExternalSubtitleTrack(
    val label: String,
    val url: String,
    val mimeType: String,
    val language: String? = null,
)

data class StreamAudioVariant(
    val id: String,
    val label: String,
    val languageCode: String? = null,
    val streamUrl: String,
    val mimeType: String = "application/x-mpegURL",
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
    val requestHeaders: Map<String, String> = headers.toRequestProperties(),
) {
    fun effectiveHeadersMap(): Map<String, String> =
        if (requestHeaders.isNotEmpty()) {
            AnimeStreamHeaders.fromRawMap(requestHeaders).toRequestProperties()
        } else {
            headers.toRequestProperties()
        }
}

data class StreamQualityOption(
    val label: String,
    val resolutionHeight: Int? = null,
    val streamUrl: String,
    val mimeType: String = "application/x-mpegURL",
    val sizeBytes: Long? = null,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val requestHeaders: Map<String, String> = headers.toRequestProperties(),
) {
    fun effectiveHeadersMap(): Map<String, String> =
        if (requestHeaders.isNotEmpty()) {
            AnimeStreamHeaders.fromRawMap(requestHeaders).toRequestProperties()
        } else {
            headers.toRequestProperties()
        }
}

data class VerifiedBackupStream(
    val streamUrl: String,
    val mimeType: String = "application/x-mpegURL",
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val requestHeaders: Map<String, String> = headers.toRequestProperties(),
    val providerId: String? = null,
    val label: String = "Backup",
    val latencyMs: Long = 0L,
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
    val standaloneAudioUrl: String? = null,
    val standaloneAudioLanguage: String? = null,
    val audioLanguages: List<String> = emptyList(),
) {
    fun effectiveHeadersMap(): Map<String, String> =
        if (requestHeaders.isNotEmpty()) {
            AnimeStreamHeaders.fromRawMap(requestHeaders).toRequestProperties()
        } else {
            headers.toRequestProperties()
        }
}

data class ResolvedPlayback(
    val exactId: String,
    val source: MediaSource,
    val title: String,
    val streamUrl: String,
    val mimeType: String,
    val durationSeconds: Long?,
    val isLive: Boolean,
    val externalSubtitles: List<ExternalSubtitleTrack> = emptyList(),
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val providerId: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val fromCache: Boolean = false,
    val availableAudioVariants: List<StreamAudioVariant> = emptyList(),
    val activeAudioVariantId: String? = null,
    val availableServers: List<String> = emptyList(),
    val availableQualities: List<StreamQualityOption> = emptyList(),
    val isOfflinePlayback: Boolean = false,
    val requestHeaders: Map<String, String> = headers.toRequestProperties(),
    val verifiedBackups: List<VerifiedBackupStream> = emptyList(),
    val standaloneAudioUrl: String? = null,
    val standaloneAudioLanguage: String? = null,
    val audioLanguages: List<String> = emptyList(),
) {
    fun effectiveHeadersMap(): Map<String, String> =
        if (requestHeaders.isNotEmpty()) {
            AnimeStreamHeaders.fromRawMap(requestHeaders).toRequestProperties()
        } else {
            headers.toRequestProperties()
        }
}

enum class PlaybackErrorReason {
    INVALID_SOURCE,
    ID_MISMATCH,
    WRONG_MEDIATYPE,
    NO_PLAYABLE_STREAM,
    DURATION_MISMATCH,
    NON_HTTPS_STREAM,
    NSFW_BLOCKED,
    NETWORK_ERROR,
    PROVIDER_UNCONFIGURED,
    ANTI_BOT_OR_BLOCKED,
}

sealed interface PlaybackResolutionResult {
    data class Success(val playback: ResolvedPlayback) : PlaybackResolutionResult
    data class Failure(val reason: PlaybackErrorReason) : PlaybackResolutionResult
}

data class ContinueWatchingEntry(
    val item: MediaItem,
    val positionMs: Long,
    val durationMs: Long,
    val lastWatchedAt: Long,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}
