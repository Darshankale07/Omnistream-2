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
import com.example.domain.model.StreamQualityOption
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvSeasonSummary
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale

data class MovieBoxEpisodeDto(
    val id: String? = null,
    val season: Int? = null,
    val se: Int? = null,
    val episode: Int? = null,
    val ep: Int? = null,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    val thumbnail: String? = null,
    val airDate: String? = null,
    val durationMinutes: Int? = null,
)

data class MovieBoxSeasonDto(
    val season: Int? = null,
    val se: Int? = null,
    val name: String? = null,
    val episodes: List<MovieBoxEpisodeDto>? = null,
)

data class MovieBoxEpisodesResponseDto(
    val subjectId: String? = null,
    val seasons: List<MovieBoxSeasonDto>? = null,
    val episodes: List<MovieBoxEpisodeDto>? = null,
)

data class MovieBoxStreamQualityDto(
    val quality: String? = null,
    val resolution: String? = null,
    val height: Int? = null,
    val url: String? = null,
    val file: String? = null,
    val format: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val size: Long? = null,
    val headers: Map<String, String>? = null,
    val cookie: String? = null,
)

data class MovieBoxAudioVariantDto(
    val id: String? = null,
    val label: String? = null,
    val lang: String? = null,
    val language: String? = null,
    val url: String? = null,
    val streamUrl: String? = null,
    val mimeType: String? = null,
    val headers: Map<String, String>? = null,
    val cookie: String? = null,
)

data class MovieBoxCaptionDto(
    val id: String? = null,
    val url: String? = null,
    val file: String? = null,
    val lang: String? = null,
    val language: String? = null,
    val label: String? = null,
    val lanName: String? = null,
    val mimeType: String? = null,
)

data class MovieBoxCaptionsResponseDto(
    val captions: List<MovieBoxCaptionDto>? = null,
    val subtitles: List<MovieBoxCaptionDto>? = null,
    val tracks: List<MovieBoxCaptionDto>? = null,
)

data class MovieBoxStreamResponseDto(
    val subjectId: String? = null,
    val streamId: String? = null,
    @Json(name = "stream_id") val streamIdSnake: String? = null,
    val title: String? = null,
    val url: String? = null,
    val streamUrl: String? = null,
    val cookie: String? = null,
    val signCookie: String? = null,
    val headers: Map<String, String>? = null,
    val streams: List<MovieBoxStreamQualityDto>? = null,
    val sources: List<MovieBoxStreamQualityDto>? = null,
    val downloads: List<MovieBoxStreamQualityDto>? = null,
    val dubs: List<MovieBoxAudioVariantDto>? = null,
    val audioTracks: List<MovieBoxAudioVariantDto>? = null,
    val variants: List<MovieBoxAudioVariantDto>? = null,
    val captions: List<MovieBoxCaptionDto>? = null,
    val subtitles: List<MovieBoxCaptionDto>? = null,
)

data class MovieBoxSeasonsBreakdown(
    val seasons: List<TvSeasonSummary>,
    val episodesBySeason: Map<Int, List<TvEpisode>>,
)

/**
 * Pluggable MovieBox HTTPS backend wrapper adapter wired into [StreamOrchestrator].
 * Supports:
 * - `GET {baseUrl}/episodes/{subjectId}`
 * - `GET {baseUrl}/api/stream/{subjectId}?se={season}&ep={episode}`
 * - `GET {baseUrl}/api/stream/{subjectId}/captions?se={season}&ep={episode}&stream_id={streamId}`
 *
 * Extracts and forwards `Cookie` (`signCookie=...`), `Referer`, `Origin`, and `User-Agent` headers,
 * supports HLS (`.m3u8`), DASH (`.mpd`), and progressive MP4 streams, and explicitly detects
 * HTTP 403/429/5xx or anti-bot HTML block pages so [StreamOrchestrator] trips the 5-minute circuit breaker.
 */
