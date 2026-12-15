package com.example.data.remote.provider

import com.example.anime.data.remote.config.ResolvedProviderEndpoint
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Direct on-device Movie & TV Series stream resolver keyed strictly by IMDb (`tt...`) or TMDB
 * numeric ID (+ season/episode for TV series), using OmniStream's shared DoH [OkHttpClient]
 * with zero API keys or external backend servers.
 *
 * Resolution strategy:
 * 1. Builds direct embed URLs for the configured host (`vidsrc.cc`, `vidsrc.xyz`, etc.) using
 *    both IMDb and TMDB identifiers when present.
 * 2. Inspects the embed HTML/JSON directly for:
 *    - JSON `sources` / `tracks` / `subtitles` arrays (including `.m3u8`, `.mp4`, `.mpd`, `.vtt`, `.srt`)
 *    - Dean Edwards packed JS (`eval(function(p,a,c,k,e,d)...)`) via [JsPackerUnpacker]
 *    - Base64 `atob(...)` obfuscated URLs
 * 3. Follows up to 2 hops of nested `<iframe>` (`src` / `data-src`) and server-switch `data-hash` /
 *    `data-src` links, delegating common video host embeds (Streamwish, Vidhide, Filemoon,
 *    Mp4upload, Kwix/Pahe, MegaCloud) to [EmbedStreamExtractorRegistry] while preserving
 *    per-stream `Referer`, `Origin`, and `User-Agent` headers.
 */
