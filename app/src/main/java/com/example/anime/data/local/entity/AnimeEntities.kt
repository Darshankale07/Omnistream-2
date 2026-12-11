package com.example.anime.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeStatus
import com.example.anime.domain.model.AnimeStreamingLink
import com.example.core.UrlSecurity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Long-TTL Room cache for AniList discovery feeds (Trending, Top Rated, Currently Airing).
 */
@Entity(
    tableName = "anime_feed_cache",
    primaryKeys = ["section", "anilistId"],
    indices = [Index(value = ["section", "sortOrder"])],
)
data class AnimeFeedCacheEntity(
    val section: String,
    val anilistId: Int,
    val title: String,
    val nativeTitle: String?,
    val coverImageUrl: String?,
    val bannerImageUrl: String?,
    val synopsis: String,
    val genresCsv: String,
    val tagsCsv: String,
    val averageScore: Int?,
    val episodeCount: Int?,
    val status: String?,
    val seasonYear: Int?,
    val format: String?,
    val sortOrder: Int,
    val cachedAt: Long,
    val expiresAt: Long,
) {
    fun toDomain(): AnimeItem = AnimeItem(
        anilistId = anilistId,
        title = title,
        nativeTitle = nativeTitle,
        coverImageUrl = coverImageUrl,
        bannerImageUrl = bannerImageUrl,
        synopsis = synopsis,
        genres = genresCsv.split('|').filter { it.isNotBlank() },
        tags = tagsCsv.split('|').filter { it.isNotBlank() },
        averageScore = averageScore,
        episodeCount = episodeCount,
        status = AnimeStatus.fromApiOrNull(status),
        seasonYear = seasonYear,
        format = format,
    )
}

/**
 * Long-TTL Room cache for individual AniList anime detail records.
 */
@Entity(tableName = "anime_detail_cache")
data class AnimeDetailCacheEntity(
    @PrimaryKey val anilistId: Int,
    val title: String,
    val nativeTitle: String?,
    val coverImageUrl: String?,
    val bannerImageUrl: String?,
    val synopsis: String,
    val genresCsv: String,
    val tagsCsv: String,
    val averageScore: Int?,
    val episodeCount: Int?,
    val status: String?,
    val seasonYear: Int?,
    val format: String?,
    val cachedAt: Long,
    val expiresAt: Long,
    val studio: String? = null,
    val trailerYoutubeId: String? = null,
    val trailerSite: String? = null,
    val streamingLinksJson: String = "[]",
) {
    fun toDomain(): AnimeItem = AnimeItem(
        anilistId = anilistId,
        title = title,
        nativeTitle = nativeTitle,
        coverImageUrl = coverImageUrl,
        bannerImageUrl = bannerImageUrl,
        synopsis = synopsis,
        genres = genresCsv.split('|').filter { it.isNotBlank() },
        tags = tagsCsv.split('|').filter { it.isNotBlank() },
        averageScore = averageScore,
        episodeCount = episodeCount,
        status = AnimeStatus.fromApiOrNull(status),
        seasonYear = seasonYear,
        format = format,
        studio = studio?.takeIf { it.isNotBlank() },
        trailerYoutubeId = trailerYoutubeId?.takeIf { it.isNotBlank() },
        trailerSite = trailerSite?.takeIf { it.isNotBlank() },
        streamingLinks = decodeStreamingLinks(streamingLinksJson),
    )

    companion object {
        fun encodeStreamingLinks(links: List<AnimeStreamingLink>): String {
            val array = JSONArray()
            links.forEach { link ->
                val safeUrl = UrlSecurity.sanitizeAnimeStreamingUrlOrNull(link.url) ?: return@forEach
                val site = link.site.trim()
                if (site.isNotEmpty()) {
                    array.put(
                        JSONObject().apply {
                            put("site", site)
                            put("url", safeUrl)
                        },
                    )
                }
            }
            return array.toString()
        }

        fun decodeStreamingLinks(rawJson: String?): List<AnimeStreamingLink> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return try {
                val array = JSONArray(rawJson)
                buildList {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val site = obj.optString("site").trim()
                        val safeUrl = UrlSecurity.sanitizeAnimeStreamingUrlOrNull(obj.optString("url"))
                        if (site.isNotEmpty() && safeUrl != null) {
                            add(AnimeStreamingLink(site = site, url = safeUrl))
                        }
                    }
                }.distinctBy { it.url }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

/**
 * Short-TTL Room cache for resolved HLS stream payloads keyed by anilistId + episodeId + audioTrack,
 * including explicit per-stream HTTP headers (Referer, Origin, User-Agent) and external subtitles JSON.
 */
@Entity(
    tableName = "anime_stream_cache",
    indices = [Index(value = ["expiresAt"])],
)
data class AnimeStreamCacheEntity(
    @PrimaryKey val cacheKey: String,
    val anilistId: Int,
    val episodeNumber: Int = 1,
    val episodeId: String,
    val audioTrack: String,
    val providerId: String,
    val primaryUrl: String,
    val refererHeader: String? = null,
    val originHeader: String? = null,
    val userAgentHeader: String? = null,
    val cookieHeader: String? = null,
    val subtitlesJson: String = "[]",
    val payloadJson: String,
    val cachedAt: Long,
    val expiresAt: Long,
) {
    companion object {
        fun buildKey(anilistId: Int, episodeId: String, audioTrack: AnimeAudioTrack): String =
            "$anilistId::${episodeId.trim()}::${audioTrack.name}"
    }
}

/**
 * User's personal Anime Collection (Watching, Completed, Plan to Watch, Dropped) + last watched episode.
 */
@Entity(
    tableName = "anime_collection",
    indices = [Index(value = ["status", "updatedAt"])],
)
data class AnimeCollectionEntity(
    @PrimaryKey val anilistId: Int,
    val title: String,
    val coverImageUrl: String?,
    val bannerImageUrl: String?,
    val totalEpisodes: Int?,
    val status: String,
    val lastWatchedEpisodeNumber: Int,
    val lastWatchedEpisodeId: String?,
    val lastPositionMs: Long,
    val updatedAt: Long,
) {
    fun toDomain(): AnimeCollectionEntry = AnimeCollectionEntry(
        anilistId = anilistId,
        title = title,
        coverImageUrl = coverImageUrl,
        bannerImageUrl = bannerImageUrl,
        totalEpisodes = totalEpisodes,
        status = AnimeCollectionStatus.fromNameOrNull(status) ?: AnimeCollectionStatus.PLAN_TO_WATCH,
        lastWatchedEpisodeNumber = lastWatchedEpisodeNumber,
        lastWatchedEpisodeId = lastWatchedEpisodeId,
        lastPositionMs = lastPositionMs,
        updatedAt = updatedAt,
    )
}
