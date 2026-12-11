package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.TelemetryEventEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TelemetryEventDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: TelemetryEventEntity): Long

    @Query("SELECT * FROM telemetry_events WHERE createdAt >= :sinceEpochMs ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentEvents(sinceEpochMs: Long, limit: Int = 400): List<TelemetryEventEntity>

    @Query("SELECT * FROM telemetry_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecentEvents(limit: Int = 200): Flow<List<TelemetryEventEntity>>

    @Query("SELECT COUNT(*) FROM telemetry_events")
    suspend fun countAll(): Int

    @Query(
        """
        DELETE FROM telemetry_events
        WHERE id NOT IN (
            SELECT id FROM telemetry_events ORDER BY createdAt DESC LIMIT :keepLimit
        )
        """,
    )
    suspend fun pruneOlderThan(keepLimit: Int = 1000)

    @Query("DELETE FROM telemetry_events")
    suspend fun clearAll()
}
