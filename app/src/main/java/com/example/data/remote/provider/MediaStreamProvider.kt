package com.example.data.remote.provider

import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class MediaStreamSourceDto(
    val url: String? = null,
    val file: String? = null,
    val quality: String? = null,
    val isM3U8: Boolean? = null,
    val type: String? = null,
)

data class MediaStreamSubtitleDto(
    val url: String? = null,
    val file: String? = null,
    val lang: String? = null,
    val language: String? = null,
    val label: String? = null,
)

data class MediaStreamVariantDto(
    val id: String? = null,
    val label: String? = null,
    val lang: String? = null,
    val language: String? = null,
    val url: String? = null,
    val streamUrl: String? = null,
    val isM3U8: Boolean? = null,
    val headers: Map<String, String>? = null,
)

data class MediaStreamResponseDto(
    @Json(name = "tmdbId") val tmdbId: Long? = null,
    @Json(name = "imdbId") val imdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val title: String? = null,
    val url: String? = null,
    val streamUrl: String? = null,
    val headers: Map<String, String>? = null,
    val sources: List<MediaStreamSourceDto>? = null,
    val variants: List<MediaStreamVariantDto>? = null,
    val audioTracks: List<MediaStreamVariantDto>? = null,
    val dubs: List<MediaStreamVariantDto>? = null,
    val subtitles: List<MediaStreamSubtitleDto>? = null,
    val tracks: List<MediaStreamSubtitleDto>? = null,
)

/**
 * Adapter interface for resolving in-app Movie and TV Series HLS streams strictly by exact TMDB ID.
 * Never performs fuzzy title search or silent fallback to unrelated titles.
 */
interface MediaStreamProvider {
    val providerId: String

    suspend fun isConfigured(): Boolean

    suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult

    suspend fun resolveEpisodeStream(
        tmdbId: Long,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult

    suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
        if (query.source.isEpisodic) {
            val ep = query.episodeNumber ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
            val parsed = if (query.seasonNumber == null && !query.episodeId.isNullOrBlank()) {
                StreamQuery.parseSeasonAndEpisodeFromId(query.episodeId, fallbackEpisode = ep)
            } else {
                (query.seasonNumber ?: 1).coerceAtLeast(1) to ep
            }
            if (parsed.second <= 0) {
                return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
            }
            return resolveEpisodeByExactId(
                exactId = query.exactId,
                source = query.source,
                seasonNumber = parsed.first,
                episodeNumber = parsed.second,
            )
        }
        return resolveMovieByExactId(
            exactId = query.exactId,
            source = query.source,
        )
    }

    suspend fun resolveMovieByExactId(
        exactId: String,
        source: MediaSource = MediaSource.TMDB_MOVIE,
    ): PlaybackResolutionResult {
        val numericId = exactId.trim().toLongOrNull()
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        return resolveMovieStream(numericId)
    }

    suspend fun resolveEpisodeByExactId(
        exactId: String,
        source: MediaSource = MediaSource.TMDB_TV,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult {
        val numericId = exactId.trim().toLongOrNull()
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        return resolveEpisodeStream(numericId, seasonNumber, episodeNumber)
    }
}

/**
 * Default HTTPS JSON stream adapter configured via `providers.json` (`movieTvProviders` / `moviesAndTv.primary.baseUrl`).
 * - Movies: `GET {baseUrl}/movie/{imdbIdOrTmdbId}`
 * - TV Series: `GET {baseUrl}/tv/{imdbIdOrTmdbId}/{season}/{episode}`
 */
class HttpMediaStreamProvider(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val baseUrlProvider: suspend () -> String?,
    override val providerId: String = PROVIDER_ID,
) : MediaStreamProvider {

    private val responseAdapter = moshi.adapter(MediaStreamResponseDto::class.java)

    override suspend fun isConfigured(): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider()) != null

    override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
        resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

