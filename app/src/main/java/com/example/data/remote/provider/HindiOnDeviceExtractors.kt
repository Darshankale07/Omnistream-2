package com.example.data.remote.provider

import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.data.remote.config.ResolvedProviderEndpoint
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
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Shared on-device HTML/JSON/iframe media link extractor running purely via the app's
 * DoH-enabled [OkHttpClient]. Extracts direct HTTPS `.m3u8`, `.mpd`, `.mp4`, `.mkv`,
 * standalone `.aac`/`.m4a` Hindi audio tracks, and `.vtt`/`.srt`/`.ass` subtitles while
 * propagating `Referer`, `Origin`, and mobile `User-Agent` headers.
 */
object OnDeviceHtmlStreamExtractor {

    const val MOBILE_USER_AGENT: String =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val DIRECT_STREAM_REGEX = Regex(
        """https://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4|mkv)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val JSON_FILE_URL_REGEX = Regex(
        """"(?:file|url|src|source|hls|stream)"\s*:\s*"(https?:\\?/\\?/[^"]+)"""",
        RegexOption.IGNORE_CASE,
    )
    private val STANDALONE_AUDIO_REGEX = Regex(
        """https://[^\s"'<>\\]+?(?:hindi|hin|hi)[^\s"'<>\\]*?\.(?:aac|m4a|mp3)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val SUBTITLE_URL_REGEX = Regex(
        """https://[^\s"'<>\\]+?\.(?:vtt|srt|ass|ssa)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val IFRAME_SRC_REGEX = Regex(
        """<iframe[^>]+(?:src|data-src)=["'](https?://[^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val ANCHOR_HREF_REGEX = Regex(
        """<a[^>]+href=["'](https?://[^"'#]+)["'][^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    fun extractCandidatesFromHtml(
        html: String,
        pageUrl: String,
        sourceName: String,
        providerId: String,
        defaultLanguages: List<String> = listOf("Hindi"),
        extraContextText: String = "",
        configuredHeaders: Map<String, String> = emptyMap(),
    ): List<StreamCandidate> {
        if (html.isBlank()) return emptyList()
        val origin = extractOrigin(pageUrl)
        val userAgent = configuredHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?: MOBILE_USER_AGENT
        val headers = buildMap {
            put("User-Agent", userAgent)
            UrlSecurity.sanitizeHttpsUrlOrNull(pageUrl)?.let { put("Referer", it) }
            origin?.let { put("Origin", it) }
            configuredHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !containsKey(k)) put(k, v)
            }
        }

        val surfaces = buildList {
            add(html)
            addAll(JsPackerUnpacker.unpackAll(html))
        }

        val urls = linkedSetOf<String>()
        surfaces.forEach { surface ->
            DIRECT_STREAM_REGEX.findAll(surface).forEach { match ->
                UrlSecurity.sanitizeHttpsUrlOrNull(cleanEscapedUrl(match.value))?.let { urls += it }
            }
            JSON_FILE_URL_REGEX.findAll(surface).forEach { match ->
                val raw = cleanEscapedUrl(match.groupValues[1])
                val lower = raw.lowercase()
                if (lower.contains(".m3u8") || lower.contains(".mpd") || lower.contains(".mp4") || lower.contains(".mkv")) {
                    UrlSecurity.sanitizeHttpsUrlOrNull(raw)?.let { urls += it }
                }
            }
        }

        val standaloneHindiAudio = STANDALONE_AUDIO_REGEX.find(html)
            ?.value
            ?.let { UrlSecurity.sanitizeHttpsUrlOrNull(cleanEscapedUrl(it)) }

        val subtitles = SUBTITLE_URL_REGEX.findAll(html)
            .mapNotNull { match ->
                val subUrl = UrlSecurity.sanitizeHttpsUrlOrNull(cleanEscapedUrl(match.value))
                    ?: return@mapNotNull null
                val mime = when {
                    subUrl.lowercase().contains(".ass") || subUrl.lowercase().contains(".ssa") -> "text/x-ssa"
                    subUrl.lowercase().contains(".srt") -> "application/x-subrip"
                    else -> "text/vtt"
                }
                val isHindi = subUrl.contains("hin", ignoreCase = true) || subUrl.contains("hindi", ignoreCase = true)
                ExternalSubtitleTrack(
                    label = if (isHindi) "Hindi" else "English",
                    url = subUrl,
                    mimeType = mime,
                    language = if (isHindi) "hi" else "en",
                )
            }
            .distinctBy { it.url }
            .toList()

        val pageContext = "$extraContextText ${html.take(4096)}"
        return urls
            .filterNot { StreamContentFilter.isBlockedAddonHost(it) }
            .map { streamUrl ->
                val combined = "$streamUrl $pageContext"
                val height = StreamLanguageDetector.parseResolutionHeight(combined)
                val langs = StreamLanguageDetector.detectLanguages(combined, defaultLanguages)
                val quality = height?.let { if (it >= 2160) "4K" else "${it}p" } ?: "HD"
                StreamCandidate(
                    url = streamUrl,
                    quality = quality,
                    resolutionHeight = height,
                    audioLanguages = langs,
                    subtitles = subtitles,
                    headers = headers,
                    sourceName = sourceName,
                    isDirectPlayable = true,
                    mimeType = StreamCandidate.inferMimeTypeFromUrl(streamUrl),
                    standaloneAudioUrl = standaloneHindiAudio,
                    standaloneAudioLanguage = if (standaloneHindiAudio != null) "Hindi" else null,
                    providerId = providerId,
                )
            }
    }

    fun extractIframeUrls(html: String): List<String> =
        IFRAME_SRC_REGEX.findAll(html)
            .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(cleanEscapedUrl(it.groupValues[1])) }
            .filterNot { StreamContentFilter.isBlockedAddonHost(it) }
            .filterNot { url ->
                val lower = url.lowercase()
                lower.contains("youtube.com") || lower.contains("youtu.be") ||
                    lower.contains("googletagmanager") || lower.contains("doubleclick") ||
                    lower.contains("facebook.com") || lower.contains("disqus.com")
            }
            .distinct()
            .take(4)
            .toList()

    suspend fun extractFromIframes(
        httpClient: OkHttpClient,
        html: String,
        parentUrl: String,
        sourceName: String,
        providerId: String,
        fallbackLanguages: List<String>,
        configuredHeaders: Map<String, String> = emptyMap(),
        extraContextText: String = "",
    ): List<StreamCandidate> {
        val out = mutableListOf<StreamCandidate>()
        for (iframeUrl in extractIframeUrls(html).take(3)) {
            val embedExtracted = EmbedStreamExtractorRegistry.extractFromEmbed(
                httpClient = httpClient,
                embedUrl = iframeUrl,
                parentReferer = parentUrl,
                sourceName = sourceName,
                providerId = providerId,
                fallbackLanguages = fallbackLanguages,
                extraHeaders = configuredHeaders,
            )
            if (embedExtracted.isNotEmpty()) {
                out += embedExtracted
                continue
            }
            val iframeHtml = fetchHtml(httpClient, iframeUrl, referer = parentUrl, extraHeaders = configuredHeaders)
                ?: continue
            out += extractCandidatesFromHtml(
                html = iframeHtml,
                pageUrl = iframeUrl,
                sourceName = sourceName,
                providerId = providerId,
                defaultLanguages = fallbackLanguages,
                extraContextText = extraContextText,
                configuredHeaders = configuredHeaders,
            )
        }
        return out.distinctBy { it.url }
    }

    suspend fun findBestMatchingWpJsonPostUrl(
        httpClient: OkHttpClient,
        baseUrl: String,
        queryTitle: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String? {
        val encoded = URLEncoder.encode(queryTitle.trim(), "UTF-8")
        val wpUrl = "${baseUrl.trimEnd('/')}/wp-json/wp/v2/posts?search=$encoded&per_page=5&_fields=link,title"
        val json = fetchHtml(httpClient, wpUrl, referer = "${baseUrl.trimEnd('/')}/", extraHeaders = extraHeaders)
            ?: return null
        val arr = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return null
        val tokens = queryTitle.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
        var bestLink: String? = null
        var bestScore = -1
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val link = UrlSecurity.sanitizeHttpsUrlOrNull(item.optString("link")) ?: continue
            val renderedTitle = item.optJSONObject("title")?.optString("rendered").orEmpty()
            val combined = "$link $renderedTitle".lowercase()
            val score = tokens.count { combined.contains(it) }
            if (score > bestScore && score >= tokens.size.coerceAtMost(2).coerceAtLeast(1)) {
                bestScore = score
                bestLink = link
            }
        }
        return bestLink
    }

    fun findBestMatchingPageLink(
        searchHtml: String,
        queryTitle: String,
        baseHost: String,
    ): String? {
        val tokens = queryTitle.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 }
        if (tokens.isEmpty()) return null

        var bestUrl: String? = null
        var bestScore = 0
        ANCHOR_HREF_REGEX.findAll(searchHtml).forEach { match ->
            val href = UrlSecurity.sanitizeHttpsUrlOrNull(match.groupValues[1]) ?: return@forEach
            val anchorText = match.groupValues[2].replace(Regex("<[^>]+>"), " ").lowercase()
            val combined = "$href $anchorText".lowercase()
            if (combined.contains("/category/") || combined.contains("/tag/") || combined.contains("?s=")) {
                return@forEach
            }
            val score = tokens.count { token -> combined.contains(token) } +
                (if (href.contains(baseHost, ignoreCase = true)) 1 else 0) +
                (if (combined.contains("hindi")) 1 else 0)
            if (score > bestScore && score >= tokens.size.coerceAtMost(2)) {
                bestScore = score
                bestUrl = href
            }
        }
        return bestUrl
    }

    fun findEpisodeLinkOnSeriesPage(
        seriesHtml: String,
        episodeNumber: Int,
        seasonNumber: Int? = null,
        baseHost: String = "",
    ): String? {
        if (episodeNumber <= 0) return null
        val epPatterns = buildList {
            if (seasonNumber != null && seasonNumber > 0) {
                add("s${seasonNumber}e$episodeNumber")
                add("${seasonNumber}x$episodeNumber")
                add("season-$seasonNumber-episode-$episodeNumber")
            }
            add("episode-$episodeNumber")
            add("episode/$episodeNumber")
            add("ep-$episodeNumber")
            add("episode $episodeNumber")
        }
        var bestUrl: String? = null
        ANCHOR_HREF_REGEX.findAll(seriesHtml).forEach { match ->
            val href = UrlSecurity.sanitizeHttpsUrlOrNull(match.groupValues[1]) ?: return@forEach
            if (baseHost.isNotBlank() && !href.contains(baseHost, ignoreCase = true)) return@forEach
            val text = match.groupValues[2].replace(Regex("<[^>]+>"), " ")
            val combined = "$href $text".lowercase()
            if (epPatterns.any { combined.contains(it) }) {
                bestUrl = href
                return@forEach
            }
        }
        return bestUrl
    }

    suspend fun fetchHtml(
        httpClient: OkHttpClient,
        url: String,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(url) ?: return null
        if (StreamContentFilter.isBlockedAddonHost(safeUrl)) return null
        val userAgent = extraHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?: MOBILE_USER_AGENT
        val effectiveReferer = referer ?: extraHeaders.entries
            .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
            ?.value
        val builder = Request.Builder()
            .url(safeUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
            .get()
        UrlSecurity.sanitizeHttpsUrlOrNull(effectiveReferer)?.let { ref ->
            builder.header("Referer", ref)
            extractOrigin(ref)?.let { builder.header("Origin", it) }
        }
        extraHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() &&
                !k.equals("User-Agent", true) &&
                !k.equals("Referer", true) &&
                !k.equals("Origin", true)
            ) {
                builder.header(k, v)
            }
        }
        val boundedClient = if (httpClient.callTimeoutMillis in 1..10_000) {
            httpClient
        } else {
            httpClient.newBuilder()
                .connectTimeout(6_000L, TimeUnit.MILLISECONDS)
                .readTimeout(10_000L, TimeUnit.MILLISECONDS)
                .callTimeout(10_000L, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }
        return try {
            boundedClient.newCall(builder.build()).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun cleanEscapedUrl(raw: String): String =
        raw.replace("\\/", "/").replace("&amp;", "&").trim()

    fun extractOrigin(url: String): String? = runCatching {
        val uri = java.net.URI(url)
        val scheme = uri.scheme ?: return null
        val host = uri.host ?: return null
        "$scheme://$host"
    }.getOrNull()
}

/**
 * Modular on-device Hindi Movie & Web Series extractor supporting Bollyflix, VegaMovies,
 * MoviesDrive, HDHub4u, and MultiMovies driven by active domains from `providers.json`.
 * Implements both [StreamProvider] and [MediaStreamProvider] for direct [StreamOrchestrator] integration.
 */
class HindiMovieSiteExtractor(
    private val endpoint: ResolvedProviderEndpoint,
    private val httpClient: OkHttpClient,
    private val titleLookup: suspend (exactId: String, source: MediaSource) -> String? = { id, _ -> id },
) : StreamProvider, MediaStreamProvider {

    override val providerId: String = endpoint.id
    override val displayName: String = endpoint.name ?: endpoint.id
    override val supportsHindiAudio: Boolean = true

    override suspend fun isEnabled(): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl) != null &&
            !StreamContentFilter.isBlockedAddonEndpoint(endpoint.id, endpoint.baseUrl)

    override suspend fun isConfigured(): Boolean = isEnabled()

    override suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl)?.trimEnd('/') ?: return@withContext emptyList()
        val searchTerm = buildString {
            append(query.searchTitle)
            if (query.source.isSeries && query.seasonNumber != null) {
                append(" Season ${query.seasonNumber}")
            }
        }.trim()
        if (searchTerm.isBlank() || searchTerm.startsWith("tt", ignoreCase = true)) {
            return@withContext emptyList()
        }

        val encoded = URLEncoder.encode(searchTerm, "UTF-8")
        val searchPath = (endpoint.searchPath ?: "/?s={query}").replace("{query}", encoded)
        val searchUrl = if (searchPath.startsWith("https://")) searchPath else "$baseUrl$searchPath"

        val baseHost = runCatching { java.net.URI(baseUrl).host.orEmpty() }.getOrDefault("")
        val searchHtml = OnDeviceHtmlStreamExtractor.fetchHtml(
            httpClient = httpClient,
            url = searchUrl,
            referer = "$baseUrl/",
            extraHeaders = endpoint.headers,
        )
        val detailUrl = searchHtml?.let {
            OnDeviceHtmlStreamExtractor.findBestMatchingPageLink(it, query.searchTitle, baseHost)
        } ?: OnDeviceHtmlStreamExtractor.findBestMatchingWpJsonPostUrl(
            httpClient = httpClient,
            baseUrl = baseUrl,
            queryTitle = query.searchTitle,
            extraHeaders = endpoint.headers,
        ) ?: return@withContext emptyList()

        val initialDetailHtml = OnDeviceHtmlStreamExtractor.fetchHtml(
            httpClient = httpClient,
            url = detailUrl,
            referer = searchUrl,
            extraHeaders = endpoint.headers,
        ) ?: return@withContext emptyList()

        val targetPageUrl: String
        val targetHtml: String
        val epLink = if (query.source.isSeries && query.episodeNumber != null) {
            OnDeviceHtmlStreamExtractor.findEpisodeLinkOnSeriesPage(
                seriesHtml = initialDetailHtml,
                episodeNumber = query.episodeNumber,
                seasonNumber = query.seasonNumber,
                baseHost = baseHost,
            )
        } else {
            null
        }
        if (epLink != null) {
            val fetchedEp = OnDeviceHtmlStreamExtractor.fetchHtml(
                httpClient = httpClient,
                url = epLink,
                referer = detailUrl,
                extraHeaders = endpoint.headers,
            )
            if (fetchedEp != null) {
                targetPageUrl = epLink
                targetHtml = fetchedEp
            } else {
                targetPageUrl = detailUrl
                targetHtml = initialDetailHtml
            }
        } else {
            targetPageUrl = detailUrl
            targetHtml = initialDetailHtml
        }

        val fallbackLangs = endpoint.languages.mapNotNull { StreamLanguageDetector.canonicalLabel(it) }
            .ifEmpty { listOf("Hindi") }
        val direct = OnDeviceHtmlStreamExtractor.extractCandidatesFromHtml(
            html = targetHtml,
            pageUrl = targetPageUrl,
            sourceName = displayName,
            providerId = providerId,
            defaultLanguages = fallbackLangs,
            extraContextText = "$displayName Hindi Dual Audio ${query.searchTitle}",
            configuredHeaders = endpoint.headers,
        )
        if (direct.isNotEmpty()) {
            return@withContext ProviderManager.filterAndRankCandidates(direct, query.preferredAudioLanguage)
        }

        val iframeCandidates = OnDeviceHtmlStreamExtractor.extractFromIframes(
            httpClient = httpClient,
            html = targetHtml,
            parentUrl = targetPageUrl,
            sourceName = displayName,
            providerId = providerId,
            fallbackLanguages = fallbackLangs,
            configuredHeaders = endpoint.headers,
            extraContextText = "$displayName Hindi ${query.searchTitle}",
        )
        ProviderManager.filterAndRankCandidates(iframeCandidates, query.preferredAudioLanguage)
    }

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

    override suspend fun resolveMovieByExactId(
        exactId: String,
        source: MediaSource,
    ): PlaybackResolutionResult {
        val resolvedTitle = runCatching { titleLookup(exactId, source) }.getOrNull().orEmpty()
        if (resolvedTitle.isBlank() || resolvedTitle.startsWith("tt", ignoreCase = true) || resolvedTitle.all { it.isDigit() }) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }
        val candidates = resolveStreams(
            StreamQuery(
                exactId = exactId,
                source = source,
                title = resolvedTitle,
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )
        val playback = candidates.toResolvedPlaybackOrNull(
            exactId = exactId,
            source = source,
            title = resolvedTitle,
            providerId = providerId,
        ) ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        return PlaybackResolutionResult.Success(playback)
    }

    override suspend fun resolveEpisodeByExactId(
        exactId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult {
        val resolvedTitle = runCatching { titleLookup(exactId, source) }.getOrNull().orEmpty()
        if (resolvedTitle.isBlank() || resolvedTitle.startsWith("tt", ignoreCase = true) || resolvedTitle.all { it.isDigit() }) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }
        val candidates = resolveStreams(
            StreamQuery(
                exactId = exactId,
                source = source,
                title = resolvedTitle,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )
        val playback = candidates.toResolvedPlaybackOrNull(
            exactId = exactId,
            source = source,
            title = resolvedTitle,
            providerId = providerId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        ) ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        return PlaybackResolutionResult.Success(playback)
    }
}

/**
 * Modular on-device Hindi-Dubbed Anime extractor supporting AnimeWorldIndia, AnimeDekho,
 * AnimeSalt, and DesiDubAnime driven by active domains from `providers.json`.
 * Implements both [StreamProvider] and [AnimeStreamProvider].
 */
class HindiAnimeSiteExtractor(
    private val endpoint: ResolvedProviderEndpoint,
    private val httpClient: OkHttpClient,
    private val titleByAnilistIdProvider: suspend (Int) -> String? = { id ->
        AnimeIdMappingRepository.findByAnilistId(id)?.canonicalTitle
    },
) : StreamProvider, AnimeStreamProvider {

    override val providerId: String = endpoint.id
    override val displayName: String = endpoint.name ?: endpoint.id
    override val supportsHindiAudio: Boolean = true

    override suspend fun isEnabled(): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl) != null &&
            !StreamContentFilter.isBlockedAddonEndpoint(endpoint.id, endpoint.baseUrl)

    override suspend fun isConfigured(): Boolean = isEnabled()

    override suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<List<AnimeEpisode>> = withContext(Dispatchers.IO) {
        val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
        val title = titleByAnilistIdProvider(anilistId) ?: mapping?.canonicalTitle
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        val count = mapping?.knownEpisodeCount ?: 12
        val eps = (1..count).map { num ->
            AnimeEpisode(
                episodeId = "${providerId}:$anilistId:ep$num",
                number = num,
                title = "$title - Episode $num",
                hasSub = true,
                hasDub = true,
                hasHindiDub = true,
            )
        }
        ProviderResult.Success(eps)
    }

    override suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<AnimeResolvedStream> = withContext(Dispatchers.IO) {
        val title = titleByAnilistIdProvider(anilistId)
            ?: AnimeIdMappingRepository.findByAnilistId(anilistId)?.canonicalTitle
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)

        val pref = when (audioTrack) {
            AnimeAudioTrack.HINDI -> AudioLanguagePreference.HINDI
            AnimeAudioTrack.DUB -> AudioLanguagePreference.ENGLISH
            AnimeAudioTrack.SUB -> AudioLanguagePreference.JAPANESE
        }
        val candidates = resolveStreams(
            StreamQuery(
                exactId = anilistId.toString(),
                source = MediaSource.ANIME,
                title = title,
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                preferredAudioLanguage = pref,
            ),
        )
        val primary = candidates.firstOrNull()
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)

        val headers = AnimeStreamHeaders.fromRawMap(primary.headers)
        val sources = candidates.map { c ->
            AnimeStreamQualitySource(
                url = c.url,
                quality = c.quality,
                isM3u8 = c.mimeType.contains("mpegurl", ignoreCase = true) || c.url.contains(".m3u8", ignoreCase = true),
            )
        }
        val subs = primary.subtitles.map { sub ->
            AnimeSubtitleTrack(
                url = sub.url,
                lang = sub.language ?: "en",
                label = sub.label,
                mimeType = sub.mimeType,
            )
        }
        ProviderResult.Success(
            data = AnimeResolvedStream(
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                episodeId = episodeId.ifBlank { "${providerId}:$anilistId:ep$episodeNumber" },
                audioTrack = audioTrack,
                providerId = providerId,
                primaryUrl = primary.url,
                sources = sources,
                subtitles = subs,
                headers = headers,
                standaloneAudioUrl = primary.standaloneAudioUrl,
                standaloneAudioLanguage = primary.standaloneAudioLanguage,
                audioLanguages = primary.audioLanguages,
            ),
        )
    }

    override suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl)?.trimEnd('/') ?: return@withContext emptyList()
        val title = query.searchTitle
        if (title.isBlank() || title.all { it.isDigit() }) return@withContext emptyList()

        val encoded = URLEncoder.encode(title, "UTF-8")
        val searchPath = (endpoint.searchPath ?: "/?s={query}").replace("{query}", encoded)
        val searchUrl = if (searchPath.startsWith("https://")) searchPath else "$baseUrl$searchPath"

        val baseHost = runCatching { java.net.URI(baseUrl).host.orEmpty() }.getOrDefault("")
        val searchHtml = OnDeviceHtmlStreamExtractor.fetchHtml(
            httpClient = httpClient,
            url = searchUrl,
            referer = "$baseUrl/",
            extraHeaders = endpoint.headers,
        )
        val showUrl = searchHtml?.let {
            OnDeviceHtmlStreamExtractor.findBestMatchingPageLink(it, title, baseHost)
        } ?: OnDeviceHtmlStreamExtractor.findBestMatchingWpJsonPostUrl(
            httpClient = httpClient,
            baseUrl = baseUrl,
            queryTitle = title,
            extraHeaders = endpoint.headers,
        ) ?: return@withContext emptyList()

        val showHtml = OnDeviceHtmlStreamExtractor.fetchHtml(
            httpClient = httpClient,
            url = showUrl,
            referer = searchUrl,
            extraHeaders = endpoint.headers,
        ) ?: return@withContext emptyList()

        val epNumber = query.episodeNumber ?: 1
        val episodeLink = OnDeviceHtmlStreamExtractor.findEpisodeLinkOnSeriesPage(
            seriesHtml = showHtml,
            episodeNumber = epNumber,
            seasonNumber = query.seasonNumber,
            baseHost = baseHost,
        )
        val targetUrl = episodeLink ?: showUrl
        val targetHtml = if (episodeLink != null) {
            OnDeviceHtmlStreamExtractor.fetchHtml(
                httpClient = httpClient,
                url = episodeLink,
                referer = showUrl,
                extraHeaders = endpoint.headers,
            ) ?: showHtml
        } else {
            showHtml
        }

        val fallbackLangs = endpoint.languages.mapNotNull { StreamLanguageDetector.canonicalLabel(it) }
            .ifEmpty { listOf("Hindi", "Dual Audio") }
        val direct = OnDeviceHtmlStreamExtractor.extractCandidatesFromHtml(
            html = targetHtml,
            pageUrl = targetUrl,
            sourceName = displayName,
            providerId = providerId,
            defaultLanguages = fallbackLangs,
            extraContextText = "$displayName Hindi Dub $title",
            configuredHeaders = endpoint.headers,
        )
        if (direct.isNotEmpty()) {
            return@withContext ProviderManager.filterAndRankCandidates(direct, query.preferredAudioLanguage)
        }

        val iframeResults = OnDeviceHtmlStreamExtractor.extractFromIframes(
            httpClient = httpClient,
            html = targetHtml,
            parentUrl = targetUrl,
            sourceName = displayName,
            providerId = providerId,
            fallbackLanguages = fallbackLangs,
            configuredHeaders = endpoint.headers,
            extraContextText = "$displayName Hindi Dub $title",
        )
        ProviderManager.filterAndRankCandidates(iframeResults, query.preferredAudioLanguage)
    }

    override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult = withContext(Dispatchers.IO) {
        val target = UrlSecurity.sanitizeHttpsUrlOrNull(overrideBaseUrl ?: endpoint.baseUrl)
            ?: return@withContext ProviderHealthResult(providerId, false, statusReason = ProviderHealthStatus.NOT_CONFIGURED)
        val start = System.currentTimeMillis()
        val ok = OnDeviceHtmlStreamExtractor.fetchHtml(httpClient, target, extraHeaders = endpoint.headers) != null
        ProviderHealthResult(
            providerId = providerId,
            isHealthy = ok,
            latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
            statusReason = if (ok) ProviderHealthStatus.CONNECTED else ProviderHealthStatus.UNREACHABLE,
        )
    }
}

/**
 * On-device Sub / Eng Dub multi-mirror anime extractor supporting:
 * - AllAnime GraphQL/JSON (`allanime_graphql` -> [AllAnimeExtractor])
 * - Consumet-compatible anime APIs (`consumet_anime`)
 * - Direct HTML + iframe embed mirrors (`hianime_hls`, `gogo_anime`) using [EmbedStreamExtractorRegistry]
 *   (Vidhide, Streamwish, Filemoon, Mp4upload, Kwix/Pahe).
 */
class OnDeviceAnimeMirrorProvider(
    private val endpoint: ResolvedProviderEndpoint,
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val titleByAnilistIdProvider: suspend (Int) -> String? = { id ->
        AnimeIdMappingRepository.findByAnilistId(id)?.canonicalTitle
    },
) : StreamProvider, AnimeStreamProvider {

    override val providerId: String = endpoint.id
    override val displayName: String = endpoint.name ?: endpoint.id

    private val consumetSourcesAdapter = moshi.adapter(ConsumetWatchResponseDto::class.java)

    private val isAllAnimeAdapter: Boolean
        get() = endpoint.adapter.equals("allanime_graphql", ignoreCase = true) ||
            endpoint.type.equals("allanime_graphql", ignoreCase = true) ||
            endpoint.baseUrl.contains("allanime", ignoreCase = true)

    private val isConsumetAdapter: Boolean
        get() = endpoint.type.equals("consumet_anime", ignoreCase = true) ||
            endpoint.adapter.equals("consumet_anime", ignoreCase = true)

    override suspend fun isEnabled(): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl) != null &&
            !StreamContentFilter.isBlockedAddonEndpoint(endpoint.id, endpoint.baseUrl)

    override suspend fun isConfigured(): Boolean = isEnabled()

    override suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<List<AnimeEpisode>> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl)?.trimEnd('/')
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.PROVIDER_NOT_CONFIGURED)

        if (isConsumetAdapter) {
            val infoUrl = "$baseUrl/meta/anilist/info/$anilistId?provider=gogoanime"
            val json = OnDeviceHtmlStreamExtractor.fetchHtml(httpClient, infoUrl, extraHeaders = endpoint.headers)
                ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)
            val parsed = parseConsumetEpisodes(json, anilistId)
            return@withContext if (parsed.isNotEmpty()) {
                ProviderResult.Success(parsed)
            } else {
                ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
            }
        }
        if (isAllAnimeAdapter) {
            val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
            val title = titleByAnilistIdProvider(anilistId) ?: mapping?.canonicalTitle
                ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
            val count = mapping?.knownEpisodeCount ?: 12
            val eps = (1..count).map { num ->
                AnimeEpisode(
                    episodeId = "${providerId}:$anilistId:ep$num",
                    number = num,
                    title = "$title - Episode $num",
                    hasSub = true,
                    hasDub = true,
                    hasHindiDub = AnimeIdMappingRepository.hasKnownHindiDub(anilistId),
                )
            }
            return@withContext ProviderResult.Success(eps)
        }
        ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
    }

    override suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<AnimeResolvedStream> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl)?.trimEnd('/')
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.PROVIDER_NOT_CONFIGURED)

        if (isConsumetAdapter) {
            var cleanEpId = episodeId.takeIf { it.isNotBlank() && !it.startsWith("hianime-") && !it.contains(":") }
            if (cleanEpId == null) {
                val infoUrl = "$baseUrl/meta/anilist/info/$anilistId?provider=gogoanime"
                val infoJson = OnDeviceHtmlStreamExtractor.fetchHtml(httpClient, infoUrl, extraHeaders = endpoint.headers)
                if (infoJson != null) {
                    cleanEpId = parseConsumetEpisodes(infoJson, anilistId)
                        .firstOrNull { it.number == episodeNumber }
                        ?.episodeId
                }
            }
            if (cleanEpId == null) {
                return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
            }
            val encodedEpId = URLEncoder.encode(cleanEpId, "UTF-8")
            val watchUrl = "$baseUrl/meta/anilist/watch/$encodedEpId"
            val json = OnDeviceHtmlStreamExtractor.fetchHtml(httpClient, watchUrl, extraHeaders = endpoint.headers)
                ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)
            val dto = runCatching { consumetSourcesAdapter.fromJson(json) }.getOrNull()
                ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)

            val headers = AnimeStreamHeaders.fromRawMap(dto.headers)
            val sources = dto.sources.orEmpty().mapNotNull { src ->
                val safe = UrlSecurity.sanitizeHttpsUrlOrNull(src.url) ?: return@mapNotNull null
                if (StreamContentFilter.isBlockedAddonHost(safe)) return@mapNotNull null
                AnimeStreamQualitySource(
                    url = safe,
                    quality = src.quality ?: "auto",
                    isM3u8 = src.isM3U8 ?: safe.contains(".m3u8", ignoreCase = true),
                )
            }
            val primary = sources.firstOrNull { it.quality.contains("1080", true) }
                ?: sources.firstOrNull { it.quality.contains("default", true) }
                ?: sources.firstOrNull()
                ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)

            val subs = dto.subtitles.orEmpty().mapNotNull { sub ->
                val safe = UrlSecurity.sanitizeHttpsUrlOrNull(sub.url) ?: return@mapNotNull null
                AnimeSubtitleTrack(
                    url = safe,
                    lang = sub.lang?.take(2)?.lowercase() ?: "en",
                    label = sub.lang ?: "English",
                    mimeType = if (safe.contains(".ass", true)) "text/x-ssa" else "text/vtt",
                )
            }
            return@withContext ProviderResult.Success(
                data = AnimeResolvedStream(
                    anilistId = anilistId,
                    episodeNumber = episodeNumber,
                    episodeId = cleanEpId,
                    audioTrack = audioTrack,
                    providerId = providerId,
                    primaryUrl = primary.url,
                    sources = sources,
                    subtitles = subs,
                    headers = headers,
                    audioLanguages = listOf(if (audioTrack == AnimeAudioTrack.DUB) "English" else "Japanese"),
                ),
            )
        }

        val title = titleByAnilistIdProvider(anilistId)
            ?: AnimeIdMappingRepository.findByAnilistId(anilistId)?.canonicalTitle
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
        val candidates = resolveStreams(
            StreamQuery(
                exactId = anilistId.toString(),
                source = MediaSource.ANIME,
                title = title,
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                preferredAudioLanguage = when (audioTrack) {
                    AnimeAudioTrack.HINDI -> AudioLanguagePreference.HINDI
                    AnimeAudioTrack.DUB -> AudioLanguagePreference.ENGLISH
                    AnimeAudioTrack.SUB -> AudioLanguagePreference.JAPANESE
                },
            ),
        )
        val primary = candidates.firstOrNull()
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
        ProviderResult.Success(
            data = AnimeResolvedStream(
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                episodeId = episodeId.ifBlank { "${providerId}:$anilistId:ep$episodeNumber" },
                audioTrack = audioTrack,
                providerId = providerId,
                primaryUrl = primary.url,
                sources = candidates.map {
                    AnimeStreamQualitySource(it.url, it.quality, it.url.contains(".m3u8", true))
                },
                subtitles = primary.subtitles.map {
                    AnimeSubtitleTrack(it.url, it.language ?: "en", it.label, it.mimeType)
                },
                headers = AnimeStreamHeaders.fromRawMap(primary.headers),
                audioLanguages = primary.audioLanguages,
            ),
        )
    }

    override suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl)?.trimEnd('/') ?: return@withContext emptyList()
        val title = query.searchTitle
        if (title.isBlank() || title.all { it.isDigit() }) return@withContext emptyList()

        if (isAllAnimeAdapter) {
            val epNum = query.episodeNumber?.takeIf { it > 0 } ?: 1
            val preferDub = query.preferredAudioLanguage == AudioLanguagePreference.ENGLISH
            val primary = AllAnimeExtractor.resolveEpisodeStreams(
                httpClient = httpClient,
                apiBaseUrl = baseUrl,
                title = title,
                episodeNumber = epNum,
                isDub = preferDub,
                providerId = providerId,
                displayName = displayName,
                configuredHeaders = endpoint.headers,
            )
            val candidates = primary.ifEmpty {
                AllAnimeExtractor.resolveEpisodeStreams(
                    httpClient = httpClient,
                    apiBaseUrl = baseUrl,
                    title = title,
                    episodeNumber = epNum,
                    isDub = !preferDub,
                    providerId = providerId,
                    displayName = displayName,
                    configuredHeaders = endpoint.headers,
                )
            }
            return@withContext ProviderManager.filterAndRankCandidates(candidates, query.preferredAudioLanguage)
        }

        val encoded = URLEncoder.encode(title, "UTF-8")
        val searchPath = (endpoint.searchPath ?: "/search?keyword={query}").replace("{query}", encoded)
        val searchUrl = if (searchPath.startsWith("https://")) searchPath else "$baseUrl$searchPath"
        val searchHtml = OnDeviceHtmlStreamExtractor.fetchHtml(
            httpClient = httpClient,
            url = searchUrl,
            referer = "$baseUrl/",
            extraHeaders = endpoint.headers,
        ) ?: return@withContext emptyList()
        val baseHost = runCatching { java.net.URI(baseUrl).host.orEmpty() }.getOrDefault("")
        val detailUrl = OnDeviceHtmlStreamExtractor.findBestMatchingPageLink(searchHtml, title, baseHost)
            ?: return@withContext emptyList()
        val detailHtml = OnDeviceHtmlStreamExtractor.fetchHtml(
            httpClient = httpClient,
            url = detailUrl,
            referer = searchUrl,
            extraHeaders = endpoint.headers,
        ) ?: return@withContext emptyList()

        val epNumber = query.episodeNumber ?: 1
        val epLink = OnDeviceHtmlStreamExtractor.findEpisodeLinkOnSeriesPage(
            seriesHtml = detailHtml,
            episodeNumber = epNumber,
            seasonNumber = query.seasonNumber,
            baseHost = baseHost,
        )
        val targetUrl = epLink ?: detailUrl
        val targetHtml = if (epLink != null) {
            OnDeviceHtmlStreamExtractor.fetchHtml(
                httpClient = httpClient,
                url = epLink,
                referer = detailUrl,
                extraHeaders = endpoint.headers,
            ) ?: detailHtml
        } else {
            detailHtml
        }

        val direct = OnDeviceHtmlStreamExtractor.extractCandidatesFromHtml(
            html = targetHtml,
            pageUrl = targetUrl,
            sourceName = displayName,
            providerId = providerId,
            defaultLanguages = listOf("Japanese", "English"),
            extraContextText = title,
            configuredHeaders = endpoint.headers,
        )
        if (direct.isNotEmpty()) {
            return@withContext ProviderManager.filterAndRankCandidates(direct, query.preferredAudioLanguage)
        }
        val iframeCandidates = OnDeviceHtmlStreamExtractor.extractFromIframes(
            httpClient = httpClient,
            html = targetHtml,
            parentUrl = targetUrl,
            sourceName = displayName,
            providerId = providerId,
            fallbackLanguages = listOf("Japanese", "English"),
            configuredHeaders = endpoint.headers,
            extraContextText = title,
        )
        ProviderManager.filterAndRankCandidates(iframeCandidates, query.preferredAudioLanguage)
    }

    override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult = withContext(Dispatchers.IO) {
        val target = UrlSecurity.sanitizeHttpsUrlOrNull(overrideBaseUrl ?: endpoint.baseUrl)
            ?: return@withContext ProviderHealthResult(providerId, false, statusReason = ProviderHealthStatus.NOT_CONFIGURED)
        val start = System.currentTimeMillis()
        val ok = OnDeviceHtmlStreamExtractor.fetchHtml(httpClient, target, extraHeaders = endpoint.headers) != null
        ProviderHealthResult(
            providerId = providerId,
            isHealthy = ok,
            latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
            statusReason = if (ok) ProviderHealthStatus.CONNECTED else ProviderHealthStatus.UNREACHABLE,
        )
    }

    private fun parseConsumetEpisodes(json: String, anilistId: Int): List<AnimeEpisode> {
        val regex = Regex(""""id"\s*:\s*"([^"]+)"[^}]*?"number"\s*:\s*(\d+)(?:[^}]*?"title"\s*:\s*"([^"]*)")?""")
        val hasHindi = AnimeIdMappingRepository.hasKnownHindiDub(anilistId)
        return regex.findAll(json).mapNotNull { match ->
            val id = match.groupValues[1].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val num = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            val epTitle = match.groupValues.getOrNull(3)?.trim().orEmpty().ifBlank { "Episode $num" }
            AnimeEpisode(
                episodeId = id,
                number = num,
                title = epTitle,
                hasSub = true,
                hasDub = true,
                hasHindiDub = hasHindi,
            )
        }.distinctBy { it.number }.sortedBy { it.number }.toList()
    }
}

data class ConsumetSourceDto(
    val url: String? = null,
    val quality: String? = null,
    val isM3U8: Boolean? = null,
)

data class ConsumetSubtitleDto(
    val url: String? = null,
    val lang: String? = null,
)

data class ConsumetWatchResponseDto(
    val headers: Map<String, String>? = null,
    val sources: List<ConsumetSourceDto>? = null,
    val subtitles: List<ConsumetSubtitleDto>? = null,
)
