package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.MirrorHealthEntity

@Dao
interface MirrorHealthDao {

    @Query("SELECT * FROM mirror_health")
    suspend fun getAll(): List<MirrorHealthEntity>

    @Query("SELECT * FROM mirror_health WHERE hostKey = :hostKey LIMIT 1")
    suspend fun getByHostKey(hostKey: String): MirrorHealthEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MirrorHealthEntity)

    @Query("DELETE FROM mirror_health")
    suspend fun clearAll()
}
