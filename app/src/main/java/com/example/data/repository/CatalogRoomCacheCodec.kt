package com.example.data.repository

import com.example.data.local.dao.NetworkResponseCacheDao
import com.example.data.local.entity.NetworkResponseCacheEntity
import com.example.domain.model.CastMember
import com.example.domain.model.MediaDetails
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvSeasonSummary
import org.json.JSONArray
import org.json.JSONObject

/**
 * R8-safe JSON codec for storing and restoring catalog network responses
 * (media lists, episode lists, and full MediaDetails) inside Room's `network_response_cache`.
 */
internal object CatalogRoomCacheCodec {
    const val DEFAULT_LIST_TTL_MS: Long = 6L * 60L * 60L * 1000L
    const val DEFAULT_DETAIL_TTL_MS: Long = 12L * 60L * 60L * 1000L

    suspend fun saveMediaList(
        dao: NetworkResponseCacheDao?,
        cacheKey: String,
        category: String,
        items: List<MediaItem>,
        ttlMs: Long = DEFAULT_LIST_TTL_MS,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (dao == null || items.isEmpty()) return
        val arr = JSONArray()
        items.forEach { arr.put(encodeMediaItem(it)) }
        dao.upsert(
            NetworkResponseCacheEntity(
                cacheKey = cacheKey,
                category = category,
                payloadJson = arr.toString(),
                cachedAt = nowMs,
                expiresAt = nowMs + ttlMs,
            ),
        )
    }

