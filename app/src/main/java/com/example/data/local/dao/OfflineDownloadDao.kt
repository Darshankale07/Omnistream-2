package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.OfflineDownloadEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OfflineDownloadDao {
    @Query("SELECT * FROM offline_downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<OfflineDownloadEntity>>

    @Query("SELECT * FROM offline_downloads WHERE mediaId = :mediaId ORDER BY season ASC, episode ASC, createdAt DESC")
    fun observeByMediaId(mediaId: String): Flow<List<OfflineDownloadEntity>>

    @Query("SELECT COALESCE(SUM(bytesDownloaded + audioDownloadedBytes), 0) FROM offline_downloads")
    fun observeTotalBytes(): Flow<Long>

    @Query("SELECT * FROM offline_downloads WHERE downloadId = :downloadId LIMIT 1")
    suspend fun getById(downloadId: String): OfflineDownloadEntity?

    @Query("SELECT * FROM offline_downloads WHERE streamUrl = :streamUrl LIMIT 1")
    suspend fun getByStreamUrl(streamUrl: String): OfflineDownloadEntity?

    @Query("SELECT * FROM offline_downloads WHERE streamUrl = :streamUrl LIMIT 1")
    fun getByStreamUrlSync(streamUrl: String): OfflineDownloadEntity?

    @Query("SELECT * FROM offline_downloads ORDER BY createdAt DESC")
    suspend fun getAll(): List<OfflineDownloadEntity>

    @Query("SELECT * FROM offline_downloads ORDER BY createdAt DESC")
    fun getAllSync(): List<OfflineDownloadEntity>

    @Query(
        """
        SELECT * FROM offline_downloads
        WHERE mediaId = :mediaId
          AND status = 'COMPLETED'
          AND ((:season IS NULL AND season IS NULL) OR season = :season)
          AND ((:episode IS NULL AND episode IS NULL) OR episode = :episode)
        ORDER BY createdAt DESC
        LIMIT 1
        """,
    )
    suspend fun getCompletedForMedia(
        mediaId: String,
        season: Int?,
        episode: Int?,
    ): OfflineDownloadEntity?

    @Query(
        """
        SELECT * FROM offline_downloads
        WHERE mediaId = :mediaId
          AND status = 'COMPLETED'
          AND episodeId = :episodeId
        ORDER BY createdAt DESC
        LIMIT 1
        """,
    )
    suspend fun getCompletedForAnimeEpisode(
        mediaId: String,
        episodeId: String,
    ): OfflineDownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: OfflineDownloadEntity)

    @Query(
        """
        UPDATE offline_downloads
        SET bytesDownloaded = :bytesDownloaded,
            totalBytes = CASE WHEN :totalBytes > 0 THEN :totalBytes ELSE totalBytes END,
            status = :status
        WHERE downloadId = :downloadId
        """,
    )
    suspend fun updateProgress(
        downloadId: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        status: String,
    )

    @Query(
        """
        UPDATE offline_downloads
        SET audioDownloadedBytes = :audioDownloadedBytes,
            audioTotalBytes = CASE WHEN :audioTotalBytes > 0 THEN :audioTotalBytes ELSE audioTotalBytes END
        WHERE downloadId = :downloadId
        """,
    )
    suspend fun updateAudioProgress(
        downloadId: String,
        audioDownloadedBytes: Long,
        audioTotalBytes: Long,
    )

    @Query("UPDATE offline_downloads SET localAudioPath = :localAudioPath WHERE downloadId = :downloadId")
    suspend fun updateLocalAudioPath(downloadId: String, localAudioPath: String?)

    @Query("UPDATE offline_downloads SET localPosterPath = :localPosterPath WHERE downloadId = :downloadId")
    suspend fun updateLocalPosterPath(downloadId: String, localPosterPath: String?)

    @Query("UPDATE offline_downloads SET status = :status WHERE downloadId = :downloadId")
    suspend fun updateStatus(downloadId: String, status: String)

    @Query("UPDATE offline_downloads SET localSubtitlePaths = :localSubtitlePaths WHERE downloadId = :downloadId")
    suspend fun updateLocalSubtitles(downloadId: String, localSubtitlePaths: String)

    @Query(
        """
        UPDATE offline_downloads
        SET streamUrl = :streamUrl,
            mimeType = :mimeType,
            refererHeader = :refererHeader,
            originHeader = :originHeader,
            userAgentHeader = :userAgentHeader,
            cookieHeader = :cookieHeader,
            customHeadersJson = :customHeadersJson,
            standaloneAudioUrl = :standaloneAudioUrl,
            localAudioPath = :localAudioPath,
            bytesDownloaded = :bytesDownloaded,
            totalBytes = :totalBytes,
            audioDownloadedBytes = :audioDownloadedBytes,
            audioTotalBytes = :audioTotalBytes,
            status = :status
        WHERE downloadId = :downloadId
        """,
    )
    suspend fun updateResolvedStream(
        downloadId: String,
        streamUrl: String,
        mimeType: String,
        refererHeader: String?,
        originHeader: String?,
        userAgentHeader: String?,
        cookieHeader: String?,
        customHeadersJson: String,
        standaloneAudioUrl: String?,
        localAudioPath: String?,
        bytesDownloaded: Long,
        totalBytes: Long,
        audioDownloadedBytes: Long,
        audioTotalBytes: Long,
        status: String,
    )

    @Query("DELETE FROM offline_downloads WHERE downloadId = :downloadId")
    suspend fun deleteById(downloadId: String)

    @Query("DELETE FROM offline_downloads")
    suspend fun deleteAll()
}
