package com.example.anime.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.anime.data.local.entity.AnimeCollectionEntity
import com.example.anime.data.local.entity.AnimeDetailCacheEntity
import com.example.anime.data.local.entity.AnimeFeedCacheEntity
import com.example.anime.data.local.entity.AnimeStreamCacheEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AnimeMetadataCacheDao {
    @Query("SELECT * FROM anime_feed_cache WHERE section = :section ORDER BY sortOrder ASC")
    fun observeFeedSection(section: String): Flow<List<AnimeFeedCacheEntity>>

    @Query("SELECT * FROM anime_feed_cache WHERE section = :section ORDER BY sortOrder ASC")
    suspend fun getFeedSection(section: String): List<AnimeFeedCacheEntity>

    @Query("DELETE FROM anime_feed_cache WHERE section = :section")
    suspend fun deleteFeedSection(section: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFeedItems(items: List<AnimeFeedCacheEntity>)

    @Transaction
    suspend fun replaceFeedSection(section: String, items: List<AnimeFeedCacheEntity>) {
        deleteFeedSection(section)
        if (items.isNotEmpty()) {
            insertFeedItems(items)
        }
    }

    @Query("SELECT * FROM anime_detail_cache WHERE anilistId = :anilistId LIMIT 1")
    suspend fun getDetail(anilistId: Int): AnimeDetailCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDetail(entity: AnimeDetailCacheEntity)

    @Query("DELETE FROM anime_feed_cache WHERE expiresAt < :nowMs")
    suspend fun pruneExpiredFeeds(nowMs: Long)

    @Query("DELETE FROM anime_detail_cache WHERE expiresAt < :nowMs")
    suspend fun pruneExpiredDetails(nowMs: Long)

    @Query("DELETE FROM anime_feed_cache")
    suspend fun clearAllFeeds()

    @Query("DELETE FROM anime_detail_cache")
    suspend fun clearAllDetails()
}

@Dao
interface AnimeStreamCacheDao {
    @Query("SELECT * FROM anime_stream_cache WHERE cacheKey = :cacheKey AND expiresAt > :nowMs LIMIT 1")
    suspend fun getValidStream(cacheKey: String, nowMs: Long): AnimeStreamCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStream(entity: AnimeStreamCacheEntity)

    @Query("DELETE FROM anime_stream_cache WHERE cacheKey = :cacheKey")
    suspend fun deleteByKey(cacheKey: String)

    @Query("DELETE FROM anime_stream_cache WHERE expiresAt <= :nowMs")
    suspend fun pruneExpired(nowMs: Long)

    @Query("DELETE FROM anime_stream_cache")
    suspend fun clearAll()
}

@Dao
interface AnimeCollectionDao {
    @Query("SELECT * FROM anime_collection ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<AnimeCollectionEntity>>

    @Query("SELECT * FROM anime_collection WHERE status = :status ORDER BY updatedAt DESC")
    fun observeByStatus(status: String): Flow<List<AnimeCollectionEntity>>

    @Query("SELECT * FROM anime_collection WHERE anilistId = :anilistId LIMIT 1")
    fun observeEntry(anilistId: Int): Flow<AnimeCollectionEntity?>

    @Query("SELECT * FROM anime_collection WHERE anilistId = :anilistId LIMIT 1")
    suspend fun getEntry(anilistId: Int): AnimeCollectionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AnimeCollectionEntity)

    @Query(
        """
        UPDATE anime_collection
        SET lastWatchedEpisodeNumber = :episodeNumber,
            lastWatchedEpisodeId = :episodeId,
            lastPositionMs = :positionMs,
            updatedAt = :updatedAt
        WHERE anilistId = :anilistId
        """,
    )
    suspend fun updateProgress(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        positionMs: Long,
        updatedAt: Long,
    )

    @Query("DELETE FROM anime_collection WHERE anilistId = :anilistId")
    suspend fun delete(anilistId: Int)

    @Query("DELETE FROM anime_collection")
    suspend fun clearAll()
}