class DirectEmbedMovieSeriesExtractor(
    private val endpoint: ResolvedProviderEndpoint,
    private val httpClient: OkHttpClient,
) : StreamProvider, MediaStreamProvider {

    private val boundedClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(6_000L, TimeUnit.MILLISECONDS)
        .readTimeout(10_000L, TimeUnit.MILLISECONDS)
        .callTimeout(10_000L, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    override val providerId: String = endpoint.id
    override val displayName: String = endpoint.name?.takeIf { it.isNotBlank() } ?: endpoint.id
    override val supportsHindiAudio: Boolean = endpoint.languages.any { it.equals("hi", ignoreCase = true) }

    override suspend fun isEnabled(): Boolean =
        UrlSecurity.sanitizeConfiguredProviderUrlOrNull(endpoint.baseUrl) != null &&
            !StreamContentFilter.isBlockedAddonEndpoint(endpoint.id, endpoint.baseUrl)

    override suspend fun isConfigured(): Boolean = isEnabled()

    override suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate> = withContext(Dispatchers.IO) {
        if (!isEnabled()) return@withContext emptyList()
        if (query.source == MediaSource.ANIME) return@withContext emptyList()

        val safeBase = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.baseUrl)?.trimEnd('/')
            ?: return@withContext emptyList()
        val isSeries = query.source.isSeries
        val season = (query.seasonNumber ?: 1).coerceAtLeast(1)
        val episode = (query.episodeNumber ?: 1).coerceAtLeast(1)

        val embedUrls = buildEmbedEntryUrls(
            baseUrl = safeBase,
            imdbId = query.effectiveImdbId,
            tmdbId = query.effectiveTmdbId,
            isSeries = isSeries,
            season = season,
            episode = episode,
        )
        if (embedUrls.isEmpty()) return@withContext emptyList()

        val userAgent = endpoint.headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?: EmbedStreamExtractorRegistry.DEFAULT_BROWSER_UA
        val rootReferer = endpoint.headers.entries
            .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
            ?.value
            ?: "$safeBase/"

        val collected = mutableListOf<StreamCandidate>()
        for (entryUrl in embedUrls) {
            val found = extractRecursive(
                targetUrl = entryUrl,
                referer = rootReferer,
                userAgent = userAgent,
                depth = 0,
            )
            collected += found
            if (collected.size >= MAX_CANDIDATES) break
        }

        ProviderManager.filterAndRankCandidates(
            candidates = collected,
            preferredAudioLanguage = query.preferredAudioLanguage,
        )
    }

    override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
        resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

    override suspend fun resolveEpisodeStream(
        tmdbId: Long,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult =
        resolveEpisodeByExactId(tmdbId.toString(), MediaSource.TMDB_TV, seasonNumber, episodeNumber)

    override suspend fun resolveMovieByExactId(
        exactId: String,
        source: MediaSource,
    ): PlaybackResolutionResult {
        val candidates = resolveStreams(
            StreamQuery(
                exactId = exactId,
                source = source,
                imdbId = exactId.trim().takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = extractNumericTmdbId(exactId),
            ),
        )
        return toPlaybackResult(candidates, exactId, source, null, null)
    }

    override suspend fun resolveEpisodeByExactId(
        exactId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
    ): PlaybackResolutionResult {
        val candidates = resolveStreams(
            StreamQuery(
                exactId = exactId,
                source = source,
                imdbId = exactId.trim().takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = extractNumericTmdbId(exactId),
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            ),
        )
        return toPlaybackResult(candidates, exactId, source, seasonNumber, episodeNumber)
    }

    private suspend fun extractRecursive(
        targetUrl: String,
        referer: String,
        userAgent: String,
        depth: Int,
    ): List<StreamCandidate> {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(targetUrl) ?: return emptyList()
        if (StreamContentFilter.isBlockedAddonHost(safeUrl)) return emptyList()

        val origin = extractOrigin(safeUrl)
        val reqBuilder = Request.Builder()
            .url(safeUrl)
            .header("User-Agent", userAgent)
            .header("Referer", referer.ifBlank { "$origin/" })
            .header("Accept", "text/html,application/json,application/xhtml+xml,*/*;q=0.8")
            .get()
        if (origin.isNotBlank()) {
            reqBuilder.header("Origin", origin)
        }

        val payload = try {
            boundedClient.newCall(reqBuilder.build()).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return@use null
                val finalUrl = resp.request.url.toString()
                val body = resp.body?.string()?.take(512_000).orEmpty()
                if (body.isBlank()) null else (finalUrl to body)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            AppLogger.d("DirectEmbedExtractor", "Fetch failed for $safeUrl: ${err.message}")
            null
        } ?: return emptyList()

        val (finalUrl, body) = payload
        val finalOrigin = extractOrigin(finalUrl)
        val finalReferer = if (finalOrigin.isNotBlank()) "$finalOrigin/" else finalUrl

        val results = mutableListOf<StreamCandidate>()

        // 1. Parse JSON response directly if the endpoint returned JSON (`sources` / `tracks` / `data.source`)
        val trimmed = body.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            results += parseJsonSourcesAndTracks(
                rawJson = trimmed,
                pageReferer = finalReferer,
                pageOrigin = finalOrigin,
                userAgent = userAgent,
            )
            if (results.isNotEmpty()) return results.distinctBy { it.url }
        }

        // 2. Parse embedded JSON objects, packed JS, base64 atob(), and direct .m3u8/.mp4 URLs from HTML
        results += EmbedStreamExtractorRegistry.extractCandidatesFromEmbedHtml(
            html = body,
            embedUrl = finalUrl,
            sourceName = displayName,
            providerId = providerId,
            fallbackLanguages = endpoint.languages,
            userAgent = userAgent,
        )
        results += parseEmbeddedJsonTrackBlocks(
            html = body,
            pageReferer = finalReferer,
            pageOrigin = finalOrigin,
            userAgent = userAgent,
        )

        if (results.isNotEmpty() || depth >= MAX_IFRAME_DEPTH) {
            return results.distinctBy { it.url }
        }

        // 3. Follow nested iframe `src` / `data-src` or player server links up to MAX_IFRAME_DEPTH
        val nestedUrls = extractNestedEmbedUrls(body, finalUrl)
        for (nested in nestedUrls.take(MAX_NESTED_EMBEDS)) {
            val hostLabel = EmbedStreamExtractorRegistry.classifyEmbedHost(nested)
            val fromNested = if (hostLabel != "Embed") {
                EmbedStreamExtractorRegistry.extractFromEmbed(
                    httpClient = httpClient,
                    embedUrl = nested,
                    parentReferer = finalReferer,
                    sourceName = displayName,
                    providerId = providerId,
                    fallbackLanguages = endpoint.languages,
                    extraHeaders = mapOf("User-Agent" to userAgent),
                )
            } else {
                extractRecursive(
                    targetUrl = nested,
                    referer = finalReferer,
                    userAgent = userAgent,
                    depth = depth + 1,
                )
            }
            results += fromNested
            if (results.size >= MAX_CANDIDATES) break
        }

        return results.distinctBy { it.url }
    }

    internal fun parseJsonSourcesAndTracks(
        rawJson: String,
        pageReferer: String,
        pageOrigin: String,
        userAgent: String,
    ): List<StreamCandidate> {
        val root = runCatching {
            if (rawJson.startsWith("[")) JSONObject().put("sources", JSONArray(rawJson)) else JSONObject(rawJson)
        }.getOrNull() ?: return emptyList()

        val dataObj = root.optJSONObject("data") ?: root
        val subs = parseTracksArray(
            dataObj.optJSONArray("tracks")
                ?: dataObj.optJSONArray("subtitles")
                ?: root.optJSONArray("tracks")
                ?: root.optJSONArray("subtitles"),
        )
        val headers = buildMap {
            put("Referer", pageReferer)
            if (pageOrigin.isNotBlank()) put("Origin", pageOrigin)
            put("User-Agent", userAgent)
        }

        val out = mutableListOf<StreamCandidate>()

        fun addSourceCandidate(rawUrl: String?, label: String? = null, lang: String? = null) {
            val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl?.replace("\\/", "/")) ?: return
            if (StreamContentFilter.isBlockedAddonHost(safe)) return
            val combined = listOfNotNull(label, lang, safe).joinToString(" ")
            val height = StreamLanguageDetector.parseResolutionHeight(combined)
            val quality = height?.let { if (it >= 2160) "4K" else "${it}p" }
                ?: label?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (safe.contains(".m3u8", true)) "HLS Auto" else "HD"
            val langs = StreamLanguageDetector.detectLanguages(combined, endpoint.languages)
            out += StreamCandidate(
                url = safe,
                quality = quality,
                resolutionHeight = height,
                audioLanguages = langs,
                subtitles = subs,
                headers = headers,
                sourceName = displayName,
                isDirectPlayable = true,
                mimeType = StreamCandidate.inferMimeTypeFromUrl(safe),
                providerId = providerId,
            )
        }

        val sourcesArr = dataObj.optJSONArray("sources") ?: root.optJSONArray("sources")
        if (sourcesArr != null) {
            for (i in 0 until sourcesArr.length()) {
                val entry = sourcesArr.optJSONObject(i)
                if (entry != null) {
                    val u = entry.optString("file").ifBlank {
                        entry.optString("url").ifBlank { entry.optString("src") }
                    }
                    val label = entry.optString("label").ifBlank { entry.optString("quality") }
                    val lang = entry.optString("lang").ifBlank { entry.optString("language") }
                    addSourceCandidate(u, label, lang)
                } else {
                    addSourceCandidate(sourcesArr.optString(i))
                }
            }
        }

        // Direct top-level `source` / `file` / `url` fields
        listOf("source", "file", "url", "hls", "stream").forEach { key ->
            val candidateUrl = dataObj.optString(key).ifBlank { root.optString(key) }
            if (candidateUrl.startsWith("http", ignoreCase = true)) {
                addSourceCandidate(candidateUrl)
            }
        }

        return out.distinctBy { it.url }
    }

    private fun parseEmbeddedJsonTrackBlocks(
        html: String,
        pageReferer: String,
        pageOrigin: String,
        userAgent: String,
    ): List<StreamCandidate> {
        val sourcesMatch = EMBEDDED_SOURCES_ARRAY_REGEX.find(html) ?: return emptyList()
        val arrayJson = sourcesMatch.groupValues[1]
            .replace("'", "\"")
            .replace(Regex("""(\w+)\s*:"""), "\"$1\":")
        return parseJsonSourcesAndTracks(
            rawJson = """{"sources":$arrayJson}""",
            pageReferer = pageReferer,
            pageOrigin = pageOrigin,
            userAgent = userAgent,
        )
    }

    private fun parseTracksArray(tracks: JSONArray?): List<ExternalSubtitleTrack> {
        if (tracks == null) return emptyList()
        val subs = linkedMapOf<String, ExternalSubtitleTrack>()
        for (i in 0 until tracks.length()) {
            val obj = tracks.optJSONObject(i) ?: continue
            val kind = obj.optString("kind").lowercase()
            if (kind.isNotEmpty() && kind != "captions" && kind != "subtitles") continue
            val rawUrl = obj.optString("file").ifBlank { obj.optString("url").ifBlank { obj.optString("src") } }
            val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl.replace("\\/", "/")) ?: continue
            val label = obj.optString("label").ifBlank { obj.optString("lang").ifBlank { "English" } }
            val langCode = obj.optString("srclang").ifBlank {
                if (label.contains("hin", true)) "hi" else "en"
            }
            subs.putIfAbsent(
                safe,
                ExternalSubtitleTrack(
                    label = label,
                    url = safe,
                    mimeType = if (safe.contains(".srt", true)) "application/x-subrip" else "text/vtt",
                    language = langCode.lowercase().take(3),
                ),
            )
        }
        return subs.values.toList()
    }

    private fun extractNestedEmbedUrls(html: String, pageUrl: String): List<String> {
        val found = linkedSetOf<String>()
        val baseUri = runCatching { URI(pageUrl) }.getOrNull()
        IFRAME_SRC_REGEX.findAll(html).forEach { match ->
            val raw = match.groupValues[1].trim()
            if (raw.isEmpty() || raw.startsWith("about:") || raw.startsWith("javascript:")) return@forEach
            val resolved = resolveUrl(baseUri, raw) ?: return@forEach
            if (resolved != pageUrl && !StreamContentFilter.isBlockedAddonHost(resolved)) {
                found += resolved
            }
        }
        return found.toList()
    }

    private fun toPlaybackResult(
        candidates: List<StreamCandidate>,
        exactId: String,
        source: MediaSource,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): PlaybackResolutionResult {
        if (candidates.isEmpty()) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }
        val primary = candidates.first()
        val primaryHeaders = AnimeStreamHeaders.fromRawMap(primary.headers)
        val qualities = candidates.map { c ->
            StreamQualityOption(
                label = c.quality,
                resolutionHeight = c.resolutionHeight,
                streamUrl = c.url,
                mimeType = c.mimeType,
                sizeBytes = c.sizeBytes,
                headers = AnimeStreamHeaders.fromRawMap(c.headers),
                requestHeaders = c.headers,
            )
        }
        val audioVariants = candidates.mapIndexedNotNull { idx, c ->
            val lang = c.audioLanguages.firstOrNull() ?: return@mapIndexedNotNull null
            StreamAudioVariant(
                id = "${providerId}_${lang.lowercase()}_$idx",
                label = lang,
                languageCode = lang.take(2).lowercase(),
                streamUrl = c.url,
                mimeType = c.mimeType,
                headers = AnimeStreamHeaders.fromRawMap(c.headers),
                subtitles = c.subtitles,
                requestHeaders = c.headers,
            )
        }.distinctBy { it.label.lowercase() }

        return PlaybackResolutionResult.Success(
            ResolvedPlayback(
                exactId = exactId,
                source = source,
                title = exactId,
                streamUrl = primary.url,
                mimeType = primary.mimeType,
                durationSeconds = null,
                isLive = false,
                externalSubtitles = candidates.flatMap { it.subtitles }.distinctBy { it.url },
                headers = primaryHeaders,
                requestHeaders = primary.headers,
                providerId = providerId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                fromCache = false,
                availableAudioVariants = audioVariants,
                activeAudioVariantId = audioVariants.firstOrNull { it.streamUrl == primary.url }?.id,
                availableQualities = qualities,
                audioLanguages = primary.audioLanguages,
            ),
        )
    }

    companion object {
        private const val MAX_IFRAME_DEPTH = 2
        private const val MAX_NESTED_EMBEDS = 4
        private const val MAX_CANDIDATES = 4

        private val IFRAME_SRC_REGEX = Regex(
            """<iframe[^>]+(?:src|data-src)\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        private val EMBEDDED_SOURCES_ARRAY_REGEX = Regex(
            """["']?sources["']?\s*:\s*(\[[\s\S]{10,4000}?\])""",
            RegexOption.IGNORE_CASE,
        )

        internal fun buildEmbedEntryUrls(
            baseUrl: String,
            imdbId: String?,
            tmdbId: String?,
            isSeries: Boolean,
            season: Int,
            episode: Int,
        ): List<String> {
            val cleanBase = baseUrl.trimEnd('/')
            val lower = cleanBase.lowercase()
            val urls = linkedSetOf<String>()
            val isV2Host = lower.contains("vidsrc.cc")

            if (isSeries) {
                if (!imdbId.isNullOrBlank()) {
                    if (isV2Host) {
                        urls += "$cleanBase/v2/embed/tv/$imdbId/$season/$episode"
                    } else {
                        urls += "$cleanBase/embed/tv?imdb=$imdbId&season=$season&episode=$episode"
                        urls += "$cleanBase/embed/tv/$imdbId/$season/$episode"
                    }
                }
                if (!tmdbId.isNullOrBlank()) {
                    if (isV2Host) {
                        urls += "$cleanBase/v2/embed/tv/$tmdbId/$season/$episode"
                    } else {
                        urls += "$cleanBase/embed/tv?tmdb=$tmdbId&season=$season&episode=$episode"
                        urls += "$cleanBase/embed/tv/$tmdbId/$season/$episode"
                    }
                }
            } else {
                if (!imdbId.isNullOrBlank()) {
                    if (isV2Host) {
                        urls += "$cleanBase/v2/embed/movie/$imdbId"
                    } else {
                        urls += "$cleanBase/embed/movie?imdb=$imdbId"
                        urls += "$cleanBase/embed/movie/$imdbId"
                    }
                }
                if (!tmdbId.isNullOrBlank()) {
                    if (isV2Host) {
                        urls += "$cleanBase/v2/embed/movie/$tmdbId"
                    } else {
                        urls += "$cleanBase/embed/movie?tmdb=$tmdbId"
                        urls += "$cleanBase/embed/movie/$tmdbId"
                    }
                }
            }
            return urls.toList()
        }

        private fun extractNumericTmdbId(exactId: String): String? {
            val trimmed = exactId.trim()
            return when {
                trimmed.startsWith("tmdb:", ignoreCase = true) ->
                    trimmed.substringAfter(':').trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                trimmed.isNotEmpty() && trimmed.all(Char::isDigit) -> trimmed
                else -> null
            }
        }

        private fun resolveUrl(baseUri: URI?, raw: String): String? {
            val candidate = when {
                raw.startsWith("https://", ignoreCase = true) -> raw
                raw.startsWith("http://", ignoreCase = true) -> "https://${raw.removePrefix("http://")}"
                raw.startsWith("//") -> "https:$raw"
                baseUri != null -> runCatching { baseUri.resolve(raw).toString() }.getOrNull()
                else -> null
            } ?: return null
            return UrlSecurity.sanitizeHttpsUrlOrNull(candidate)
        }

        private fun extractOrigin(url: String): String = runCatching {
            val uri = URI(url)
            val scheme = uri.scheme ?: "https"
            val host = uri.host ?: return ""
            val port = if (uri.port > 0 && uri.port != 443 && uri.port != 80) ":${uri.port}" else ""
            "$scheme://$host$port"
        }.getOrDefault("")
    }
}
