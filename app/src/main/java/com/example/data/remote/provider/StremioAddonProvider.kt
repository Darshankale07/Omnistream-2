package com.example.data.remote.provider

import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.data.remote.provider.AnimeStreamProvider
import com.example.anime.data.remote.provider.ProviderResult
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.subtitles.OpenSubtitlesResponseDto
import com.example.data.remote.subtitles.OpenSubtitlesTrackDto
import com.example.data.remote.subtitles.OpenSubtitlesV3Client
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.StreamQualityOption
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class StremioCatalogDescriptorDto(
    val type: String? = null,
    val id: String? = null,
    val name: String? = null,
)

data class StremioManifestDto(
    val id: String? = null,
    val name: String? = null,
    val version: String? = null,
    val description: String? = null,
    val resources: List<Any>? = null,
    val types: List<String>? = null,
    val idPrefixes: List<String>? = null,
    val catalogs: List<StremioCatalogDescriptorDto>? = null,
) {
    fun resourceNames(): Set<String> = resources.orEmpty().mapNotNull { entry ->
        when (entry) {
            is String -> entry.trim().lowercase().takeIf { it.isNotEmpty() }
            is Map<*, *> -> (entry["name"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            else -> null
        }
    }.toSet()

    /**
     * Collects supported ID prefixes (e.g. `tt`, `tmdb`, `kitsu`, `mal`) from both top-level
     * `manifest.idPrefixes` and any `stream` resource descriptor object inside `manifest.resources`.
     */
    fun streamIdPrefixes(): Set<String> {
        val out = linkedSetOf<String>()
        idPrefixes.orEmpty().forEach { raw ->
            normalizePrefix(raw)?.let { out += it }
        }
        resources.orEmpty().forEach { entry ->
            if (entry is Map<*, *>) {
                val resName = (entry["name"] as? String)?.trim()?.lowercase()
                if (resName == "stream") {
                    val resPrefixes = entry["idPrefixes"] as? List<*>
                    resPrefixes.orEmpty().forEach { raw ->
                        normalizePrefix(raw as? String)?.let { out += it }
                    }
                }
            }
        }
        return out
    }

    private fun normalizePrefix(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase()?.trimEnd(':') ?: return null
        return cleaned.takeIf { it.isNotEmpty() }
    }
}

data class StremioProxyHeadersDto(
    val request: Map<String, String>? = null,
    val response: Map<String, String>? = null,
)

data class StremioBehaviorHintsDto(
    val notWebReady: Boolean? = null,
    val bingeGroup: String? = null,
    val videoSize: Long? = null,
    val filename: String? = null,
    val proxyHeaders: StremioProxyHeadersDto? = null,
)

data class StremioStreamEntryDto(
    val name: String? = null,
    val title: String? = null,
    val description: String? = null,
    val url: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val externalUrl: String? = null,
    val behaviorHints: StremioBehaviorHintsDto? = null,
    val subtitles: List<OpenSubtitlesTrackDto>? = null,
)

data class StremioStreamsResponseDto(
    val streams: List<StremioStreamEntryDto>? = null,
)

data class StremioMetaSummaryDto(
    val id: String? = null,
    val type: String? = null,
    val name: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: String? = null,
    val genres: List<String>? = null,
)

data class StremioCatalogResponseDto(
    val metas: List<StremioMetaSummaryDto>? = null,
)

data class StremioMetaResponseDto(
    val meta: StremioMetaSummaryDto? = null,
)

data class StremioManifestSummary(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val manifestUrl: String,
    val baseUrl: String,
    val resources: Set<String>,
    val types: Set<String>,
    val idPrefixes: Set<String> = emptySet(),
) {
    fun supportsIdPrefix(prefix: String): Boolean {
        if (idPrefixes.isEmpty()) return true
        val normalized = prefix.trim().lowercase().trimEnd(':')
        return idPrefixes.any { it.equals(normalized, ignoreCase = true) }
    }

    fun supportsType(type: String): Boolean {
        if (types.isEmpty()) return true
        return types.any { it.equals(type.trim(), ignoreCase = true) }
    }
}

/**
 * Target `(type, contentId)` pair queried against a Stremio addon's `/stream/{type}/{id}.json` endpoint.
 */
data class StremioStreamTarget(
    val stremioType: String,
    val contentId: String,
)

/**
 * Diagnostic summary returned when inspecting raw Stremio stream responses before verification.
 */
data class StremioRawFetchDiagnostic(
    val queriedTargets: List<StremioStreamTarget>,
    val rawCandidates: List<StreamCandidate>,
    val failureReason: String? = null,
)

/**
 * Stremio-compatible Addon protocol client implementing [MediaStreamProvider] for [StreamOrchestrator],
 * plus `/manifest.json`, `/catalog`, `/meta`, `/stream`, and `/subtitles` parsing.
 *
 * Supports:
 * - Standard Stremio HTTPS `manifest.json` URLs (configured via Settings or `providers.json`)
 * - Multi-ID resolution honoring manifest `idPrefixes`:
 *   * Movies: `tt{imdbId}` and `tmdb:{tmdbId}`
 *   * Series: `tt{imdbId}:{season}:{episode}` and `tmdb:{tmdbId}:{season}:{episode}`
 *   * Anime: `tt{imdbId}:{season}:{episode}`, `kitsu:{kitsuId}:{episode}`, and `mal:{malId}:{episode}`
 * - Direct HTTPS streams (`stream.url` for HLS `.m3u8`, DASH `.mpd`, or progressive MP4)
 * - Full per-stream HTTP header preservation from `behaviorHints.proxyHeaders.request`
 * - Automatic extraction of multi-quality variants (`4K`/`1080p`/`720p`/`480p`/`360p`) and dub variants
 * - Strictly ignores non-HTTPS URLs and torrent/infoHash-only entries (unless Debrid is configured).
 */
class StremioAddonProvider(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val manifestUrlProvider: suspend () -> String?,
    override val providerId: String = PROVIDER_ID,
    private val debridUnrestrictor: DebridUnrestrictor? = null,
    private val animeIdMapUrlProvider: suspend () -> String? = { null },
) : MediaStreamProvider {

    private val stremioClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(6_000L, TimeUnit.MILLISECONDS)
        .readTimeout(10_000L, TimeUnit.MILLISECONDS)
        .callTimeout(10_000L, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val manifestAdapter = moshi.adapter(StremioManifestDto::class.java)
    private val streamsAdapter = moshi.adapter(StremioStreamsResponseDto::class.java)
    private val catalogAdapter = moshi.adapter(StremioCatalogResponseDto::class.java)
    private val metaAdapter = moshi.adapter(StremioMetaResponseDto::class.java)
    private val subtitlesAdapter = moshi.adapter(OpenSubtitlesResponseDto::class.java)

    @Volatile
    private var cachedManifest: StremioManifestSummary? = null

    override suspend fun isConfigured(): Boolean {
        val baseUrl = resolveBaseUrl() ?: return false
        return !StreamContentFilter.isBlockedAddonEndpoint(providerId, baseUrl)
    }

    suspend fun fetchManifest(forceRefresh: Boolean = false): StremioManifestSummary? = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            cachedManifest?.let { return@withContext it }
        }
        val manifestUrl = resolveManifestUrl() ?: return@withContext null
        if (StreamContentFilter.isBlockedAddonEndpoint(providerId, manifestUrl)) return@withContext null
        val baseUrl = stripManifestSuffix(manifestUrl) ?: return@withContext null
        val body = executeJsonGet(manifestUrl) ?: return@withContext null
        val dto = runCatching { manifestAdapter.fromJson(body) }.getOrNull() ?: return@withContext null
        val id = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
        if (StreamContentFilter.isBlockedAddonEndpoint(id, manifestUrl)) return@withContext null
        val name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: id
        val summary = StremioManifestSummary(
            id = id,
            name = name,
            version = dto.version?.trim().orEmpty().ifBlank { "1.0.0" },
            description = dto.description?.trim().orEmpty(),
            manifestUrl = manifestUrl,
            baseUrl = baseUrl,
            resources = dto.resourceNames(),
            types = dto.types.orEmpty().map { it.trim().lowercase() }.toSet(),
            idPrefixes = dto.streamIdPrefixes(),
        )
        cachedManifest = summary
        summary
    }

    suspend fun fetchCatalog(
        type: String,
        catalogId: String = "top",
        searchQuery: String? = null,
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl() ?: return@withContext emptyList()
        val cleanType = type.trim().lowercase()
        val cleanCatalog = catalogId.trim()
        val path = if (!searchQuery.isNullOrBlank()) {
            val encoded = URLEncoder.encode(searchQuery.trim(), "UTF-8").replace("+", "%20")
            "$baseUrl/catalog/$cleanType/$cleanCatalog/search=$encoded.json"
        } else {
            "$baseUrl/catalog/$cleanType/$cleanCatalog.json"
        }
        val body = executeJsonGet(path) ?: return@withContext emptyList()
        val dto = runCatching { catalogAdapter.fromJson(body) }.getOrNull() ?: return@withContext emptyList()
        val mediaSource = if (cleanType == "series") MediaSource.CINEMETA_SERIES else MediaSource.CINEMETA_MOVIE
        dto.metas.orEmpty().mapNotNull { meta ->
            val id = meta.id?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val title = meta.name?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            MediaItem(
                exactId = id,
                source = mediaSource,
                title = title,
                overview = meta.description?.trim().orEmpty(),
                posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(meta.poster),
                backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(meta.background),
                year = meta.releaseInfo?.trim()?.take(4),
                rating = meta.imdbRating?.trim()?.toDoubleOrNull(),
            )
        }
    }

    suspend fun fetchMeta(
        type: String,
        id: String,
    ): StremioMetaSummaryDto? = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl() ?: return@withContext null
        val encodedId = URLEncoder.encode(id.trim(), "UTF-8").replace("%3A", ":")
        val body = executeJsonGet("$baseUrl/meta/${type.trim().lowercase()}/$encodedId.json")
            ?: return@withContext null
        runCatching { metaAdapter.fromJson(body)?.meta }.getOrNull()
    }

    suspend fun fetchSubtitles(
        isSeries: Boolean,
        imdbOrContentId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
    ): List<ExternalSubtitleTrack> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl() ?: return@withContext emptyList()
        val manifest = fetchManifest(forceRefresh = false)
        if (manifest != null && manifest.resources.isNotEmpty() && "subtitles" !in manifest.resources) {
            return@withContext emptyList()
        }
        val cleanId = imdbOrContentId.trim()
        if (cleanId.isEmpty()) return@withContext emptyList()
        val type = if (isSeries) "series" else "movie"
        val resourceId = if (isSeries) {
            "$cleanId:${(seasonNumber ?: 1).coerceAtLeast(1)}:${(episodeNumber ?: 1).coerceAtLeast(1)}"
        } else {
            cleanId
        }
        val encodedId = URLEncoder.encode(resourceId, "UTF-8").replace("%3A", ":")
        val body = executeJsonGet("$baseUrl/subtitles/$type/$encodedId.json") ?: return@withContext emptyList()
        val dto = runCatching { subtitlesAdapter.fromJson(body) }.getOrNull() ?: return@withContext emptyList()
        OpenSubtitlesV3Client.parseSubtitleDtos(dto.subtitles.orEmpty())
    }

    override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
        resolveMovieByExactId("tmdb:$tmdbId", MediaSource.TMDB_MOVIE)

    override suspend fun resolveEpisodeStream(
        tmdbId: Long,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult = resolveEpisodeByExactId(
        exactId = "tmdb:$tmdbId",
        source = MediaSource.TMDB_TV,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    )

    override suspend fun resolveMovieByExactId(
        exactId: String,
        source: MediaSource,
    ): PlaybackResolutionResult = resolveByQuery(
        StreamQuery(
            exactId = exactId,
            source = source,
            imdbId = exactId.trim().takeIf { it.startsWith("tt", ignoreCase = true) },
            tmdbId = extractTmdbNumericId(exactId),
        ),
    )

    override suspend fun resolveEpisodeByExactId(
        exactId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult {
        if (seasonNumber <= 0 || episodeNumber <= 0) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        return resolveByQuery(
            StreamQuery(
                exactId = exactId,
                source = source,
                imdbId = exactId.trim().takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = extractTmdbNumericId(exactId),
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            ),
        )
    }

    /**
     * Queries ALL valid Stremio ID formats for [query] matching this addon's manifest `idPrefixes`
     * (e.g. `tt...`, `tmdb:...`, `kitsu:...`, `mal:...`) and merges every direct playable stream found.
     */
    suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = query.exactId.trim()
        if (cleanId.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val baseUrl = resolveBaseUrl()
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)

        val manifest = runCatching { fetchManifest(forceRefresh = false) }.getOrNull()
        if (manifest != null && manifest.resources.isNotEmpty() && "stream" !in manifest.resources) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val enrichedQuery = enrichAnimeCrossIds(query)
        val targets = buildCandidateTargets(enrichedQuery, manifest)
        if (targets.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val collectedParsed = mutableListOf<ParsedStremioStream>()
        var lastFailure: PlaybackErrorReason = PlaybackErrorReason.NO_PLAYABLE_STREAM

        val targetOutcomes = coroutineScope {
            targets.map { target ->
                async(Dispatchers.IO) {
                    val encodedId = URLEncoder.encode(target.contentId, "UTF-8").replace("%3A", ":")
                    val requestUrl = "$baseUrl/stream/${target.stremioType}/$encodedId.json"
                    fetchParsedStreamsFromUrl(
                        requestUrl = requestUrl,
                        source = enrichedQuery.source,
                    )
                }
            }.awaitAll()
        }

        targetOutcomes.forEach { outcome ->
            when (outcome) {
                is TargetFetchOutcome.Streams -> collectedParsed += outcome.streams
                is TargetFetchOutcome.Failed -> {
                    if (outcome.reason == PlaybackErrorReason.ANTI_BOT_OR_BLOCKED ||
                        lastFailure == PlaybackErrorReason.NO_PLAYABLE_STREAM
                    ) {
                        lastFailure = outcome.reason
                    }
                }
            }
        }

        val distinctParsed = collectedParsed.distinctBy { it.url }
        if (distinctParsed.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(lastFailure)
        }

        buildSuccessPlayback(
            parsed = distinctParsed,
            exactId = cleanId,
            source = enrichedQuery.source,
            seasonNumber = if (enrichedQuery.source.isEpisodic) enrichedQuery.seasonNumber else null,
            episodeNumber = if (enrichedQuery.source.isEpisodic) enrichedQuery.episodeNumber else null,
        )
    }

    /**
     * Fetches raw parsed [StreamCandidate] entries for [query] along with the exact Stremio targets
     * queried and any failure reason, used by Settings → Advanced → Provider Health stream diagnostics.
     */
    suspend fun fetchRawCandidatesForDiagnostic(query: StreamQuery): StremioRawFetchDiagnostic =
        withContext(Dispatchers.IO) {
            val baseUrl = resolveBaseUrl()
                ?: return@withContext StremioRawFetchDiagnostic(
                    queriedTargets = emptyList(),
                    rawCandidates = emptyList(),
                    failureReason = "Manifest URL not configured",
                )
            val manifest = runCatching { fetchManifest(forceRefresh = false) }.getOrNull()
            if (manifest != null && manifest.resources.isNotEmpty() && "stream" !in manifest.resources) {
                return@withContext StremioRawFetchDiagnostic(
                    queriedTargets = emptyList(),
                    rawCandidates = emptyList(),
                    failureReason = "Addon manifest does not declare 'stream' resource",
                )
            }

            val enriched = enrichAnimeCrossIds(query)
            val targets = buildCandidateTargets(enriched, manifest)
            if (targets.isEmpty()) {
                return@withContext StremioRawFetchDiagnostic(
                    queriedTargets = emptyList(),
                    rawCandidates = emptyList(),
                    failureReason = "No matching ID format for manifest prefixes ${manifest?.idPrefixes.orEmpty()}",
                )
            }

            val rawCandidates = mutableListOf<StreamCandidate>()
            val errorMessages = mutableListOf<String>()

            val outcomes = coroutineScope {
                targets.map { target ->
                    async(Dispatchers.IO) {
                        val encodedId = URLEncoder.encode(target.contentId, "UTF-8").replace("%3A", ":")
                        val requestUrl = "$baseUrl/stream/${target.stremioType}/$encodedId.json"
                        target to fetchParsedStreamsFromUrl(requestUrl = requestUrl, source = enriched.source)
                    }
                }.awaitAll()
            }

            outcomes.forEach { (target, outcome) ->
                when (outcome) {
                    is TargetFetchOutcome.Streams -> {
                        outcome.streams.forEach { s ->
                            val rawHeaders = mergeHeadersPreservingRequest(s.rawRequestHeaders, s.headers)
                            rawCandidates += StreamCandidate(
                                url = s.url,
                                quality = s.qualityLabel,
                                resolutionHeight = s.resolutionHeight,
                                audioLanguages = StreamLanguageDetector.detectLanguages(
                                    listOfNotNull(s.displayName, s.languageLabel, s.languageCode).joinToString(" "),
                                ),
                                subtitles = s.subtitles,
                                headers = rawHeaders,
                                sourceName = manifest?.name ?: providerId,
                                isDirectPlayable = true,
                                mimeType = s.mimeType,
                                sizeBytes = s.sizeBytes,
                                providerId = providerId,
                            )
                        }
                    }

                    is TargetFetchOutcome.Failed -> {
                        errorMessages += "${target.stremioType}/${target.contentId}: ${outcome.detail}"
                    }
                }
            }

            val deduped = rawCandidates.distinctBy { it.url }
            val failureReason = if (deduped.isEmpty()) {
                errorMessages.firstOrNull() ?: "0 streams returned for ${targets.joinToString { it.contentId }}"
            } else {
                null
            }
            StremioRawFetchDiagnostic(
                queriedTargets = targets,
                rawCandidates = deduped,
                failureReason = failureReason,
            )
        }

    private suspend fun enrichAnimeCrossIds(query: StreamQuery): StreamQuery {
        val needsAnimeMapping = query.source == MediaSource.ANIME ||
            query.anilistId != null ||
            (query.kitsuId == null && query.malId == null && query.effectiveImdbId != null && query.source.isSeries)
        if (!needsAnimeMapping) return query

        val mapUrl = runCatching { animeIdMapUrlProvider() }.getOrNull()
        val mapping = when {
            query.anilistId != null && query.anilistId > 0 ->
                AnimeIdMappingRepository.resolveCrossIdsForAnilist(
                    anilistId = query.anilistId,
                    httpClient = httpClient,
                    remoteMapUrl = mapUrl,
                )

            query.source == MediaSource.ANIME && query.exactId.toIntOrNull() != null ->
                AnimeIdMappingRepository.resolveCrossIdsForAnilist(
                    anilistId = query.exactId.toInt(),
                    httpClient = httpClient,
                    remoteMapUrl = mapUrl,
                )

            !query.effectiveImdbId.isNullOrBlank() ->
                AnimeIdMappingRepository.findByImdbId(query.effectiveImdbId)

            else -> null
        } ?: return query

        return query.copy(
            imdbId = query.imdbId ?: mapping.imdbId,
            malId = query.malId ?: mapping.malId.takeIf { it > 0 },
            kitsuId = query.kitsuId ?: mapping.kitsuId,
            title = query.title.ifBlank { mapping.canonicalTitle },
        )
    }

    private sealed interface TargetFetchOutcome {
        data class Streams(val streams: List<ParsedStremioStream>) : TargetFetchOutcome
        data class Failed(val reason: PlaybackErrorReason, val detail: String) : TargetFetchOutcome
    }

    private suspend fun fetchParsedStreamsFromUrl(
        requestUrl: String,
        source: MediaSource,
    ): TargetFetchOutcome {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(requestUrl)
            ?: return TargetFetchOutcome.Failed(PlaybackErrorReason.NON_HTTPS_STREAM, "Non-HTTPS URL")
        val request = Request.Builder()
            .url(safeUrl)
            .header("Accept", "application/json")
            .header("User-Agent", DEFAULT_STREMIO_USER_AGENT)
            .get()
            .build()

        return try {
            val responseBody = stremioClient.newCall(request).awaitCancellable().use { response ->
                if (!response.isSuccessful) {
                    val snippet = runCatching {
                        response.body?.string()
                            ?.replace(Regex("\\s+"), " ")
                            ?.trim()
                            ?.take(200)
                    }.getOrNull().orEmpty()
                    AppLogger.w("StremioAddonProvider", "HTTP ${response.code} for $safeUrl${if (snippet.isNotEmpty()) ": $snippet" else ""}")
                    val reason = when (response.code) {
                        403, 429 -> PlaybackErrorReason.ANTI_BOT_OR_BLOCKED
                        404, 410 -> PlaybackErrorReason.NO_PLAYABLE_STREAM
                        else -> PlaybackErrorReason.NETWORK_ERROR
                    }
                    val detail = if (snippet.isNotEmpty()) "HTTP ${response.code}: $snippet" else "HTTP ${response.code}"
                    return TargetFetchOutcome.Failed(reason, detail.take(220))
                }
                response.body?.string().orEmpty()
            }
            if (responseBody.isBlank()) {
                return TargetFetchOutcome.Failed(PlaybackErrorReason.NO_PLAYABLE_STREAM, "Empty response body")
            }
            parseStreamEntriesSuspend(responseBody, source)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLogger.w("StremioAddonProvider", "Stream request failed for $safeUrl", e)
            TargetFetchOutcome.Failed(
                PlaybackErrorReason.NETWORK_ERROR,
                (e.message ?: e.javaClass.simpleName).replace(Regex("\\s+"), " ").trim().take(200),
            )
        }
    }

    internal fun parseStreamsResponse(
        body: String,
        exactId: String,
        source: MediaSource,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): PlaybackResolutionResult = kotlinx.coroutines.runBlocking {
        parseStreamsResponseSuspend(
            body = body,
            exactId = exactId,
            source = source,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
    }

    internal suspend fun parseStreamsResponseSuspend(
        body: String,
        exactId: String,
        source: MediaSource,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): PlaybackResolutionResult {
        return when (val parsed = parseStreamEntriesSuspend(body, source)) {
            is TargetFetchOutcome.Streams -> buildSuccessPlayback(
                parsed = parsed.streams,
                exactId = exactId,
                source = source,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            )

            is TargetFetchOutcome.Failed -> PlaybackResolutionResult.Failure(parsed.reason)
        }
    }

    private suspend fun parseStreamEntriesSuspend(
        body: String,
        source: MediaSource,
    ): TargetFetchOutcome {
        val dto = runCatching { streamsAdapter.fromJson(body) }.getOrNull()
            ?: return TargetFetchOutcome.Failed(PlaybackErrorReason.NO_PLAYABLE_STREAM, "Invalid JSON payload")

        val rawStreams = dto.streams.orEmpty()
        if (rawStreams.isEmpty()) {
            return TargetFetchOutcome.Failed(PlaybackErrorReason.NO_PLAYABLE_STREAM, "Addon returned 0 streams")
        }

        val parsed = mutableListOf<ParsedStremioStream>()

        // 1. Direct HTTPS streams (filter out PeerTube clips, login-wall/dead addons, sign-in nag clips & short promos)
        rawStreams.forEachIndexed { index, entry ->
            val rawUrl = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
            if (rawUrl.startsWith("magnet:", ignoreCase = true)) return@forEachIndexed
            val safeStreamUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return@forEachIndexed
            if (isPeerTubeHost(safeStreamUrl)) return@forEachIndexed
            if (StreamContentFilter.isBlockedAddonHost(safeStreamUrl)) return@forEachIndexed
            if (StreamContentFilter.hasBlockedStreamMetadata(entry.name, entry.title, entry.description)) {
                AppLogger.d("StremioAddonProvider", "Blocked sign-in/error/dummy stream entry: ${entry.name ?: entry.title}")
                return@forEachIndexed
            }
            val combinedText = listOfNotNull(entry.name, entry.title, entry.description, entry.behaviorHints?.filename).joinToString(" ")
            val metadataDurationSec = StreamContentFilter.parseDurationSecondsFromMetadata(combinedText)
            if (StreamContentFilter.isPlaceholderDuration(
                    actualDurationSeconds = metadataDurationSec,
                    expectedDurationSeconds = if (source.isMovie) 3_600L else 1_200L,
                    isLive = source.isLive,
                    isMovie = source.isMovie,
                )
            ) {
                AppLogger.d("StremioAddonProvider", "Blocked short placeholder/promo clip (${metadataDurationSec}s)")
                return@forEachIndexed
            }
            val videoSizeBytes = entry.behaviorHints?.videoSize?.takeIf { it > 0L }
            val mimeType = detectStreamMimeType(safeStreamUrl)
            if (!source.isLive &&
                mimeType.startsWith("video/") &&
                videoSizeBytes != null &&
                videoSizeBytes < StreamContentFilter.MIN_PROGRESSIVE_VIDEO_BYTES
            ) {
                return@forEachIndexed
            }
            val rawProxyHeaders = sanitizeRawProxyRequestHeaders(entry.behaviorHints?.proxyHeaders?.request)
            val headers = AnimeStreamHeaders.fromRawMap(rawProxyHeaders)
            val height = parseResolutionHeight(combinedText)
            val qualityLabel = height?.let { if (it >= 2160) "4K" else "${it}p" }
                ?: entry.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Stream ${index + 1}"
            val languagePair = detectAudioLanguage(combinedText)
            val subtitles = OpenSubtitlesV3Client.parseSubtitleDtos(entry.subtitles.orEmpty())
            parsed += ParsedStremioStream(
                index = index,
                url = safeStreamUrl,
                mimeType = mimeType,
                headers = headers,
                rawRequestHeaders = rawProxyHeaders,
                qualityLabel = qualityLabel,
                resolutionHeight = height,
                sizeBytes = videoSizeBytes,
                displayName = entry.title?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: entry.name?.trim()?.takeIf { it.isNotEmpty() }
                    ?: qualityLabel,
                languageCode = languagePair?.first,
                languageLabel = languagePair?.second,
                subtitles = subtitles,
                isDebridUnrestricted = false,
            )
        }

        // 2. If Debrid token is configured, unrestrict infoHash / magnet entries (4K ranked first!)
        val unrestrictor = debridUnrestrictor
        if (unrestrictor != null && unrestrictor.hasAnyToken()) {
            val hashCandidates = rawStreams.mapIndexedNotNull { index, entry ->
                val magnet = listOfNotNull(entry.url, entry.externalUrl)
                    .firstOrNull { it.trim().startsWith("magnet:?", ignoreCase = true) }
                val hash = DebridUnrestrictor.extractInfoHash(entry.infoHash, magnet)
                    ?: return@mapIndexedNotNull null
                val combinedText = listOfNotNull(entry.name, entry.title, entry.description).joinToString(" ")
                val height = parseResolutionHeight(combinedText) ?: 0
                Triple(index, entry, Triple(hash, magnet, height))
            }.sortedByDescending { it.third.third }
                .take(3)

            for ((index, entry, meta) in hashCandidates) {
                val (hash, magnet, height) = meta
                val unrestricted = unrestrictor.unrestrictInfoHashOrMagnet(
                    infoHash = hash,
                    magnetUri = magnet,
                    fileIndex = entry.fileIdx,
                ) ?: continue
                val combinedText = listOfNotNull(entry.name, entry.title, entry.description, unrestricted.filename).joinToString(" ")
                val resolvedHeight = parseResolutionHeight(combinedText) ?: height.takeIf { it > 0 }
                val qualityLabel = resolvedHeight?.let { if (it >= 2160) "4K" else "${it}p" } ?: "Debrid HD"
                val languagePair = detectAudioLanguage(combinedText)
                val subtitles = OpenSubtitlesV3Client.parseSubtitleDtos(entry.subtitles.orEmpty())
                parsed += ParsedStremioStream(
                    index = index,
                    url = unrestricted.url,
                    mimeType = unrestricted.mimeType,
                    headers = AnimeStreamHeaders(),
                    rawRequestHeaders = emptyMap(),
                    qualityLabel = "$qualityLabel • ${unrestricted.service.displayName}",
                    resolutionHeight = resolvedHeight,
                    sizeBytes = unrestricted.fileSizeBytes ?: entry.behaviorHints?.videoSize?.takeIf { it > 0L },
                    displayName = entry.title?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                        ?: unrestricted.filename
                        ?: qualityLabel,
                    languageCode = languagePair?.first,
                    languageLabel = languagePair?.second,
                    subtitles = subtitles,
                    isDebridUnrestricted = true,
                )
            }
        }

        if (parsed.isEmpty()) {
            val hadAnyHttpUrl = rawStreams.any {
                val u = it.url?.trim().orEmpty()
                u.isNotEmpty() && !u.startsWith("magnet:", ignoreCase = true)
            }
            val hadOnlyTorrentHashes = rawStreams.all { it.url.isNullOrBlank() && !it.infoHash.isNullOrBlank() }
            val detail = when {
                hadOnlyTorrentHashes -> "Returned ${rawStreams.size} torrent-only entries (no direct HTTPS stream.url)"
                hadAnyHttpUrl -> "Returned ${rawStreams.size} entries but all were blocked or non-HTTPS"
                else -> "Returned ${rawStreams.size} entries with no playable stream.url"
            }
            return TargetFetchOutcome.Failed(
                reason = if (hadAnyHttpUrl) PlaybackErrorReason.NON_HTTPS_STREAM else PlaybackErrorReason.NO_PLAYABLE_STREAM,
                detail = detail,
            )
        }

        return TargetFetchOutcome.Streams(parsed)
    }

    private fun buildSuccessPlayback(
        parsed: List<ParsedStremioStream>,
        exactId: String,
        source: MediaSource,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): PlaybackResolutionResult.Success {
        val primary = parsed.sortedWith(
            compareByDescending<ParsedStremioStream> { it.isDebridUnrestricted }
                .thenByDescending { it.resolutionHeight ?: 0 }
                .thenByDescending { it.mimeType == "application/x-mpegURL" || it.mimeType == "application/dash+xml" }
                .thenByDescending { it.sizeBytes ?: 0L },
        ).first()

        val qualities = parsed
            .sortedWith(
                compareByDescending<ParsedStremioStream> { it.resolutionHeight ?: 0 }
                    .thenByDescending { it.isDebridUnrestricted },
            )
            .distinctBy { it.url }
            .map { s ->
                val mergedHeaders = mergeHeadersPreservingRequest(s.rawRequestHeaders, s.headers)
                StreamQualityOption(
                    label = s.qualityLabel,
                    resolutionHeight = s.resolutionHeight,
                    streamUrl = s.url,
                    mimeType = s.mimeType,
                    sizeBytes = s.sizeBytes,
                    headers = s.headers,
                    requestHeaders = mergedHeaders,
                )
            }

        val audioVariants = parsed
            .filter { it.languageCode != null && it.languageLabel != null }
            .distinctBy { it.languageCode }
            .map { s ->
                val mergedHeaders = mergeHeadersPreservingRequest(s.rawRequestHeaders, s.headers)
                StreamAudioVariant(
                    id = "stremio_${s.languageCode}_${s.index}",
                    label = s.languageLabel!!,
                    languageCode = s.languageCode,
                    streamUrl = s.url,
                    mimeType = s.mimeType,
                    headers = s.headers,
                    subtitles = s.subtitles,
                    requestHeaders = mergedHeaders,
                )
            }

        val mergedSubtitles = (primary.subtitles + parsed.flatMap { it.subtitles }).distinctBy { it.url }
        val primaryAudioLanguages = StreamLanguageDetector.detectLanguages(
            listOfNotNull(primary.displayName, primary.languageLabel, primary.languageCode).joinToString(" "),
        )
        val primaryHeadersMap = mergeHeadersPreservingRequest(primary.rawRequestHeaders, primary.headers)

        return PlaybackResolutionResult.Success(
            ResolvedPlayback(
                exactId = exactId,
                source = source,
                title = exactId,
                streamUrl = primary.url,
                mimeType = primary.mimeType,
                durationSeconds = null,
                isLive = false,
                externalSubtitles = mergedSubtitles,
                headers = primary.headers,
                requestHeaders = primaryHeadersMap,
                providerId = providerId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                fromCache = false,
                availableAudioVariants = audioVariants,
                activeAudioVariantId = audioVariants.firstOrNull { it.streamUrl == primary.url }?.id,
                availableQualities = qualities,
                audioLanguages = primaryAudioLanguages,
            ),
        )
    }

    private suspend fun executeJsonGet(rawUrl: String): String? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return null
        val request = Request.Builder()
            .url(safeUrl)
            .header("Accept", "application/json")
            .header("User-Agent", DEFAULT_STREMIO_USER_AGENT)
            .get()
            .build()
        return try {
            stremioClient.newCall(request).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            AppLogger.w("StremioAddonProvider", "GET failed for $safeUrl", err)
            null
        }
    }

    private suspend fun resolveManifestUrl(): String? {
        val raw = manifestUrlProvider()?.trim() ?: return null
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(raw)?.trimEnd('/') ?: return null
        return if (safe.endsWith("/manifest.json", ignoreCase = true)) {
            safe
        } else {
            "$safe/manifest.json"
        }
    }

    private suspend fun resolveBaseUrl(): String? {
        val manifest = resolveManifestUrl() ?: return null
        return stripManifestSuffix(manifest)
    }

    private data class ParsedStremioStream(
        val index: Int,
        val url: String,
        val mimeType: String,
        val headers: AnimeStreamHeaders,
        val rawRequestHeaders: Map<String, String>,
        val qualityLabel: String,
        val resolutionHeight: Int?,
        val sizeBytes: Long?,
        val displayName: String,
        val languageCode: String?,
        val languageLabel: String?,
        val subtitles: List<ExternalSubtitleTrack>,
        val isDebridUnrestricted: Boolean = false,
    )

    companion object {
        const val PROVIDER_ID = "stremio_addon"
        private const val DEFAULT_STREMIO_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val PEERTUBE_HOST_HINTS = listOf(
            "peertube",
            "framatube",
            "tilvids",
            "tube.kockatoo",
            "makertube",
            "spectra.video",
        )

        private val SAFE_HEADER_NAME_REGEX = Regex("^[A-Za-z0-9-]+$")
        private val FORBIDDEN_HEADER_NAMES = setOf("host", "content-length", "transfer-encoding", "connection")

        internal fun isPeerTubeHost(url: String): Boolean {
            val lower = url.lowercase()
            return PEERTUBE_HOST_HINTS.any { lower.contains(it) }
        }

        fun stripManifestSuffix(rawUrl: String): String? {
            val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)?.trimEnd('/') ?: return null
            return if (safe.endsWith("/manifest.json", ignoreCase = true)) {
                safe.dropLast("/manifest.json".length).trimEnd('/')
            } else {
                safe
            }
        }

        fun normalizeManifestUrl(rawUrl: String?): String? {
            val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)?.trimEnd('/') ?: return null
            return if (safe.endsWith("/manifest.json", ignoreCase = true)) safe else "$safe/manifest.json"
        }

        internal fun sanitizeRawProxyRequestHeaders(raw: Map<String, String>?): Map<String, String> {
            if (raw.isNullOrEmpty()) return emptyMap()
            return buildMap {
                raw.forEach { (k, v) ->
                    val cleanKey = k.trim()
                    val cleanVal = v.trim()
                    if (cleanKey.isNotEmpty() &&
                        cleanVal.isNotEmpty() &&
                        SAFE_HEADER_NAME_REGEX.matches(cleanKey) &&
                        cleanKey.lowercase() !in FORBIDDEN_HEADER_NAMES &&
                        !cleanVal.contains('\r') &&
                        !cleanVal.contains('\n')
                    ) {
                        put(cleanKey, cleanVal)
                    }
                }
            }
        }

        private fun mergeHeadersPreservingRequest(
            rawRequestHeaders: Map<String, String>,
            parsed: AnimeStreamHeaders,
        ): Map<String, String> = buildMap {
            putAll(rawRequestHeaders)
            putAll(parsed.toRequestProperties())
        }

        /**
         * Builds all valid Stremio `(type, id)` query targets for [query] respecting the addon's
         * `manifest.idPrefixes` and `manifest.types`.
         *
         * - Movies: `tt{imdbId}` and `tmdb:{tmdbId}`
         * - Series: `tt{imdbId}:{season}:{episode}` and `tmdb:{tmdbId}:{season}:{episode}`
         * - Anime: `tt{imdbId}:{season}:{episode}`, `kitsu:{kitsuId}:{episode}`, and `mal:{malId}:{episode}`
         */
        fun buildCandidateTargets(
            query: StreamQuery,
            manifest: StremioManifestSummary? = null,
        ): List<StremioStreamTarget> {
            val targets = linkedSetOf<StremioStreamTarget>()
            val imdbId = query.effectiveImdbId
            val tmdbId = query.effectiveTmdbId
            val kitsuId = query.kitsuId?.takeIf { it > 0 }
            val malId = query.malId?.takeIf { it > 0 }
            val season = (query.seasonNumber ?: 1).coerceAtLeast(1)
            val episode = (query.episodeNumber ?: 1).coerceAtLeast(1)

            fun prefixAllowed(prefix: String): Boolean = manifest?.supportsIdPrefix(prefix) ?: true

            if (query.source == MediaSource.ANIME) {
                val animeTypes = buildList {
                    if (manifest == null || manifest.supportsType("series")) add("series")
                    if (manifest != null && manifest.types.any { it.equals("anime", ignoreCase = true) }) {
                        add("anime")
                    }
                }.ifEmpty { listOf("series") }

                if (imdbId != null && prefixAllowed("tt")) {
                    animeTypes.forEach { t -> targets += StremioStreamTarget(t, "$imdbId:$season:$episode") }
                }
                if (kitsuId != null && prefixAllowed("kitsu")) {
                    animeTypes.forEach { t -> targets += StremioStreamTarget(t, "kitsu:$kitsuId:$episode") }
                }
                if (malId != null && prefixAllowed("mal")) {
                    animeTypes.forEach { t -> targets += StremioStreamTarget(t, "mal:$malId:$episode") }
                }
            } else if (query.source.isSeries) {
                if (manifest == null || manifest.supportsType("series")) {
                    if (imdbId != null && prefixAllowed("tt")) {
                        targets += StremioStreamTarget("series", "$imdbId:$season:$episode")
                    }
                    if (tmdbId != null && prefixAllowed("tmdb")) {
                        targets += StremioStreamTarget("series", "tmdb:$tmdbId:$season:$episode")
                    }
                    if (kitsuId != null && prefixAllowed("kitsu")) {
                        targets += StremioStreamTarget("series", "kitsu:$kitsuId:$episode")
                    }
                    if (malId != null && prefixAllowed("mal")) {
                        targets += StremioStreamTarget("series", "mal:$malId:$episode")
                    }
                    if (targets.isEmpty()) {
                        val fallbackId = toStremioContentId(query.exactId)
                        if (fallbackId.isNotBlank()) {
                            targets += StremioStreamTarget("series", "$fallbackId:$season:$episode")
                        }
                    }
                }
            } else {
                if (manifest == null || manifest.supportsType("movie")) {
                    if (imdbId != null && prefixAllowed("tt")) {
                        targets += StremioStreamTarget("movie", imdbId)
                    }
                    if (tmdbId != null && prefixAllowed("tmdb")) {
                        targets += StremioStreamTarget("movie", "tmdb:$tmdbId")
                    }
                    if (targets.isEmpty()) {
                        val fallbackId = toStremioContentId(query.exactId)
                        if (fallbackId.isNotBlank()) {
                            targets += StremioStreamTarget("movie", fallbackId)
                        }
                    }
                }
            }

            return targets.toList()
        }

        private fun extractTmdbNumericId(exactId: String): String? {
            val trimmed = exactId.trim()
            return when {
                trimmed.startsWith("tmdb:", ignoreCase = true) ->
                    trimmed.substringAfter(':').trim().takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
                trimmed.all(Char::isDigit) && trimmed.isNotEmpty() -> trimmed
                else -> null
            }
        }

        private fun toStremioContentId(exactId: String): String {
            val trimmed = exactId.trim()
            return when {
                trimmed.startsWith("tt", ignoreCase = true) -> trimmed
                trimmed.startsWith("tmdb:", ignoreCase = true) -> trimmed
                trimmed.startsWith("kitsu:", ignoreCase = true) -> trimmed
                trimmed.startsWith("mal:", ignoreCase = true) -> trimmed
                trimmed.all { it.isDigit() } && trimmed.isNotEmpty() -> "tmdb:$trimmed"
                else -> trimmed
            }
        }

        private fun detectStreamMimeType(url: String): String {
            val lower = url.lowercase()
            return when {
                lower.contains(".m3u8") -> "application/x-mpegURL"
                lower.contains(".mpd") -> "application/dash+xml"
                lower.contains(".mkv") -> "video/x-matroska"
                else -> "video/mp4"
            }
        }

        private fun parseResolutionHeight(text: String): Int? {
            val lower = text.lowercase()
            return when {
                lower.contains("2160") || Regex("""\b4k\b""").containsMatchIn(lower) -> 2160
                lower.contains("1440") -> 1440
                lower.contains("1080") -> 1080
                lower.contains("720") -> 720
                lower.contains("480") -> 480
                lower.contains("360") -> 360
                else -> null
            }
        }

        private fun detectAudioLanguage(text: String): Pair<String, String>? {
            val lower = text.lowercase()
            return when {
                lower.contains("hindi") ||
                    Regex("""\b(hin|hi-in)\b""").containsMatchIn(lower) -> "hi" to "Hindi"
                lower.contains("tamil") -> "ta" to "Tamil"
                lower.contains("telugu") -> "te" to "Telugu"
                lower.contains("malayalam") -> "ml" to "Malayalam"
                lower.contains("kannada") -> "kn" to "Kannada"
                lower.contains("japanese") || Regex("""\b(jpn|jap)\b""").containsMatchIn(lower) -> "ja" to "Japanese"
                lower.contains("korean") -> "ko" to "Korean"
                lower.contains("spanish") -> "es" to "Spanish"
                lower.contains("french") -> "fr" to "French"
                lower.contains("english") || Regex("""\beng\b""").containsMatchIn(lower) -> "en" to "English"
                else -> null
            }
        }
    }
}

