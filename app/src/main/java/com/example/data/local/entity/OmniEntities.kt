package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.model.ContinueWatchingEntry
import com.example.domain.model.MediaCollectionCategory
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaCollectionStatus
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.TvEpisodeProgress

@Entity(
    tableName = "cached_catalog",
    primaryKeys = ["section", "mediaKey"],
    indices = [Index(value = ["section", "sortOrder"])],
)
data class CachedCatalogEntity(
    val section: String,
    val mediaKey: String,
    val exactId: String,
    val source: String,
    val title: String,
    val subtitle: String,
    val overview: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val year: String?,
    val rating: Double?,
    val durationSeconds: Long?,
    val sortOrder: Int,
    val cachedAt: Long,
) {
    fun toDomainOrNull(): MediaItem? {
        val parsedSource = MediaSource.fromNameOrNull(source) ?: return null
        return MediaItem(
            exactId = exactId,
            source = parsedSource,
            title = title,
            subtitle = subtitle,
            overview = overview,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            year = year,
            rating = rating,
            durationSeconds = durationSeconds,
        )
    }
}

@Entity(tableName = "watchlist")
data class WatchlistEntity(
    @PrimaryKey val mediaKey: String,
    val exactId: String,
    val source: String,
    val title: String,
    val subtitle: String,
    val overview: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val year: String?,
    val rating: Double?,
    val durationSeconds: Long?,
    val addedAt: Long,
) {
    fun toDomainOrNull(): MediaItem? {
        val parsedSource = MediaSource.fromNameOrNull(source) ?: return null
        return MediaItem(
            exactId = exactId,
            source = parsedSource,
            title = title,
            subtitle = subtitle,
            overview = overview,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            year = year,
            rating = rating,
            durationSeconds = durationSeconds,
        )
    }
}

