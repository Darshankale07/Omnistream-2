package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.data.local.entity.AiringScheduleCacheEntity
import com.example.data.local.entity.CachedCatalogEntity
import com.example.data.local.entity.EpisodeProgressEntity
import com.example.data.local.entity.ImdbChartCacheEntity
import com.example.data.local.entity.MediaCollectionEntity
import com.example.data.local.entity.MediaRatingsCacheEntity
import com.example.data.local.entity.MediaStreamCacheEntity
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.local.entity.WatchAvailabilityCacheEntity
import com.example.data.local.entity.WatchlistEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CatalogCacheDao {
    @Query("SELECT * FROM cached_catalog WHERE section = :section ORDER BY sortOrder ASC")
    fun observeSection(section: String): Flow<List<CachedCatalogEntity>>

    @Query("SELECT * FROM cached_catalog WHERE section = :section ORDER BY sortOrder ASC")
    suspend fun getSection(section: String): List<CachedCatalogEntity>

    @Query("SELECT * FROM cached_catalog WHERE mediaKey = :mediaKey LIMIT 1")
    suspend fun findByMediaKey(mediaKey: String): CachedCatalogEntity?

    @Query("DELETE FROM cached_catalog WHERE section = :section")
    suspend fun deleteSection(section: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<CachedCatalogEntity>)

    @Transaction
    suspend fun replaceSection(section: String, items: List<CachedCatalogEntity>) {
        deleteSection(section)
        if (items.isNotEmpty()) {
            insertAll(items)
        }
    }

    @Query("DELETE FROM cached_catalog")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM cached_catalog")
    fun observeCount(): Flow<Int>
}

@Dao
interface WatchlistDao {
    @Query("SELECT * FROM watchlist ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<WatchlistEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM watchlist WHERE mediaKey = :mediaKey)")
    fun observeIsSaved(mediaKey: String): Flow<Boolean>

    @Query("SELECT * FROM watchlist ORDER BY addedAt DESC")
    suspend fun getAllSnapshot(): List<WatchlistEntity>

    @Query("SELECT * FROM watchlist WHERE mediaKey = :mediaKey LIMIT 1")
    suspend fun getByMediaKey(mediaKey: String): WatchlistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WatchlistEntity)

    @Query("DELETE FROM watchlist WHERE mediaKey = :mediaKey")
    suspend fun delete(mediaKey: String)

    @Query("SELECT COUNT(*) FROM watchlist")
    fun observeCount(): Flow<Int>
}

@Dao
interface PlaybackHistoryDao {
    @Query(
        """
        SELECT * FROM playback_history
        WHERE isLive = 0 AND completed = 0 AND (positionMs >= 10000 OR episodeNumber IS NOT NULL)
        ORDER BY lastWatchedAt DESC
        """,
    )
    fun observeContinueWatching(): Flow<List<PlaybackHistoryEntity>>

    @Query(
        """
        SELECT * FROM playback_history
        WHERE source = :source AND isLive = 0 AND completed = 0 AND (positionMs >= 10000 OR episodeNumber IS NOT NULL)
        ORDER BY lastWatchedAt DESC
        """,
    )
    fun observeContinueWatchingBySource(source: String): Flow<List<PlaybackHistoryEntity>>

    @Query("SELECT * FROM playback_history ORDER BY lastWatchedAt DESC")
    fun observeHistory(): Flow<List<PlaybackHistoryEntity>>

    @Query("SELECT * FROM playback_history ORDER BY lastWatchedAt DESC")
    suspend fun getAllSnapshot(): List<PlaybackHistoryEntity>

    @Query("SELECT * FROM playback_history WHERE mediaKey = :mediaKey LIMIT 1")
    suspend fun getByMediaKey(mediaKey: String): PlaybackHistoryEntity?

    @Query("SELECT * FROM playback_history WHERE mediaKey = :mediaKey LIMIT 1")
    fun observeEntry(mediaKey: String): Flow<PlaybackHistoryEntity?>

    @Query("SELECT positionMs FROM playback_history WHERE mediaKey = :mediaKey LIMIT 1")
    fun observeResumePosition(mediaKey: String): Flow<Long?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PlaybackHistoryEntity)

    @Query("DELETE FROM playback_history WHERE mediaKey = :mediaKey")
    suspend fun delete(mediaKey: String)

    @Query("DELETE FROM playback_history")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM playback_history")
    fun observeCount(): Flow<Int>
}

