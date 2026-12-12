package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Explicit 3-tier content reaction saved locally on device.
 */
enum class ContentReactionType {
    LOVE,
    LIKE,
    NOT_FOR_ME,
    ;

    companion object {
        fun fromNameOrNull(raw: String?): ContentReactionType? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Entity(
    tableName = "content_reactions",
    indices = [
        Index(value = ["reaction", "updatedAt"]),
        Index(value = ["updatedAt"]),
    ],
)
data class ContentReactionEntity(
    @PrimaryKey val mediaId: String,
    val mediaType: String,
    val title: String,
    val reaction: String,
    val genresJson: String = "[]",
    val language: String = "",
    val studioOrCast: String = "",
    val updatedAt: Long,
) {
    val reactionType: ContentReactionType
        get() = ContentReactionType.fromNameOrNull(reaction) ?: ContentReactionType.LIKE
}
