package com.example.data.remote.provider

import com.example.anime.domain.model.AnimeStreamHeaders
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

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
)

/**
 * Stremio-compatible Addon protocol client implementing [MediaStreamProvider] for [StreamOrchestrator],
 * plus `/manifest.json`, `/catalog`, `/meta`, `/stream`, and `/subtitles` parsing.
 *
 * Supports:
 * - Standard Stremio HTTPS `manifest.json` URLs (configured via Settings or `providers.json`)
 * - Direct HTTPS streams (`stream.url` for HLS `.m3u8`, DASH `.mpd`, or progressive MP4)
 * - Per-stream HTTP headers via `behaviorHints.proxyHeaders.request` (Referer, Origin, User-Agent, Cookie, custom)
 * - Automatic extraction of multi-quality variants (`4K`/`1080p`/`720p`/`480p`/`360p`) and dub variants
 * - Strictly ignores non-HTTPS URLs and torrent/infoHash-only entries.
 */
class StremioAddonProvider(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val manifestUrlProvider: suspend () -> String?,
    override val providerId: String = PROVIDER_ID,
    private val debridUnrestrictor: DebridUnrestrictor? = null,
) : MediaStreamProvider {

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
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        if (cleanId.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val baseUrl = resolveBaseUrl()
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)

        val stremioId = toStremioContentId(cleanId)
        val encodedId = URLEncoder.encode(stremioId, "UTF-8").replace("%3A", ":")
        fetchAndParseStreams(
            requestUrl = "$baseUrl/stream/movie/$encodedId.json",
            exactId = cleanId,
            source = source,
            seasonNumber = null,
            episodeNumber = null,
        )
    }

    override suspend fun resolveEpisodeByExactId(
        exactId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        if (cleanId.isEmpty() || seasonNumber <= 0 || episodeNumber <= 0) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val baseUrl = resolveBaseUrl()
            ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)

        val stremioId = "${toStremioContentId(cleanId)}:$seasonNumber:$episodeNumber"
        val encodedId = URLEncoder.encode(stremioId, "UTF-8").replace("%3A", ":")
        fetchAndParseStreams(
            requestUrl = "$baseUrl/stream/series/$encodedId.json",
            exactId = cleanId,
            source = source,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
    }

    private suspend fun fetchAndParseStreams(
        requestUrl: String,
        exactId: String,
        source: MediaSource,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): PlaybackResolutionResult {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(requestUrl)
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM)
        val request = Request.Builder()
            .url(safeUrl)
            .header("Accept", "application/json")
            .get()
            .build()

        return try {
            val responseBody = httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("StremioAddonProvider", "HTTP ${response.code} for $safeUrl")
                    return when (response.code) {
                        403, 429 -> PlaybackResolutionResult.Failure(PlaybackErrorReason.ANTI_BOT_OR_BLOCKED)
                        404, 410 -> PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
                        else -> PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
                    }
                }
                response.body?.string().orEmpty()
            }
            if (responseBody.isBlank()) {
                return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            }
            parseStreamsResponseSuspend(
                body = responseBody,
                exactId = exactId,
                source = source,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            )
        } catch (e: Exception) {
            AppLogger.w("StremioAddonProvider", "Stream request failed for $safeUrl", e)
            PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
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
        val dto = runCatching { streamsAdapter.fromJson(body) }.getOrNull()
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

        val rawStreams = dto.streams.orEmpty()
        if (rawStreams.isEmpty()) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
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
            val combinedText = listOfNotNull(entry.name, entry.title, entry.description).joinToString(" ")
            val metadataDurationSec = StreamContentFilter.parseDurationSecondsFromMetadata(combinedText)
            if (StreamContentFilter.isPlaceholderDuration(
                    actualDurationSeconds = metadataDurationSec,
                    expectedDurationSeconds = if (source.isMovie) 3_600L else 1_200L,
                    isLive = source.isLive,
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
            val headers = AnimeStreamHeaders.fromRawMap(entry.behaviorHints?.proxyHeaders?.request)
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
            }.sortedByDescending { it.third.third } // Rank 4K (2160) -> 1440 -> 1080 -> 720 first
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
            return PlaybackResolutionResult.Failure(
                if (hadAnyHttpUrl) PlaybackErrorReason.NON_HTTPS_STREAM else PlaybackErrorReason.NO_PLAYABLE_STREAM,
            )
        }

        // Rank 4K (2160p) Debrid & direct streams first, then adaptive HLS/DASH, then highest resolution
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
                StreamQualityOption(
                    label = s.qualityLabel,
                    resolutionHeight = s.resolutionHeight,
                    streamUrl = s.url,
                    mimeType = s.mimeType,
                    sizeBytes = s.sizeBytes,
                    headers = s.headers,
                    requestHeaders = s.headers.toRequestProperties(),
                )
            }

        val audioVariants = parsed
            .filter { it.languageCode != null && it.languageLabel != null }
            .distinctBy { it.languageCode }
            .map { s ->
                StreamAudioVariant(
                    id = "stremio_${s.languageCode}_${s.index}",
                    label = s.languageLabel!!,
                    languageCode = s.languageCode,
                    streamUrl = s.url,
                    mimeType = s.mimeType,
                    headers = s.headers,
                    subtitles = s.subtitles,
                    requestHeaders = s.headers.toRequestProperties(),
                )
            }

        val mergedSubtitles = (primary.subtitles + parsed.flatMap { it.subtitles }).distinctBy { it.url }
        val primaryAudioLanguages = StreamLanguageDetector.detectLanguages(
            listOfNotNull(primary.displayName, primary.languageLabel, primary.languageCode).joinToString(" "),
        )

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
                requestHeaders = primary.headers.toRequestProperties(),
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

    private fun executeJsonGet(rawUrl: String): String? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return null
        val request = Request.Builder()
            .url(safeUrl)
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        }.onFailure { err ->
            AppLogger.w("StremioAddonProvider", "GET failed for $safeUrl", err)
        }.getOrNull()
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

        private val PEERTUBE_HOST_HINTS = listOf(
            "peertube",
            "framatube",
            "tilvids",
            "tube.kockatoo",
            "makertube",
            "spectra.video",
        )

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

        private fun toStremioContentId(exactId: String): String {
            val trimmed = exactId.trim()
            return when {
                trimmed.startsWith("tt", ignoreCase = true) -> trimmed
                trimmed.startsWith("tmdb:", ignoreCase = true) -> trimmed
                trimmed.all { it.isDigit() } -> "tmdb:$trimmed"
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