class MovieBoxStreamProvider(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val baseUrlProvider: suspend () -> String?,
    override val providerId: String = PROVIDER_ID,
) : MediaStreamProvider {

    private val episodesAdapter = moshi.adapter(MovieBoxEpisodesResponseDto::class.java)
    private val streamAdapter = moshi.adapter(MovieBoxStreamResponseDto::class.java)
    private val captionsAdapter = moshi.adapter(MovieBoxCaptionsResponseDto::class.java)

    override suspend fun isConfigured(): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider()) != null

    override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
        resolveBySubjectId(
            subjectId = tmdbId.toString(),
            source = MediaSource.TMDB_MOVIE,
            seasonNumber = 0,
            episodeNumber = 0,
        )

    override suspend fun resolveEpisodeStream(
        tmdbId: Long,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult = resolveBySubjectId(
        subjectId = tmdbId.toString(),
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
            resolveBySubjectId(
                subjectId = targetId,
                source = query.source,
                seasonNumber = parsed.first,
                episodeNumber = parsed.second,
            )
        } else {
            resolveBySubjectId(
                subjectId = targetId,
                source = query.source,
                seasonNumber = 0,
                episodeNumber = 0,
            )
        }
    }

    override suspend fun resolveMovieByExactId(
        exactId: String,
        source: MediaSource,
    ): PlaybackResolutionResult = resolveBySubjectId(
        subjectId = exactId,
        source = source,
        seasonNumber = 0,
        episodeNumber = 0,
    )

    override suspend fun resolveEpisodeByExactId(
        exactId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult = resolveBySubjectId(
        subjectId = exactId,
        source = source,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    )

    suspend fun getEpisodesBreakdown(subjectId: String): MovieBoxSeasonsBreakdown? =
        withContext(Dispatchers.IO) {
            val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider())?.trimEnd('/')
                ?: return@withContext null
            val encodedId = URLEncoder.encode(subjectId.trim(), "UTF-8").replace("+", "%20")
            val endpoint = "$baseUrl/episodes/$encodedId"
            val raw = executeJsonGet(endpoint) ?: return@withContext null
            val dto = runCatching { episodesAdapter.fromJson(raw.body) }.getOrNull() ?: return@withContext null

            val grouped = linkedMapOf<Int, MutableList<TvEpisode>>()
            dto.seasons.orEmpty().forEach { s ->
                val sNum = (s.season ?: s.se ?: 1).coerceAtLeast(1)
                val list = grouped.getOrPut(sNum) { mutableListOf() }
                s.episodes.orEmpty().forEach { ep ->
                    val epNum = (ep.episode ?: ep.ep ?: 0)
                    if (epNum > 0) {
                        list += TvEpisode(
                            seasonNumber = sNum,
                            episodeNumber = epNum,
                            title = (ep.title ?: ep.name)?.takeIf { it.isNotBlank() } ?: "Episode $epNum",
                            overview = ep.overview.orEmpty(),
                            stillUrl = UrlSecurity.sanitizeHttpsUrlOrNull(ep.thumbnail),
                            runtimeMinutes = ep.durationMinutes,
                            airDate = ep.airDate,
                        )
                    }
                }
            }
            dto.episodes.orEmpty().forEach { ep ->
                val sNum = (ep.season ?: ep.se ?: 1).coerceAtLeast(1)
                val epNum = (ep.episode ?: ep.ep ?: 0)
                if (epNum > 0) {
                    val list = grouped.getOrPut(sNum) { mutableListOf() }
                    if (list.none { it.episodeNumber == epNum }) {
                        list += TvEpisode(
                            seasonNumber = sNum,
                            episodeNumber = epNum,
                            title = (ep.title ?: ep.name)?.takeIf { it.isNotBlank() } ?: "Episode $epNum",
                            overview = ep.overview.orEmpty(),
                            stillUrl = UrlSecurity.sanitizeHttpsUrlOrNull(ep.thumbnail),
                            runtimeMinutes = ep.durationMinutes,
                            airDate = ep.airDate,
                        )
                    }
                }
            }

            if (grouped.isEmpty()) return@withContext null
            val sortedMap = grouped.toSortedMap().mapValues { (_, list) -> list.sortedBy { it.episodeNumber } }
            val summaries = sortedMap.map { (sNum, eps) ->
                TvSeasonSummary(
                    seasonNumber = sNum,
                    name = "Season $sNum",
                    episodeCount = eps.size,
                )
            }
            MovieBoxSeasonsBreakdown(seasons = summaries, episodesBySeason = sortedMap)
        }

    private suspend fun resolveBySubjectId(
        subjectId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = subjectId.trim()
        if (cleanId.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider())?.trimEnd('/')
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)

        val encodedId = URLEncoder.encode(cleanId, "UTF-8").replace("+", "%20")
        val se = if (source.isEpisodic) seasonNumber.coerceAtLeast(1) else 0
        val ep = if (source.isEpisodic) episodeNumber.coerceAtLeast(1) else 0
        val streamEndpoint = "$baseUrl/api/stream/$encodedId?se=$se&ep=$ep"

        val response = try {
            val req = Request.Builder()
                .url(streamEndpoint)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty()
                val setCookieHeader = resp.headers("Set-Cookie")
                    .map { it.substringBefore(';').trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("; ")
                    .takeIf { it.isNotBlank() }
                val body = resp.body?.string().orEmpty()
                RawHttpResponse(code, contentType, body, setCookieHeader)
            }
        } catch (e: Exception) {
            AppLogger.w("MovieBoxProvider", "Network error for $cleanId", e)
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
        }

        if (response.code == 403 || response.code == 429 || response.code >= 500) {
            AppLogger.w("MovieBoxProvider", "Blocked/server error HTTP ${response.code} for $cleanId")
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ANTI_BOT_OR_BLOCKED)
        }
        if (isAntiBotHtmlBlock(response.contentType, response.body)) {
            AppLogger.w("MovieBoxProvider", "Anti-bot HTML block page detected for $cleanId")
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ANTI_BOT_OR_BLOCKED)
        }
        if (response.code !in 200..299 || response.body.isBlank()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val payload = runCatching { streamAdapter.fromJson(response.body) }.getOrNull()
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ANTI_BOT_OR_BLOCKED)

        val resolvedCookie = listOfNotNull(
            payload.cookie?.takeIf { it.isNotBlank() },
            payload.signCookie?.takeIf { it.isNotBlank() }?.let { raw ->
                if (raw.contains("=")) raw else "signCookie=$raw"
            },
            response.setCookieHeader,
        ).firstOrNull()

        val baseHeaders = AnimeStreamHeaders.fromRawMap(
            raw = payload.headers,
            explicitCookie = resolvedCookie,
        )

        val rawQualities = payload.streams.orEmpty() + payload.sources.orEmpty() + payload.downloads.orEmpty()
        val qualityOptions = rawQualities.mapNotNull { item ->
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(item.url ?: item.file) ?: return@mapNotNull null
            val height = item.height ?: parseResolutionHeight(item.quality ?: item.resolution)
            val label = item.quality?.takeIf { it.isNotBlank() }
                ?: item.resolution?.takeIf { it.isNotBlank() }
                ?: height?.let { "${it}p" }
                ?: "Auto"
            val itemHeaders = mergeHeaders(
                baseHeaders,
                AnimeStreamHeaders.fromRawMap(item.headers, explicitCookie = item.cookie),
            )
            StreamQualityOption(
                label = label,
                resolutionHeight = height,
                streamUrl = safeUrl,
                mimeType = detectMimeType(safeUrl, item.mimeType ?: item.format),
                sizeBytes = item.sizeBytes ?: item.size,
                headers = itemHeaders,
            )
        }.distinctBy { it.streamUrl }
            .sortedByDescending { it.resolutionHeight ?: 0 }

        val audioVariants = (payload.dubs.orEmpty() + payload.audioTracks.orEmpty() + payload.variants.orEmpty())
            .mapIndexedNotNull { idx, v ->
                val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(v.url ?: v.streamUrl) ?: return@mapIndexedNotNull null
                val langCode = (v.lang ?: v.language)?.trim()?.takeIf { it.isNotEmpty() }
                val variantId = v.id?.trim()?.takeIf { it.isNotEmpty() } ?: "mb_audio_${langCode ?: idx}"
                val label = v.label?.trim()?.takeIf { it.isNotEmpty() } ?: langCode?.uppercase(Locale.US) ?: "Audio ${idx + 1}"
                val vHeaders = mergeHeaders(
                    baseHeaders,
                    AnimeStreamHeaders.fromRawMap(v.headers, explicitCookie = v.cookie),
                )
                StreamAudioVariant(
                    id = variantId,
                    label = label,
                    languageCode = langCode,
                    streamUrl = safeUrl,
                    mimeType = detectMimeType(safeUrl, v.mimeType),
                    headers = vHeaders,
                )
            }.distinctBy { it.id }

        val chosenQuality = qualityOptions.firstOrNull { (it.resolutionHeight ?: 0) <= 1080 }
            ?: qualityOptions.firstOrNull()
        val fallbackDirectUrl = UrlSecurity.sanitizeHttpsUrlOrNull(payload.url ?: payload.streamUrl)
        val primaryUrl = chosenQuality?.streamUrl ?: audioVariants.firstOrNull()?.streamUrl ?: fallbackDirectUrl
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        val primaryMime = chosenQuality?.mimeType
            ?: audioVariants.firstOrNull()?.mimeType
            ?: detectMimeType(primaryUrl, null)
        val primaryHeaders = chosenQuality?.headers ?: baseHeaders

        val inlineSubs = (payload.captions.orEmpty() + payload.subtitles.orEmpty()).mapNotNull(::toExternalSubtitle)
        val streamId = payload.streamId?.takeIf { it.isNotBlank() } ?: payload.streamIdSnake?.takeIf { it.isNotBlank() }
        val fetchedCaptions = if (!streamId.isNullOrBlank()) {
            fetchCaptions(baseUrl, encodedId, se, ep, streamId, primaryHeaders)
        } else {
            emptyList()
        }
        val allSubtitles = (inlineSubs + fetchedCaptions).distinctBy { it.url }

        PlaybackResolutionResult.Success(
            ResolvedPlayback(
                exactId = cleanId,
                source = source,
                title = payload.title?.takeIf { it.isNotBlank() } ?: cleanId,
                streamUrl = primaryUrl,
                mimeType = primaryMime,
                durationSeconds = null,
                isLive = false,
                externalSubtitles = allSubtitles,
                headers = primaryHeaders,
                providerId = providerId,
                seasonNumber = if (source.isEpisodic) se else null,
                episodeNumber = if (source.isEpisodic) ep else null,
                fromCache = false,
                availableAudioVariants = audioVariants,
                activeAudioVariantId = audioVariants.firstOrNull()?.id,
                availableQualities = qualityOptions,
            ),
        )
    }

    private fun fetchCaptions(
        baseUrl: String,
        encodedId: String,
        se: Int,
        ep: Int,
        streamId: String,
        headers: AnimeStreamHeaders,
    ): List<ExternalSubtitleTrack> {
        val encodedStreamId = URLEncoder.encode(streamId, "UTF-8").replace("+", "%20")
        val url = "$baseUrl/api/stream/$encodedId/captions?se=$se&ep=$ep&stream_id=$encodedStreamId"
        val raw = executeJsonGet(url, headers) ?: return emptyList()
        val dto = runCatching { captionsAdapter.fromJson(raw.body) }.getOrNull() ?: return emptyList()
        return (dto.captions.orEmpty() + dto.subtitles.orEmpty() + dto.tracks.orEmpty())
            .mapNotNull(::toExternalSubtitle)
    }

    private fun executeJsonGet(
        url: String,
        headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    ): RawHttpResponse? = runCatching {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
        headers.toRequestProperties().forEach { (k, v) -> builder.header(k, v) }
        httpClient.newCall(builder.build()).execute().use { resp ->
            val code = resp.code
            val ct = resp.header("Content-Type").orEmpty()
            val body = resp.body?.string().orEmpty()
            if (code !in 200..299 || isAntiBotHtmlBlock(ct, body) || body.isBlank()) {
                null
            } else {
                RawHttpResponse(code, ct, body, null)
            }
        }
    }.getOrNull()

    private fun toExternalSubtitle(dto: MovieBoxCaptionDto): ExternalSubtitleTrack? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.url ?: dto.file) ?: return null
        val lower = safeUrl.lowercase(Locale.US)
        val mime = when {
            !dto.mimeType.isNullOrBlank() -> dto.mimeType
            lower.contains(".srt") -> "application/x-subrip"
            else -> "text/vtt"
        }
        val lang = (dto.lang ?: dto.language)?.trim()?.takeIf { it.isNotEmpty() }
        val label = (dto.lanName ?: dto.label ?: lang)?.trim()?.takeIf { it.isNotEmpty() } ?: "Subtitles"
        return ExternalSubtitleTrack(
            label = label,
            url = safeUrl,
            mimeType = mime,
            language = lang,
        )
    }

    private fun mergeHeaders(base: AnimeStreamHeaders, override: AnimeStreamHeaders): AnimeStreamHeaders =
        AnimeStreamHeaders(
            referer = override.referer ?: base.referer,
            origin = override.origin ?: base.origin,
            userAgent = override.userAgent ?: base.userAgent,
            cookie = override.cookie ?: base.cookie,
        ).sanitized()

    private fun parseResolutionHeight(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return Regex("(\\d{3,4})").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private data class RawHttpResponse(
        val code: Int,
        val contentType: String,
        val body: String,
        val setCookieHeader: String?,
    )

    companion object {
        const val PROVIDER_ID = "moviebox_wrapper"

        fun detectMimeType(url: String, explicitMimeOrFormat: String?): String {
            val hint = explicitMimeOrFormat.orEmpty().lowercase(Locale.US)
            val lowerUrl = url.lowercase(Locale.US)
            return when {
                hint.contains("dash") || hint.contains("mpd") || lowerUrl.contains(".mpd") ->
                    "application/dash+xml"
                hint.contains("hls") || hint.contains("m3u8") || lowerUrl.contains(".m3u8") ->
                    "application/x-mpegURL"
                hint.contains("mp4") || lowerUrl.contains(".mp4") ->
                    "video/mp4"
                else -> "application/x-mpegURL"
            }
        }

        fun isAntiBotHtmlBlock(contentType: String, body: String): Boolean {
            val ctLower = contentType.lowercase(Locale.US)
            val snippet = body.trimStart().take(512).lowercase(Locale.US)
            if (ctLower.contains("text/html")) return true
            if (snippet.startsWith("<!doctype html") || snippet.startsWith("<html")) return true
            if (snippet.contains("cf-browser-verification") ||
                snippet.contains("just a moment...") ||
                snippet.contains("attention required! | cloudflare") ||
                snippet.contains("access denied")
            ) {
                return true
            }
            return false
        }
    }
}
