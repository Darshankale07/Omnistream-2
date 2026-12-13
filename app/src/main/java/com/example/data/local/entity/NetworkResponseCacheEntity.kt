package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "network_response_cache",
    indices = [
        Index(value = ["category", "cachedAt"]),
        Index(value = ["expiresAt"]),
    ],
)
data class NetworkResponseCacheEntity(
    @PrimaryKey val cacheKey: String,
    val category: String,
    val payloadJson: String,
    val cachedAt: Long,
    val expiresAt: Long,
)
