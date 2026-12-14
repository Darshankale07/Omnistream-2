package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.anime.data.local.dao.AnimeCollectionDao
import com.example.anime.data.local.dao.AnimeMetadataCacheDao
import com.example.anime.data.local.dao.AnimeStreamCacheDao
import com.example.anime.data.local.entity.AnimeCollectionEntity
import com.example.anime.data.local.entity.AnimeDetailCacheEntity
import com.example.anime.data.local.entity.AnimeFeedCacheEntity
import com.example.anime.data.local.entity.AnimeStreamCacheEntity
import com.example.data.local.dao.AiringScheduleCacheDao
import com.example.data.local.dao.CatalogCacheDao
import com.example.data.local.dao.ContentReactionDao
import com.example.data.local.dao.EpisodeProgressDao
import com.example.data.local.dao.ImdbChartCacheDao
import com.example.data.local.dao.MediaCollectionDao
import com.example.data.local.dao.MediaRatingsCacheDao
import com.example.data.local.dao.MediaStreamCacheDao
import com.example.data.local.dao.MirrorHealthDao
import com.example.data.local.dao.NetworkResponseCacheDao
import com.example.data.local.dao.OfflineDownloadDao
import com.example.data.local.dao.PlaybackHistoryDao
import com.example.data.local.dao.TelemetryEventDao
import com.example.data.local.dao.WatchAvailabilityCacheDao
import com.example.data.local.dao.WatchlistDao
import com.example.data.local.entity.AiringScheduleCacheEntity
import com.example.data.local.entity.CachedCatalogEntity
import com.example.data.local.entity.ContentReactionEntity
import com.example.data.local.entity.EpisodeProgressEntity
import com.example.data.local.entity.ImdbChartCacheEntity
import com.example.data.local.entity.MediaCollectionEntity
import com.example.data.local.entity.MediaRatingsCacheEntity
import com.example.data.local.entity.MediaStreamCacheEntity
import com.example.data.local.entity.MirrorHealthEntity
import com.example.data.local.entity.NetworkResponseCacheEntity
import com.example.data.local.entity.OfflineDownloadEntity
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.local.entity.TelemetryEventEntity
import com.example.data.local.entity.WatchAvailabilityCacheEntity
import com.example.data.local.entity.WatchlistEntity

@Database(
    entities = [
        CachedCatalogEntity::class,
        WatchlistEntity::class,
        PlaybackHistoryEntity::class,
        AnimeFeedCacheEntity::class,
        AnimeDetailCacheEntity::class,
        AnimeStreamCacheEntity::class,
        AnimeCollectionEntity::class,
        MediaCollectionEntity::class,
        EpisodeProgressEntity::class,
        MediaStreamCacheEntity::class,
        MediaRatingsCacheEntity::class,
        WatchAvailabilityCacheEntity::class,
        ImdbChartCacheEntity::class,
        AiringScheduleCacheEntity::class,
        OfflineDownloadEntity::class,
        TelemetryEventEntity::class,
        ContentReactionEntity::class,
        MirrorHealthEntity::class,
        NetworkResponseCacheEntity::class,
    ],
    version = 12,
    exportSchema = false,
)
abstract class OmniDatabase : RoomDatabase() {
    abstract fun catalogCacheDao(): CatalogCacheDao
    abstract fun watchlistDao(): WatchlistDao
    abstract fun playbackHistoryDao(): PlaybackHistoryDao
    abstract fun mediaCollectionDao(): MediaCollectionDao
    abstract fun episodeProgressDao(): EpisodeProgressDao
    abstract fun mediaStreamCacheDao(): MediaStreamCacheDao
    abstract fun mediaRatingsCacheDao(): MediaRatingsCacheDao
    abstract fun watchAvailabilityCacheDao(): WatchAvailabilityCacheDao
    abstract fun imdbChartCacheDao(): ImdbChartCacheDao
    abstract fun airingScheduleCacheDao(): AiringScheduleCacheDao
    abstract fun offlineDownloadDao(): OfflineDownloadDao
    abstract fun telemetryEventDao(): TelemetryEventDao
    abstract fun contentReactionDao(): ContentReactionDao
    abstract fun mirrorHealthDao(): MirrorHealthDao
    abstract fun networkResponseCacheDao(): NetworkResponseCacheDao