@Entity(tableName = "playback_history")
data class PlaybackHistoryEntity(
    @PrimaryKey val mediaKey: String,
    val exactId: String,
    val source: String,
    val title: String,
    val subtitle: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val positionMs: Long,
    val durationMs: Long,
    val isLive: Boolean,
    val completed: Boolean,
    val lastWatchedAt: Long,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeId: String? = null,
    val totalEpisodes: Int? = null,
) {
    fun toContinueWatchingOrNull(): ContinueWatchingEntry? {
        val parsedSource = MediaSource.fromNameOrNull(source) ?: return null
        val item = MediaItem(
            exactId = exactId,
            source = parsedSource,
            title = title,
            subtitle = subtitle,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            durationSeconds = if (durationMs > 0L) durationMs / 1000L else null,
        )
        return ContinueWatchingEntry(
            item = item,
            positionMs = positionMs,
            durationMs = durationMs,
            lastWatchedAt = lastWatchedAt,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
    }
}

@Entity(
    tableName = "media_collection",
    indices = [
        Index(value = ["status", "updatedAt"]),
        Index(value = ["mediaType", "status", "updatedAt"]),
    ],
)
data class MediaCollectionEntity(
    @PrimaryKey val mediaKey: String,
    val exactId: String,
    val source: String,
    val mediaType: String,
    val title: String,
    val subtitle: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val year: String?,
    val rating: Double?,
    val status: String,
    val lastWatchedSeason: Int = 1,
    val lastWatchedEpisode: Int = 1,
    val lastPositionMs: Long = 0L,
    val lastDurationMs: Long = 0L,
    val totalEpisodes: Int? = null,
    val updatedAt: Long,
) {
    fun toDomainOrNull(): MediaCollectionEntry? {
        val parsedSource = MediaSource.fromNameOrNull(source) ?: return null
        return MediaCollectionEntry(
            mediaKey = mediaKey,
            exactId = exactId,
            source = parsedSource,
            category = MediaCollectionCategory.fromNameOrDefault(mediaType, parsedSource),
            title = title,
            subtitle = subtitle,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            year = year,
            rating = rating,
            status = MediaCollectionStatus.fromNameOrDefault(status),
            lastWatchedSeason = lastWatchedSeason.coerceAtLeast(1),
            lastWatchedEpisode = lastWatchedEpisode.coerceAtLeast(1),
            lastPositionMs = lastPositionMs.coerceAtLeast(0L),
            lastDurationMs = lastDurationMs.coerceAtLeast(0L),
            totalEpisodes = totalEpisodes,
            updatedAt = updatedAt,
        )
    }
}

@Entity(
    tableName = "episode_progress",
    indices = [Index(value = ["mediaKey", "seasonNumber", "episodeNumber"])],
)
data class EpisodeProgressEntity(
    @PrimaryKey val episodeKey: String,
    val mediaKey: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val episodeTitle: String,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean,
    val updatedAt: Long,
) {
    fun toDomain(): TvEpisodeProgress = TvEpisodeProgress(
        episodeKey = episodeKey,
        mediaKey = mediaKey,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        episodeTitle = episodeTitle,
        positionMs = positionMs,
        durationMs = durationMs,
        watched = watched,
        updatedAt = updatedAt,
    )
}

@Entity(
    tableName = "media_stream_cache",
    indices = [Index(value = ["expiresAt"])],
)
data class MediaStreamCacheEntity(
    @PrimaryKey val cacheKey: String,
    val tmdbId: Long,
    val mediaType: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val providerId: String,
    val streamUrl: String,
    val mimeType: String,
    val refererHeader: String?,
    val originHeader: String?,
    val userAgentHeader: String?,
    val cookieHeader: String? = null,
    val subtitlesJson: String,
    val cachedAt: Long,
    val expiresAt: Long,
    val contentId: String = "",
    val audioVariant: String = "auto",
    val variantsJson: String = "[]",
)

@Entity(
    tableName = "media_ratings_cache",
    indices = [Index(value = ["expiresAt"])],
)
data class MediaRatingsCacheEntity(
    @PrimaryKey val cacheKey: String,
    val tmdbId: Long?,
    val imdbId: String?,
    val mediaType: String,
    val imdbRating: Double?,
    val imdbVotes: String?,
    val rottenTomatoesTomatometer: Int?,
    val rottenTomatoesAudience: Int?,
    val metacriticScore: Int?,
    val letterboxdRating: Double?,
    val episodeRatingsJson: String,
    val cachedAt: Long,
    val expiresAt: Long,
)

@Entity(
    tableName = "watch_availability_cache",
    indices = [Index(value = ["expiresAt"])],
)
data class WatchAvailabilityCacheEntity(
    @PrimaryKey val cacheKey: String,
    val tmdbId: Long,
    val mediaType: String,
    val regionCode: String,
    val justWatchLink: String?,
    val offersJson: String,
    val cachedAt: Long,
    val expiresAt: Long,
)

@Entity(
    tableName = "imdb_charts_cache",
    indices = [Index(value = ["expiresAt"])],
)
data class ImdbChartCacheEntity(
    @PrimaryKey val chartKey: String,
    val payloadJson: String,
    val cachedAt: Long,
    val expiresAt: Long,
)

@Entity(
    tableName = "airing_schedule_cache",
    indices = [Index(value = ["expiresAt"])],
)
data class AiringScheduleCacheEntity(
    @PrimaryKey val scheduleKey: String,
    val source: String,
    val payloadJson: String,
    val cachedAt: Long,
    val expiresAt: Long,
)

@Entity(
    tableName = "offline_downloads",
    indices = [
        Index(value = ["mediaId", "season", "episode"]),
        Index(value = ["status", "createdAt"]),
    ],
)
data class OfflineDownloadEntity(
    @PrimaryKey val downloadId: String,
    val mediaId: String,
    val mediaType: String,
    val mediaSource: String,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeId: String? = null,
    val posterUrl: String? = null,
    val streamUrl: String,
    val mimeType: String,
    val qualityLabel: String,
    val audioLanguage: String,
    val refererHeader: String? = null,
    val originHeader: String? = null,
    val userAgentHeader: String? = null,
    val cookieHeader: String? = null,
    val localSubtitlePaths: String = "[]",
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val status: String = "QUEUED",
    val createdAt: Long,
    val seriesTitle: String? = null,
    val localPosterPath: String? = null,
    val standaloneAudioUrl: String? = null,
    val localAudioPath: String? = null,
    val audioDownloadedBytes: Long = 0L,
    val audioTotalBytes: Long = 0L,
    val customHeadersJson: String = "{}",
)

