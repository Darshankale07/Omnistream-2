package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.NetworkResponseCacheEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface NetworkResponseCacheDao {
    @Query("SELECT * FROM network_response_cache WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun getByKey(cacheKey: String): NetworkResponseCacheEntity?

    @Query("SELECT * FROM network_response_cache WHERE cacheKey = :cacheKey LIMIT 1")
    fun observeByKey(cacheKey: String): Flow<NetworkResponseCacheEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: NetworkResponseCacheEntity)

    @Query("DELETE FROM network_response_cache WHERE category = :category")
    suspend fun deleteByCategory(category: String)

    @Query("DELETE FROM network_response_cache WHERE expiresAt <= :nowMs")
    suspend fun deleteExpired(nowMs: Long)

    @Query("DELETE FROM network_response_cache")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM network_response_cache")
    suspend fun countAll(): Int
}