/**
 * Adapter bridging any stream-capable [StremioAddonProvider] (Nuvio Streams, WebStreamr, DesiFlix,
 * IndiaStreams, user-added addons) into [AnimeStreamProvider] so [FallbackAnimeStreamCoordinator]
 * resolves anime episodes via `tt{imdbId}:1:{ep}`, `kitsu:{kitsuId}:{ep}`, and `mal:{malId}:{ep}`.
 */
class StremioAnimeStreamProviderAdapter(
    private val stremioProvider: StremioAddonProvider,
    private val titleByAnilistIdProvider: suspend (Int) -> String? = { null },
) : AnimeStreamProvider {

    override val providerId: String
        get() = "stremio_anime_${stremioProvider.providerId}"

    override suspend fun isConfigured(): Boolean = stremioProvider.isConfigured()

    override suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<List<AnimeEpisode>> {
        val count = AnimeIdMappingRepository.findByAnilistId(anilistId)?.knownEpisodeCount
            ?: return ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        val eps = (1..count).map { ep ->
            AnimeEpisode(
                episodeId = "stremio:$anilistId:$ep",
                number = ep,
                title = "Episode $ep",
            )
        }
        return ProviderResult.Success(eps)
    }

    override suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<AnimeResolvedStream> = withContext(Dispatchers.IO) {
        if (anilistId <= 0 || episodeNumber <= 0) {
            return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
        }
        val title = runCatching { titleByAnilistIdProvider(anilistId) }.getOrNull().orEmpty()
        val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
        val query = StreamQuery(
            exactId = anilistId.toString(),
            source = MediaSource.ANIME,
            title = title,
            imdbId = mapping?.imdbId,
            anilistId = anilistId,
            malId = mapping?.malId?.takeIf { it > 0 },
            kitsuId = mapping?.kitsuId,
            seasonNumber = 1,
            episodeNumber = episodeNumber,
        )
        when (val res = stremioProvider.resolveByQuery(query)) {
            is PlaybackResolutionResult.Success -> {
                val pb = res.playback
                val sources = pb.availableQualities.map { q ->
                    AnimeStreamQualitySource(
                        url = q.streamUrl,
                        quality = q.label,
                        isM3u8 = q.mimeType.contains("mpegurl", ignoreCase = true) ||
                            q.streamUrl.contains(".m3u8", ignoreCase = true),
                    )
                }.ifEmpty {
                    listOf(
                        AnimeStreamQualitySource(
                            url = pb.streamUrl,
                            quality = "Auto",
                            isM3u8 = pb.mimeType.contains("mpegurl", ignoreCase = true) ||
                                pb.streamUrl.contains(".m3u8", ignoreCase = true),
                        ),
                    )
                }
                val subs = pb.externalSubtitles.map { sub ->
                    AnimeSubtitleTrack(
                        url = sub.url,
                        lang = sub.language ?: "en",
                        label = sub.label,
                        mimeType = sub.mimeType,
                    )
                }
                val mergedHeaders = AnimeStreamHeaders.fromRawMap(pb.effectiveHeadersMap())
                ProviderResult.Success(
                    AnimeResolvedStream(
                        anilistId = anilistId,
                        episodeNumber = episodeNumber,
                        episodeId = episodeId,
                        audioTrack = audioTrack,
                        providerId = providerId,
                        primaryUrl = pb.streamUrl,
                        sources = sources,
                        subtitles = subs,
                        headers = mergedHeaders,
                        audioLanguages = pb.audioLanguages,
                    ),
                )
            }

            is PlaybackResolutionResult.Failure -> {
                val mappedReason = when (res.reason) {
                    PlaybackErrorReason.ANTI_BOT_OR_BLOCKED -> AnimeErrorReason.RATE_LIMITED
                    PlaybackErrorReason.NETWORK_ERROR -> AnimeErrorReason.NETWORK_ERROR
                    PlaybackErrorReason.PROVIDER_UNCONFIGURED -> AnimeErrorReason.PROVIDER_NOT_CONFIGURED
                    else -> AnimeErrorReason.NO_PLAYABLE_STREAM
                }
                ProviderResult.Failure(providerId, mappedReason)
            }
        }
    }

    override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult {
        val start = System.currentTimeMillis()
        val manifest = runCatching { stremioProvider.fetchManifest(forceRefresh = true) }.getOrNull()
        val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
        return if (manifest != null) {
            ProviderHealthResult(
                providerId = providerId,
                isHealthy = true,
                statusReason = ProviderHealthStatus.CONNECTED,
                latencyMs = latency,
            )
        } else {
            ProviderHealthResult(
                providerId = providerId,
                isHealthy = false,
                statusReason = ProviderHealthStatus.UNREACHABLE,
                latencyMs = latency,
            )
        }
    }
}
