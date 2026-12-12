package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.ContentReactionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ContentReactionDao {

    @Query("SELECT * FROM content_reactions ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ContentReactionEntity>>

    @Query("SELECT * FROM content_reactions WHERE mediaId = :mediaId LIMIT 1")
    fun observeByMediaId(mediaId: String): Flow<ContentReactionEntity?>

    @Query("SELECT * FROM content_reactions WHERE mediaId = :mediaId LIMIT 1")
    suspend fun getByMediaId(mediaId: String): ContentReactionEntity?

    @Query("SELECT * FROM content_reactions ORDER BY updatedAt DESC")
    suspend fun getAllSnapshot(): List<ContentReactionEntity>

    @Query("SELECT * FROM content_reactions WHERE reaction = 'LOVE' ORDER BY updatedAt DESC")
    fun observeLoved(): Flow<List<ContentReactionEntity>>

    @Query("SELECT * FROM content_reactions WHERE reaction = 'LOVE' ORDER BY updatedAt DESC")
    suspend fun getLovedSnapshot(): List<ContentReactionEntity>

    @Query("SELECT mediaId FROM content_reactions WHERE reaction = 'NOT_FOR_ME'")
    fun observeNotForMeIds(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ContentReactionEntity)

    @Query("DELETE FROM content_reactions WHERE mediaId = :mediaId")
    suspend fun deleteByMediaId(mediaId: String)

    @Query("DELETE FROM content_reactions")
    suspend fun clearAll()
}