    abstract fun animeMetadataCacheDao(): AnimeMetadataCacheDao
    abstract fun animeStreamCacheDao(): AnimeStreamCacheDao
    abstract fun animeCollectionDao(): AnimeCollectionDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `anime_feed_cache` (
                        `section` TEXT NOT NULL,
                        `anilistId` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `nativeTitle` TEXT,
                        `coverImageUrl` TEXT,
                        `bannerImageUrl` TEXT,
                        `synopsis` TEXT NOT NULL,
                        `genresCsv` TEXT NOT NULL,
                        `tagsCsv` TEXT NOT NULL,
                        `averageScore` INTEGER,
                        `episodeCount` INTEGER,
                        `status` TEXT,
                        `seasonYear` INTEGER,
                        `format` TEXT,
                        `sortOrder` INTEGER NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`section`, `anilistId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_anime_feed_cache_section_sortOrder` ON `anime_feed_cache` (`section`, `sortOrder`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `anime_detail_cache` (
                        `anilistId` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `nativeTitle` TEXT,
                        `coverImageUrl` TEXT,
                        `bannerImageUrl` TEXT,
                        `synopsis` TEXT NOT NULL,
                        `genresCsv` TEXT NOT NULL,
                        `tagsCsv` TEXT NOT NULL,
                        `averageScore` INTEGER,
                        `episodeCount` INTEGER,
                        `status` TEXT,
                        `seasonYear` INTEGER,
                        `format` TEXT,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`anilistId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `anime_stream_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `anilistId` INTEGER NOT NULL,
                        `episodeId` TEXT NOT NULL,
                        `audioTrack` TEXT NOT NULL,
                        `providerId` TEXT NOT NULL,
                        `primaryUrl` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_anime_stream_cache_expiresAt` ON `anime_stream_cache` (`expiresAt`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `anime_collection` (
                        `anilistId` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `coverImageUrl` TEXT,
                        `bannerImageUrl` TEXT,
                        `totalEpisodes` INTEGER,
                        `status` TEXT NOT NULL,
                        `lastWatchedEpisodeNumber` INTEGER NOT NULL,
                        `lastWatchedEpisodeId` TEXT,
                        `lastPositionMs` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`anilistId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_anime_collection_status_updatedAt` ON `anime_collection` (`status`, `updatedAt`)",
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `anime_stream_cache` ADD COLUMN `episodeNumber` INTEGER NOT NULL DEFAULT 1",
                )
                db.execSQL(
                    "ALTER TABLE `anime_stream_cache` ADD COLUMN `refererHeader` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `anime_stream_cache` ADD COLUMN `originHeader` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `anime_stream_cache` ADD COLUMN `userAgentHeader` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `anime_stream_cache` ADD COLUMN `subtitlesJson` TEXT NOT NULL DEFAULT '[]'",
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `media_collection` (
                        `mediaKey` TEXT NOT NULL,
                        `exactId` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `subtitle` TEXT NOT NULL,
                        `posterUrl` TEXT,
                        `backdropUrl` TEXT,
                        `year` TEXT,
                        `rating` REAL,
                        `status` TEXT NOT NULL,
                        `lastWatchedSeason` INTEGER NOT NULL,
                        `lastWatchedEpisode` INTEGER NOT NULL,
                        `lastPositionMs` INTEGER NOT NULL,
                        `lastDurationMs` INTEGER NOT NULL,
                        `totalEpisodes` INTEGER,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`mediaKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_collection_status_updatedAt` ON `media_collection` (`status`, `updatedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_collection_mediaType_status_updatedAt` ON `media_collection` (`mediaType`, `status`, `updatedAt`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `episode_progress` (
                        `episodeKey` TEXT NOT NULL,
                        `mediaKey` TEXT NOT NULL,
                        `seasonNumber` INTEGER NOT NULL,
                        `episodeNumber` INTEGER NOT NULL,
                        `episodeTitle` TEXT NOT NULL,
                        `positionMs` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `watched` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`episodeKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_episode_progress_mediaKey_seasonNumber_episodeNumber` ON `episode_progress` (`mediaKey`, `seasonNumber`, `episodeNumber`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `media_stream_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `tmdbId` INTEGER NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `seasonNumber` INTEGER NOT NULL,
                        `episodeNumber` INTEGER NOT NULL,
                        `providerId` TEXT NOT NULL,
                        `streamUrl` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `refererHeader` TEXT,
                        `originHeader` TEXT,
                        `userAgentHeader` TEXT,
                        `subtitlesJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_stream_cache_expiresAt` ON `media_stream_cache` (`expiresAt`)",
                )

                // Preserve existing Watchlist entries inside the upgraded categorized media_collection table
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `media_collection` (
                        `mediaKey`, `exactId`, `source`, `mediaType`, `title`, `subtitle`,
                        `posterUrl`, `backdropUrl`, `year`, `rating`, `status`,
                        `lastWatchedSeason`, `lastWatchedEpisode`, `lastPositionMs`, `lastDurationMs`,
                        `totalEpisodes`, `updatedAt`
                    )
                    SELECT
                        `mediaKey`,
                        `exactId`,
                        `source`,
                        CASE WHEN `source` IN ('TMDB_TV', 'TVMAZE_TV') THEN 'SERIES' ELSE 'MOVIE' END,
                        `title`,
                        `subtitle`,
                        `posterUrl`,
                        `backdropUrl`,
                        `year`,
                        `rating`,
                        'PLAN_TO_WATCH',
                        1,
                        1,
                        0,
                        0,
                        NULL,
                        `addedAt`
                    FROM `watchlist`
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `media_ratings_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `tmdbId` INTEGER,
                        `imdbId` TEXT,
                        `mediaType` TEXT NOT NULL,
                        `imdbRating` REAL,
                        `imdbVotes` TEXT,
                        `rottenTomatoesTomatometer` INTEGER,
                        `rottenTomatoesAudience` INTEGER,
                        `metacriticScore` INTEGER,
                        `letterboxdRating` REAL,
                        `episodeRatingsJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_ratings_cache_expiresAt` ON `media_ratings_cache` (`expiresAt`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `watch_availability_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `tmdbId` INTEGER NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `regionCode` TEXT NOT NULL,
                        `justWatchLink` TEXT,
                        `offersJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_watch_availability_cache_expiresAt` ON `watch_availability_cache` (`expiresAt`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `imdb_charts_cache` (
                        `chartKey` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`chartKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imdb_charts_cache_expiresAt` ON `imdb_charts_cache` (`expiresAt`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `airing_schedule_cache` (
                        `scheduleKey` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`scheduleKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_airing_schedule_cache_expiresAt` ON `airing_schedule_cache` (`expiresAt`)",
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `media_stream_cache` ADD COLUMN `contentId` TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE `media_stream_cache` ADD COLUMN `audioVariant` TEXT NOT NULL DEFAULT 'auto'",
                )
                db.execSQL(
                    "ALTER TABLE `media_stream_cache` ADD COLUMN `variantsJson` TEXT NOT NULL DEFAULT '[]'",
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `media_stream_cache` ADD COLUMN `cookieHeader` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `anime_stream_cache` ADD COLUMN `cookieHeader` TEXT",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `offline_downloads` (
                        `downloadId` TEXT NOT NULL,
                        `mediaId` TEXT NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `mediaSource` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `season` INTEGER,
                        `episode` INTEGER,
                        `episodeId` TEXT,
                        `posterUrl` TEXT,
                        `streamUrl` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `qualityLabel` TEXT NOT NULL,
                        `audioLanguage` TEXT NOT NULL,
                        `refererHeader` TEXT,
                        `originHeader` TEXT,
                        `userAgentHeader` TEXT,
                        `cookieHeader` TEXT,
                        `localSubtitlePaths` TEXT NOT NULL DEFAULT '[]',
                        `bytesDownloaded` INTEGER NOT NULL DEFAULT 0,
                        `totalBytes` INTEGER NOT NULL DEFAULT 0,
                        `status` TEXT NOT NULL DEFAULT 'QUEUED',
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`downloadId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_offline_downloads_mediaId_season_episode` ON `offline_downloads` (`mediaId`, `season`, `episode`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_offline_downloads_status_createdAt` ON `offline_downloads` (`status`, `createdAt`)",
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `telemetry_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `mediaKey` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `weight` REAL NOT NULL,
                        `genresCsv` TEXT NOT NULL,
                        `queryText` TEXT,
                        `durationMs` INTEGER NOT NULL,
                        `hourOfDay` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_telemetry_events_createdAt` ON `telemetry_events` (`createdAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_telemetry_events_eventType_createdAt` ON `telemetry_events` (`eventType`, `createdAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_telemetry_events_mediaKey` ON `telemetry_events` (`mediaKey`)",
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `anime_detail_cache` ADD COLUMN `studio` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `anime_detail_cache` ADD COLUMN `trailerYoutubeId` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `anime_detail_cache` ADD COLUMN `trailerSite` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `anime_detail_cache` ADD COLUMN `streamingLinksJson` TEXT NOT NULL DEFAULT '[]'",
                )
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `content_reactions` (
                        `mediaId` TEXT NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `reaction` TEXT NOT NULL,
                        `genresJson` TEXT NOT NULL,
                        `language` TEXT NOT NULL,
                        `studioOrCast` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`mediaId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_content_reactions_reaction_updatedAt` ON `content_reactions` (`reaction`, `updatedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_content_reactions_updatedAt` ON `content_reactions` (`updatedAt`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mirror_health` (
                        `hostKey` TEXT NOT NULL,
                        `pfrScoreEwma` REAL NOT NULL,
                        `rebufferScoreEwma` REAL NOT NULL,
                        `rttScoreEwma` REAL NOT NULL,
                        `healthScore` REAL NOT NULL,
                        `sampleCount` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`hostKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mirror_health_updatedAt` ON `mirror_health` (`updatedAt`)",
                )
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `playback_history` ADD COLUMN `seasonNumber` INTEGER DEFAULT NULL",
                )
                db.execSQL(
                    "ALTER TABLE `playback_history` ADD COLUMN `episodeNumber` INTEGER DEFAULT NULL",
                )
                db.execSQL(
                    "ALTER TABLE `playback_history` ADD COLUMN `episodeId` TEXT DEFAULT NULL",
                )
                db.execSQL(
                    "ALTER TABLE `playback_history` ADD COLUMN `totalEpisodes` INTEGER DEFAULT NULL",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `network_response_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_network_response_cache_category_cachedAt` ON `network_response_cache` (`category`, `cachedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_network_response_cache_expiresAt` ON `network_response_cache` (`expiresAt`)",
                )
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `offline_downloads` ADD COLUMN `seriesTitle` TEXT DEFAULT NULL",
                )
                db.execSQL(
                    "ALTER TABLE `offline_downloads` ADD COLUMN `localPosterPath` TEXT DEFAULT NULL",
                )
                db.execSQL(
                    "ALTER TABLE `offline_downloads` ADD COLUMN `standaloneAudioUrl` TEXT DEFAULT NULL",
                )
                db.execSQL(
                    "ALTER TABLE `offline_downloads` ADD COLUMN `localAudioPath` TEXT DEFAULT NULL",
                )
                db.execSQL(
                    "ALTER TABLE `offline_downloads` ADD COLUMN `audioDownloadedBytes` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `offline_downloads` ADD COLUMN `audioTotalBytes` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `offline_downloads` ADD COLUMN `customHeadersJson` TEXT NOT NULL DEFAULT '{}'",
                )
            }
        }

        fun build(context: Context): OmniDatabase = Room.databaseBuilder(
            context.applicationContext,
            OmniDatabase::class.java,
            "omnistream.db",
        )
            .addMigrations(
                MIGRATION_1_2,
                MIGRATION_2_3,
                MIGRATION_3_4,
                MIGRATION_4_5,
                MIGRATION_5_6,
                MIGRATION_6_7,
                MIGRATION_7_8,
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
            )
            .build()
    }
}
