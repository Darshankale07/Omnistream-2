package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Local EWMA health state for a streaming mirror / addon host.
 * All component scores are normalized to [0.0, 1.0] where 1.0 is healthiest.
 */
@Entity(
    tableName = "mirror_health",
    indices = [Index(value = ["updatedAt"])],
)
data class MirrorHealthEntity(
    @PrimaryKey val hostKey: String,
    val pfrScoreEwma: Double = 0.5,
    val rebufferScoreEwma: Double = 0.5,
    val rttScoreEwma: Double = 0.5,
    val healthScore: Double = 0.5,
    val sampleCount: Int = 0,
    val updatedAt: Long = 0L,
)