    override suspend fun resolveEpisodeStream(
        tmdbId: Long,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult = resolveEpisodeByExactId(
        exactId = tmdbId.toString(),
        source = MediaSource.TMDB_TV,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    )

    override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
        val targetId = if (query.source == MediaSource.ANIME) {
            query.effectiveImdbId ?: query.effectiveTmdbId
                ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        } else {
            query.exactId.trim()
        }
        return if (query.source.isEpisodic) {
            val ep = query.episodeNumber ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
            val parsed = if (query.seasonNumber == null && !query.episodeId.isNullOrBlank()) {
                StreamQuery.parseSeasonAndEpisodeFromId(query.episodeId, fallbackEpisode = ep)
            } else {
                (query.seasonNumber ?: 1).coerceAtLeast(1) to ep
            }
            if (parsed.second <= 0) {
                return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
            }
            resolveEpisodeByExactId(
                exactId = targetId,
                source = query.source,
                seasonNumber = parsed.first,
                episodeNumber = parsed.second,
            )
        } else {
            resolveMovieByExactId(
                exactId = targetId,
                source = query.source,
            )
        }
    }

    override suspend fun resolveMovieByExactId(
        exactId: String,
        source: MediaSource,
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        val numericId = cleanId.toLongOrNull()
        if (cleanId.isEmpty() || (numericId != null && numericId <= 0L)) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider())?.trimEnd('/')
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)

        fetchAndValidate(
            requestUrl = "$baseUrl/movie/$cleanId",
            source = source,
            expectedExactId = cleanId,
            expectedTmdbId = numericId,
            expectedSeason = null,
            expectedEpisode = null,
        )
    }

    override suspend fun resolveEpisodeByExactId(
        exactId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        val numericId = cleanId.toLongOrNull()
        if (cleanId.isEmpty() || (numericId != null && numericId <= 0L) || seasonNumber <= 0 || episodeNumber <= 0) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider())?.trimEnd('/')
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)

        fetchAndValidate(
            requestUrl = "$baseUrl/tv/$cleanId/$seasonNumber/$episodeNumber",
            source = source,
            expectedExactId = cleanId,
            expectedTmdbId = numericId,
            expectedSeason = seasonNumber,
            expectedEpisode = episodeNumber,
        )
    }

    private fun fetchAndValidate(
        requestUrl: String,
        source: MediaSource,
        expectedExactId: String,
        expectedTmdbId: Long?,
        expectedSeason: Int?,
        expectedEpisode: Int?,
    ): PlaybackResolutionResult {
        val safeRequestUrl = UrlSecurity.sanitizeHttpsUrlOrNull(requestUrl)
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM)

        val request = Request.Builder()
            .url(safeRequestUrl)
            .header("Accept", "application/json")
            .get()
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("HttpMediaStreamProvider", "HTTP ${response.code} for $safeRequestUrl")
                    return if (response.code == 404 || response.code == 410) {
                        PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
                    } else {
                        PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
                    }
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
                }
                val dto = responseAdapter.fromJson(body)
                    ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

                // Strict exact-ID validation when echoed by the adapter
                if (expectedTmdbId != null && dto.tmdbId != null && dto.tmdbId != expectedTmdbId) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                }
                if (expectedExactId.startsWith("tt", ignoreCase = true) &&
                    !dto.imdbId.isNullOrBlank() &&
                    !dto.imdbId.trim().equals(expectedExactId, ignoreCase = true)
                ) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                }
                if (expectedSeason != null && dto.season != null && dto.season != expectedSeason) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                }
                if (expectedEpisode != null && dto.episode != null && dto.episode != expectedEpisode) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                }

                val headers = parseHeaders(dto.headers)
                val parsedVariants = (dto.variants.orEmpty() + dto.audioTracks.orEmpty() + dto.dubs.orEmpty())
                    .mapIndexedNotNull { idx, v ->
                        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(v.url ?: v.streamUrl)
                            ?: return@mapIndexedNotNull null
                        val isHls = v.isM3U8 == true || safeUrl.contains(".m3u8", ignoreCase = true)
                        val lang = (v.lang ?: v.language)?.trim()?.takeIf { it.isNotEmpty() }
                        val id = v.id?.trim()?.takeIf { it.isNotEmpty() }
                            ?: lang?.lowercase()?.let { "dub-$it" }
                            ?: "variant_$idx"
                        val label = v.label?.trim()?.takeIf { it.isNotEmpty() }
                            ?: lang?.uppercase()
                            ?: "Audio ${idx + 1}"
                        StreamAudioVariant(
                            id = id,
                            label = label,
                            languageCode = lang,
                            streamUrl = safeUrl,
                            mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                            headers = if (!v.headers.isNullOrEmpty()) parseHeaders(v.headers) else headers,
                        )
                    }
                    .distinctBy { it.id }

                val candidateUrls = buildList {
                    dto.sources.orEmpty().forEach { src ->
                        val raw = (src.url ?: src.file)?.trim()
                        if (!raw.isNullOrBlank()) {
                            add(raw to (src.isM3U8 == true || src.type.equals("hls", ignoreCase = true) || raw.contains(".m3u8", ignoreCase = true)))
                        }
                    }
                    dto.streamUrl?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        add(it to it.contains(".m3u8", ignoreCase = true))
                    }
                    dto.url?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        add(it to it.contains(".m3u8", ignoreCase = true))
                    }
                    parsedVariants.forEach { variant ->
                        add(variant.streamUrl to (variant.mimeType == "application/x-mpegURL"))
                    }
                }

                if (candidateUrls.isEmpty()) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
                }

                val safeCandidates = candidateUrls.mapNotNull { (raw, isHls) ->
                    UrlSecurity.sanitizeHttpsUrlOrNull(raw)?.let { it to isHls }
                }
                if (safeCandidates.isEmpty()) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM)
                }

                val chosen = safeCandidates.firstOrNull { it.second } ?: safeCandidates.first()
                val mimeType = if (chosen.second || chosen.first.contains(".m3u8", ignoreCase = true)) {
                    "application/x-mpegURL"
                } else {
                    "video/mp4"
                }

                val subtitles = (dto.subtitles.orEmpty() + dto.tracks.orEmpty())
                    .mapNotNull { sub ->
                        val safeSubUrl = UrlSecurity.sanitizeHttpsUrlOrNull(sub.url ?: sub.file)
                            ?: return@mapNotNull null
                        val lower = safeSubUrl.lowercase()
                        val subMime = if (lower.endsWith(".srt")) "application/x-subrip" else "text/vtt"
                        val lang = (sub.lang ?: sub.language)?.trim()?.takeIf { it.isNotEmpty() }
                        val label = sub.label?.trim()?.takeIf { it.isNotEmpty() }
                            ?: lang?.uppercase()
                            ?: "Subtitles"
                        ExternalSubtitleTrack(
                            label = label,
                            url = safeSubUrl,
                            mimeType = subMime,
                            language = lang,
                        )
                    }
                    .distinctBy { it.url }

                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = expectedExactId,
                        source = source,
                        title = dto.title?.takeIf { it.isNotBlank() } ?: expectedExactId,
                        streamUrl = chosen.first,
                        mimeType = mimeType,
                        durationSeconds = null,
                        isLive = false,
                        externalSubtitles = subtitles,
                        headers = headers,
                        providerId = providerId,
                        seasonNumber = expectedSeason,
                        episodeNumber = expectedEpisode,
                        fromCache = false,
                        availableAudioVariants = parsedVariants,
                        activeAudioVariantId = parsedVariants.firstOrNull()?.id,
                    ),
                )
            }
        } catch (e: Exception) {
            AppLogger.w("HttpMediaStreamProvider", "Stream fetch failed for $safeRequestUrl", e)
            PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
        }
    }

    private fun parseHeaders(raw: Map<String, String>?): AnimeStreamHeaders =
        AnimeStreamHeaders.fromRawMap(raw)

    companion object {
        const val PROVIDER_ID = "media_hls"
    }
}