@Dao
interface MediaCollectionDao {
    @Query("SELECT * FROM media_collection ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MediaCollectionEntity>>

    @Query("SELECT * FROM media_collection WHERE mediaType = :mediaType ORDER BY updatedAt DESC")
    fun observeByCategory(mediaType: String): Flow<List<MediaCollectionEntity>>

    @Query("SELECT * FROM media_collection WHERE status = :status ORDER BY updatedAt DESC")
    fun observeByStatus(status: String): Flow<List<MediaCollectionEntity>>

    @Query(
        """
        SELECT * FROM media_collection
        WHERE status = 'WATCHING' AND (lastPositionMs > 0 OR mediaType = 'SERIES')
        ORDER BY updatedAt DESC
        LIMIT :limit
        """,
    )
    fun observeContinueWatching(limit: Int = 20): Flow<List<MediaCollectionEntity>>

    @Query("SELECT * FROM media_collection WHERE mediaKey = :mediaKey LIMIT 1")
    fun observeEntry(mediaKey: String): Flow<MediaCollectionEntity?>

    @Query("SELECT * FROM media_collection WHERE mediaKey = :mediaKey LIMIT 1")
    suspend fun getEntry(mediaKey: String): MediaCollectionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MediaCollectionEntity)

    @Query("DELETE FROM media_collection WHERE mediaKey = :mediaKey")
    suspend fun delete(mediaKey: String)

    @Query("SELECT COUNT(*) FROM media_collection")
    fun observeCount(): Flow<Int>
}

@Dao
interface EpisodeProgressDao {
    @Query(
        """
        SELECT * FROM episode_progress
        WHERE mediaKey = :mediaKey
        ORDER BY seasonNumber ASC, episodeNumber ASC
        """,
    )
    fun observeForShow(mediaKey: String): Flow<List<EpisodeProgressEntity>>

    @Query(
        """
        SELECT * FROM episode_progress
        WHERE mediaKey = :mediaKey AND seasonNumber = :seasonNumber
        ORDER BY episodeNumber ASC
        """,
    )
    fun observeForSeason(mediaKey: String, seasonNumber: Int): Flow<List<EpisodeProgressEntity>>

    @Query("SELECT * FROM episode_progress ORDER BY updatedAt DESC")
    suspend fun getAllSnapshot(): List<EpisodeProgressEntity>

    @Query("SELECT * FROM episode_progress WHERE episodeKey = :episodeKey LIMIT 1")
    suspend fun getEpisode(episodeKey: String): EpisodeProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: EpisodeProgressEntity)

    @Query("DELETE FROM episode_progress WHERE mediaKey = :mediaKey")
    suspend fun deleteForShow(mediaKey: String)

    @Query("DELETE FROM episode_progress")
    suspend fun clearAll()
}

@Dao
interface MediaStreamCacheDao {
    @Query("SELECT * FROM media_stream_cache WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun getByKey(cacheKey: String): MediaStreamCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MediaStreamCacheEntity)

    @Query("DELETE FROM media_stream_cache WHERE cacheKey = :cacheKey")
    suspend fun deleteByKey(cacheKey: String)

    @Query("DELETE FROM media_stream_cache WHERE expiresAt <= :nowMs")
    suspend fun deleteExpired(nowMs: Long)

    @Query("DELETE FROM media_stream_cache")
    suspend fun clearAll()
}

@Dao
interface MediaRatingsCacheDao {
    @Query("SELECT * FROM media_ratings_cache WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun getByKey(cacheKey: String): MediaRatingsCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MediaRatingsCacheEntity)

    @Query("DELETE FROM media_ratings_cache WHERE expiresAt <= :nowMs")
    suspend fun deleteExpired(nowMs: Long)

    @Query("DELETE FROM media_ratings_cache")
    suspend fun clearAll()
}

@Dao
interface WatchAvailabilityCacheDao {
    @Query("SELECT * FROM watch_availability_cache WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun getByKey(cacheKey: String): WatchAvailabilityCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WatchAvailabilityCacheEntity)

    @Query("DELETE FROM watch_availability_cache WHERE expiresAt <= :nowMs")
    suspend fun deleteExpired(nowMs: Long)

    @Query("DELETE FROM watch_availability_cache")
    suspend fun clearAll()
}

@Dao
interface ImdbChartCacheDao {
    @Query("SELECT * FROM imdb_charts_cache WHERE chartKey = :chartKey LIMIT 1")
    suspend fun getByKey(chartKey: String): ImdbChartCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ImdbChartCacheEntity)

    @Query("DELETE FROM imdb_charts_cache")
    suspend fun clearAll()
}

@Dao
interface AiringScheduleCacheDao {
    @Query("SELECT * FROM airing_schedule_cache WHERE scheduleKey = :scheduleKey LIMIT 1")
    suspend fun getByKey(scheduleKey: String): AiringScheduleCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AiringScheduleCacheEntity)

    @Query("DELETE FROM airing_schedule_cache")
    suspend fun clearAll()
}
