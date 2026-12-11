package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Implicit on-device personalization signal stored locally for the 3-Stage Hybrid
 * Recommendation Engine. Never leaves the device.
 */
@Entity(
    tableName = "telemetry_events",
    indices = [
        Index(value = ["createdAt"]),
        Index(value = ["eventType", "createdAt"]),
        Index(value = ["mediaKey"]),
    ],
)
data class TelemetryEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val mediaKey: String,
    val eventType: String,
    val weight: Double,
    val genresCsv: String = "",
    val queryText: String? = null,
    val durationMs: Long = 0L,
    val hourOfDay: Int = 12,
    val createdAt: Long,
)