    suspend fun readMediaList(
        dao: NetworkResponseCacheDao?,
        cacheKey: String,
        allowStale: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): List<MediaItem>? {
        val entity = dao?.getByKey(cacheKey) ?: return null
        if (!allowStale && entity.expiresAt <= nowMs) return null
        return runCatching {
            val arr = JSONArray(entity.payloadJson)
            buildList {
                for (i in 0 until arr.length()) {
                    decodeMediaItem(arr.optJSONObject(i))?.let { add(it) }
                }
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    suspend fun saveEpisodes(
        dao: NetworkResponseCacheDao?,
        cacheKey: String,
        episodes: List<TvEpisode>,
        ttlMs: Long = DEFAULT_DETAIL_TTL_MS,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (dao == null || episodes.isEmpty()) return
        val arr = JSONArray()
        episodes.forEach { arr.put(encodeEpisode(it)) }
        dao.upsert(
            NetworkResponseCacheEntity(
                cacheKey = cacheKey,
                category = "SEASON_EPISODES",
                payloadJson = arr.toString(),
                cachedAt = nowMs,
                expiresAt = nowMs + ttlMs,
            ),
        )
    }

    suspend fun readEpisodes(
        dao: NetworkResponseCacheDao?,
        cacheKey: String,
        allowStale: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): List<TvEpisode>? {
        val entity = dao?.getByKey(cacheKey) ?: return null
        if (!allowStale && entity.expiresAt <= nowMs) return null
        return runCatching {
            val arr = JSONArray(entity.payloadJson)
            buildList {
                for (i in 0 until arr.length()) {
                    decodeEpisode(arr.optJSONObject(i))?.let { add(it) }
                }
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    suspend fun saveDetails(
        dao: NetworkResponseCacheDao?,
        cacheKey: String,
        details: MediaDetails,
        ttlMs: Long = DEFAULT_DETAIL_TTL_MS,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (dao == null) return
        val json = JSONObject().apply {
            put("item", encodeMediaItem(details.item))
            put("genres", JSONArray(details.genres))
            put("cast", JSONArray().apply {
                details.cast.forEach { c ->
                    put(
                        JSONObject().apply {
                            put("id", c.id)
                            put("name", c.name)
                            put("character", c.character)
                            putOpt("profileUrl", c.profileUrl)
                        },
                    )
                }
            })
            put("similar", JSONArray().apply {
                details.similar.forEach { put(encodeMediaItem(it)) }
            })
            put("seasons", JSONArray().apply {
                details.seasons.forEach { s ->
                    put(
                        JSONObject().apply {
                            put("seasonNumber", s.seasonNumber)
                            put("name", s.name)
                            put("episodeCount", s.episodeCount)
                            putOpt("airDate", s.airDate)
                            putOpt("posterUrl", s.posterUrl)
                            put("overview", s.overview)
                        },
                    )
                }
            })
            put("initialSeasonEpisodes", JSONArray().apply {
                details.initialSeasonEpisodes.forEach { put(encodeEpisode(it)) }
            })
            putOpt("numberOfSeasons", details.numberOfSeasons)
            putOpt("numberOfEpisodes", details.numberOfEpisodes)
            put("isTvMazeFallback", details.isTvMazeFallback)
            putOpt("imdbId", details.imdbId)
            putOpt("channelCountry", details.channelCountry)
            putOpt("channelCategory", details.channelCategory)
            putOpt("trailerYoutubeId", details.trailerYoutubeId)
            putOpt("logoUrl", details.logoUrl)
            putOpt("ageRating", details.ageRating)
        }
        dao.upsert(
            NetworkResponseCacheEntity(
                cacheKey = cacheKey,
                category = "DETAILS",
                payloadJson = json.toString(),
                cachedAt = nowMs,
                expiresAt = nowMs + ttlMs,
            ),
        )
    }

    suspend fun readDetails(
        dao: NetworkResponseCacheDao?,
        cacheKey: String,
        allowStale: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): MediaDetails? {
        val entity = dao?.getByKey(cacheKey) ?: return null
        if (!allowStale && entity.expiresAt <= nowMs) return null
        return runCatching {
            val obj = JSONObject(entity.payloadJson)
            val item = decodeMediaItem(obj.optJSONObject("item")) ?: return null
            val genresArr = obj.optJSONArray("genres")
            val genres = buildList {
                if (genresArr != null) {
                    for (i in 0 until genresArr.length()) {
                        genresArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }
            val castArr = obj.optJSONArray("cast")
            val cast = buildList {
                if (castArr != null) {
                    for (i in 0 until castArr.length()) {
                        val c = castArr.optJSONObject(i) ?: continue
                        val name = c.optString("name").takeIf { it.isNotBlank() } ?: continue
                        add(
                            CastMember(
                                id = c.optString("id"),
                                name = name,
                                character = c.optString("character"),
                                profileUrl = c.optStringOrNull("profileUrl"),
                            ),
                        )
                    }
                }
            }
            val similarArr = obj.optJSONArray("similar")
            val similar = buildList {
                if (similarArr != null) {
                    for (i in 0 until similarArr.length()) {
                        decodeMediaItem(similarArr.optJSONObject(i))?.let { add(it) }
                    }
                }
            }
            val seasonsArr = obj.optJSONArray("seasons")
            val seasons = buildList {
                if (seasonsArr != null) {
                    for (i in 0 until seasonsArr.length()) {
                        val s = seasonsArr.optJSONObject(i) ?: continue
                        add(
                            TvSeasonSummary(
                                seasonNumber = s.optInt("seasonNumber", 1),
                                name = s.optString("name").ifBlank { "Season ${s.optInt("seasonNumber", 1)}" },
                                episodeCount = s.optInt("episodeCount", 0),
                                airDate = s.optStringOrNull("airDate"),
                                posterUrl = s.optStringOrNull("posterUrl"),
                                overview = s.optString("overview"),
                            ),
                        )
                    }
                }
            }
            val epsArr = obj.optJSONArray("initialSeasonEpisodes")
            val initialEpisodes = buildList {
                if (epsArr != null) {
                    for (i in 0 until epsArr.length()) {
                        decodeEpisode(epsArr.optJSONObject(i))?.let { add(it) }
                    }
                }
            }
            MediaDetails(
                item = item,
                genres = genres,
                cast = cast,
                similar = similar,
                seasons = seasons,
                initialSeasonEpisodes = initialEpisodes,
                numberOfSeasons = obj.optIntOrNull("numberOfSeasons"),
                numberOfEpisodes = obj.optIntOrNull("numberOfEpisodes"),
                isTvMazeFallback = obj.optBoolean("isTvMazeFallback", false),
                imdbId = obj.optStringOrNull("imdbId"),
                channelCountry = obj.optStringOrNull("channelCountry"),
                channelCategory = obj.optStringOrNull("channelCategory"),
                trailerYoutubeId = obj.optStringOrNull("trailerYoutubeId"),
                logoUrl = obj.optStringOrNull("logoUrl"),
                ageRating = obj.optStringOrNull("ageRating"),
            )
        }.getOrNull()
    }

    private fun encodeMediaItem(item: MediaItem): JSONObject = JSONObject().apply {
        put("exactId", item.exactId)
        put("source", item.source.name)
        put("title", item.title)
        put("subtitle", item.subtitle)
        put("overview", item.overview)
        putOpt("posterUrl", item.posterUrl)
        putOpt("backdropUrl", item.backdropUrl)
        putOpt("year", item.year)
        putOpt("rating", item.rating)
        putOpt("durationSeconds", item.durationSeconds)
        putOpt("originalLanguage", item.originalLanguage)
        put("genreIds", JSONArray(item.genreIds))
    }

    private fun decodeMediaItem(obj: JSONObject?): MediaItem? {
        if (obj == null) return null
        val exactId = obj.optString("exactId").takeIf { it.isNotBlank() } ?: return null
        val source = MediaSource.fromNameOrNull(obj.optString("source")) ?: return null
        val gArr = obj.optJSONArray("genreIds")
        val genreIds = buildList {
            if (gArr != null) {
                for (i in 0 until gArr.length()) {
                    add(gArr.optInt(i))
                }
            }
        }
        return MediaItem(
            exactId = exactId,
            source = source,
            title = obj.optString("title").ifBlank { "Untitled" },
            subtitle = obj.optString("subtitle"),
            overview = obj.optString("overview"),
            posterUrl = obj.optStringOrNull("posterUrl"),
            backdropUrl = obj.optStringOrNull("backdropUrl"),
            year = obj.optStringOrNull("year"),
            rating = obj.optDoubleOrNull("rating"),
            durationSeconds = obj.optLongOrNull("durationSeconds"),
            originalLanguage = obj.optStringOrNull("originalLanguage"),
            genreIds = genreIds,
        )
    }

    private fun encodeEpisode(ep: TvEpisode): JSONObject = JSONObject().apply {
        put("seasonNumber", ep.seasonNumber)
        put("episodeNumber", ep.episodeNumber)
        put("title", ep.title)
        put("overview", ep.overview)
        putOpt("stillUrl", ep.stillUrl)
        putOpt("runtimeMinutes", ep.runtimeMinutes)
        putOpt("airDate", ep.airDate)
        putOpt("rating", ep.rating)
        putOpt("imdbRating", ep.imdbRating)
    }

    private fun decodeEpisode(obj: JSONObject?): TvEpisode? {
        if (obj == null) return null
        val epNum = obj.optInt("episodeNumber", 0).takeIf { it > 0 } ?: return null
        return TvEpisode(
            seasonNumber = obj.optInt("seasonNumber", 1).coerceAtLeast(1),
            episodeNumber = epNum,
            title = obj.optString("title").ifBlank { "Episode $epNum" },
            overview = obj.optString("overview"),
            stillUrl = obj.optStringOrNull("stillUrl"),
            runtimeMinutes = obj.optIntOrNull("runtimeMinutes"),
            airDate = obj.optStringOrNull("airDate"),
            rating = obj.optDoubleOrNull("rating"),
            imdbRating = obj.optDoubleOrNull("imdbRating"),
        )
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null

    private fun JSONObject.optIntOrNull(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key) else null

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key) else null

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null
}
