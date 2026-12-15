package com.example.data.remote.provider

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.ExternalSubtitleTrack
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Unpacks standard Dean Edwards `eval(function(p,a,c,k,e,d)...)` packed JavaScript blocks
 * commonly used by HTML5 video embed players (Vidhide, Streamwish, Filemoon, Kwix/Pahe, Mp4upload)
 * to expose direct `.m3u8` / `.mp4` stream URLs without requiring a WebView.
 */
object JsPackerUnpacker {
    private val PACKED_REGEX = Regex(
        """eval\(function\(p,a,c,k,e,[dr]\)\{.*?\}\('((?:\\.|[^'\\])*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'((?:\\.|[^'\\])*)'\.split\('\|'\)""",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    fun unpackAll(htmlOrJs: String): List<String> {
        if (!htmlOrJs.contains("eval(function(p,a,c,k,e,", ignoreCase = false)) return emptyList()
        return PACKED_REGEX.findAll(htmlOrJs).mapNotNull { match ->
            val payload = unescapeJsSingleQuoted(match.groupValues[1])
            val radix = match.groupValues[2].toIntOrNull()?.coerceIn(2, 62) ?: return@mapNotNull null
            val count = match.groupValues[3].toIntOrNull()?.coerceIn(0, 5_000) ?: return@mapNotNull null
            val symtab = unescapeJsSingleQuoted(match.groupValues[4]).split('|')
            unpack(payload, radix, count, symtab)
        }.toList()
    }

    internal fun unpack(payload: String, radix: Int, count: Int, symtab: List<String>): String {
        val lookup = HashMap<String, String>(count)
        for (i in 0 until count) {
            val word = symtab.getOrNull(i).orEmpty()
            if (word.isNotEmpty()) {
                lookup[encodeBase(i, radix)] = word
            }
        }
        return Regex("""\b\w+\b""").replace(payload) { m ->
            lookup[m.value] ?: m.value
        }
    }

    private fun encodeBase(value: Int, radix: Int): String {
        if (value == 0) return "0"
        val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        var n = value
        val sb = StringBuilder()
        while (n > 0) {
            sb.append(alphabet[n % radix])
            n /= radix
        }
        return sb.reverse().toString()
    }

    private fun unescapeJsSingleQuoted(raw: String): String =
        raw.replace("\\'", "'")
            .replace("\\\"", "\"")
            .replace("\\/", "/")
            .replace("\\\\", "\\")
}

/**
 * Shared embed stream extractor registry supporting Vidhide, Streamwish, Filemoon, Mp4upload,
 * Kwix/Pahe, and generic JWPlayer/VideoJS HTML5 iframes, outputting direct `.m3u8` / `.mp4`
 * [StreamCandidate] entries with accurate `Referer`, `Origin`, and `User-Agent` headers.
 */
object EmbedStreamExtractorRegistry {

    const val DEFAULT_BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val DIRECT_MEDIA_REGEX = Regex(
        """https?://[^\s"'<>\\]+?(?:\.m3u8|\.mp4|\.mpd|\.mkv)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val JSON_FILE_SOURCE_REGEX = Regex(
        """(?:["']?(?:file|src|url|hls|hls2|hls4|source)["']?\s*[:=]\s*["'])(https?:\\?/\\?/[^"'\s<>]+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val SUBTITLE_TRACK_REGEX = Regex(
        """https?://[^\s"'<>\\]+?\.(?:vtt|srt)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val ATOB_REGEX = Regex("""atob\(\s*["']([A-Za-z0-9+/=]{16,})["']\s*\)""")

    fun classifyEmbedHost(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains("vidhide") || lower.contains("dhtpre") || lower.contains("peytonepre") || lower.contains("callistanise") -> "Vidhide"
            lower.contains("streamwish") || lower.contains("wishembed") || lower.contains("sfastwish") || lower.contains("flaswish") || lower.contains("awish") -> "Streamwish"
            lower.contains("filemoon") || lower.contains("moonmov") || lower.contains("kerapoxy") -> "Filemoon"
            lower.contains("mp4upload") -> "Mp4upload"
            lower.contains("kwik.") || lower.contains("pahe.") || lower.contains("uwucdn") -> "Kwix/Pahe"
            lower.contains("megacloud") || lower.contains("vidcloud") || lower.contains("rapid-cloud") -> "MegaCloud"
            else -> "Embed"
        }
    }

    suspend fun extractFromEmbed(
        httpClient: OkHttpClient,
        embedUrl: String,
        parentReferer: String,
        sourceName: String,
        providerId: String,
        fallbackLanguages: List<String> = emptyList(),
        extraHeaders: Map<String, String> = emptyMap(),
    ): List<StreamCandidate> {
        val safeEmbed = UrlSecurity.sanitizeHttpsUrlOrNull(embedUrl) ?: return emptyList()
        if (StreamContentFilter.isBlockedAddonHost(safeEmbed)) return emptyList()

        val embedOrigin = extractOrigin(safeEmbed)
        val embedHostLabel = classifyEmbedHost(safeEmbed)
        val requestReferer = when (embedHostLabel) {
            "Mp4upload" -> "https://www.mp4upload.com/"
            "Kwix/Pahe" -> "https://kwik.cx/"
            else -> parentReferer.ifBlank { "$embedOrigin/" }
        }
        val userAgent = extraHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?: DEFAULT_BROWSER_UA

        val reqBuilder = Request.Builder()
            .url(safeEmbed)
            .header("User-Agent", userAgent)
            .header("Referer", requestReferer)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .get()
        if (embedOrigin.isNotBlank()) {
            reqBuilder.header("Origin", embedOrigin)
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
        val html = try {
            boundedClient.newCall(reqBuilder.build()).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.take(512_000)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            AppLogger.d("EmbedExtractor", "Failed fetching embed $safeEmbed: ${err.message}")
            null
        } ?: return emptyList()

        return extractCandidatesFromEmbedHtml(
            html = html,
            embedUrl = safeEmbed,
            sourceName = "$sourceName ($embedHostLabel)",
            providerId = providerId,
            fallbackLanguages = fallbackLanguages,
            userAgent = userAgent,
        )
    }

    internal fun extractCandidatesFromEmbedHtml(
        html: String,
        embedUrl: String,
        sourceName: String,
        providerId: String,
        fallbackLanguages: List<String> = emptyList(),
        userAgent: String = DEFAULT_BROWSER_UA,
    ): List<StreamCandidate> {
        if (html.isBlank()) return emptyList()

        val embedOrigin = extractOrigin(embedUrl)
        val embedReferer = if (embedOrigin.isNotBlank()) "$embedOrigin/" else embedUrl
        val streamHeaders = buildMap {
            put("Referer", embedReferer)
            if (embedOrigin.isNotBlank()) put("Origin", embedOrigin)
            put("User-Agent", userAgent)
        }

        val searchSurfaces = buildList {
            add(html)
            addAll(JsPackerUnpacker.unpackAll(html))
            ATOB_REGEX.findAll(html).take(8).forEach { m ->
                runCatching {
                    val decoded = String(Base64.getDecoder().decode(m.groupValues[1]), Charsets.UTF_8)
                    if (decoded.contains("http", ignoreCase = true)) add(decoded)
                }
            }
        }

        val subs = linkedMapOf<String, ExternalSubtitleTrack>()
        val foundUrls = linkedSetOf<String>()

        searchSurfaces.forEach { surface ->
            val unescaped = surface.replace("\\/", "/").replace("\\u0026", "&")
            SUBTITLE_TRACK_REGEX.findAll(unescaped).forEach { m ->
                val subUrl = UrlSecurity.sanitizeHttpsUrlOrNull(m.value) ?: return@forEach
                subs.putIfAbsent(
                    subUrl,
                    ExternalSubtitleTrack(
                        label = if (subUrl.contains("hin", true) || subUrl.contains("hi.", true)) "Hindi" else "English",
                        url = subUrl,
                        mimeType = if (subUrl.contains(".srt", true)) "application/x-subrip" else "text/vtt",
                        language = if (subUrl.contains("hin", true) || subUrl.contains("hi.", true)) "hi" else "en",
                    ),
                )
            }
            JSON_FILE_SOURCE_REGEX.findAll(unescaped).forEach { m ->
                val raw = m.groupValues[1].replace("\\/", "/")
                val lower = raw.lowercase()
                if (lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains(".mpd") || lower.contains("master.") || lower.contains("/hls/")) {
                    UrlSecurity.sanitizeHttpsUrlOrNull(raw)?.let { foundUrls += it }
                }
            }
            DIRECT_MEDIA_REGEX.findAll(unescaped).forEach { m ->
                UrlSecurity.sanitizeHttpsUrlOrNull(m.value)?.let { foundUrls += it }
            }
        }

        val subtitleList = subs.values.toList()
        val pageLangs = StreamLanguageDetector.detectLanguages(
            text = html.take(4_096),
            fallbackLanguages = fallbackLanguages,
        )

        return foundUrls
            .filterNot { StreamContentFilter.isBlockedAddonHost(it) }
            .filterNot { url ->
                val lower = url.lowercase()
                lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".js") ||
                    lower.endsWith(".css") || lower.contains("favicon") || lower.contains("preview_thumb")
            }
            .map { mediaUrl ->
                val height = StreamLanguageDetector.parseResolutionHeight(mediaUrl)
                val quality = height?.let { "${it}p" } ?: if (mediaUrl.contains(".m3u8", true)) "HLS Auto" else "HD"
                val mime = when {
                    mediaUrl.contains(".m3u8", true) || mediaUrl.contains("/hls/", true) -> "application/x-mpegURL"
                    mediaUrl.contains(".mpd", true) -> "application/dash+xml"
                    mediaUrl.contains(".mkv", true) -> "video/x-matroska"
                    else -> "video/mp4"
                }
                StreamCandidate(
                    url = mediaUrl,
                    quality = quality,
                    resolutionHeight = height,
                    audioLanguages = pageLangs,
                    subtitles = subtitleList,
                    headers = streamHeaders,
                    sourceName = sourceName,
                    isDirectPlayable = true,
                    mimeType = mime,
                    providerId = providerId,
                )
            }
    }

    private fun extractOrigin(url: String): String = runCatching {
        val uri = URI(url)
        val scheme = uri.scheme ?: "https"
        val host = uri.host ?: return ""
        val port = if (uri.port > 0 && uri.port != 443 && uri.port != 80) ":${uri.port}" else ""
        "$scheme://$host$port"
    }.getOrDefault("")
}

/**
 * On-device AllAnime GraphQL/JSON stream resolver (`api.allanime.day`) supporting both Japanese Sub
 * and English Dub episodes, decoding hex-obfuscated source URLs and resolving direct `.m3u8`/`.mp4`
 * links or delegating embed iframes to [EmbedStreamExtractorRegistry].
 */
object AllAnimeExtractor {
    private const val DEFAULT_REFERER = "https://allanime.to"
    private const val DEFAULT_CLOCK_HOST = "https://allanime.day"

    private const val SEARCH_GQL =
        "query(\$search:SearchInput,\$limit:Int,\$page:Int,\$translationType:VaildTranslationTypeEnumType,\$countryOrigin:VaildCountryOriginEnumType){shows(search:\$search,limit:\$limit,page:\$page,translationType:\$translationType,countryOrigin:\$countryOrigin){edges{_id name availableEpisodes}}}"

    private const val EPISODE_GQL =
        "query(\$showId:String!,\$translationType:VaildTranslationTypeEnumType!,\$episodeString:String!){episode(showId:\$showId,translationType:\$translationType,episodeString:\$episodeString){episodeString sourceUrls}}"

    suspend fun resolveEpisodeStreams(
        httpClient: OkHttpClient,
        apiBaseUrl: String,
        title: String,
        episodeNumber: Int,
        isDub: Boolean,
        providerId: String,
        displayName: String,
        configuredHeaders: Map<String, String> = emptyMap(),
    ): List<StreamCandidate> {
        val safeBase = UrlSecurity.sanitizeHttpsUrlOrNull(apiBaseUrl)?.trimEnd('/') ?: return emptyList()
        if (title.isBlank() || episodeNumber <= 0) return emptyList()

        val translationType = if (isDub) "dub" else "sub"
        val referer = configuredHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: DEFAULT_REFERER
        val userAgent = configuredHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: EmbedStreamExtractorRegistry.DEFAULT_BROWSER_UA

        val searchVars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title.trim()))
            .put("limit", 10)
            .put("page", 1)
            .put("translationType", translationType)
            .put("countryOrigin", "ALL")
            .toString()

        val searchUrl = "$safeBase?variables=${urlEncode(searchVars)}&query=${urlEncode(SEARCH_GQL)}"
        val searchBody = executeGet(httpClient, searchUrl, referer, userAgent) ?: return emptyList()
        val showId = pickBestShowId(searchBody, title, translationType) ?: return emptyList()

        val epVars = JSONObject()
            .put("showId", showId)
            .put("translationType", translationType)
            .put("episodeString", episodeNumber.toString())
            .toString()
        val epUrl = "$safeBase?variables=${urlEncode(epVars)}&query=${urlEncode(EPISODE_GQL)}"
        val epBody = executeGet(httpClient, epUrl, referer, userAgent) ?: return emptyList()

        val rawSources = parseEpisodeSourceUrls(epBody)
        if (rawSources.isEmpty()) return emptyList()

        val audioLangs = if (isDub) listOf("English") else listOf("Japanese")
        val results = mutableListOf<StreamCandidate>()

        for ((sourceName, decodedUrl) in rawSources.take(6)) {
            val normalizedUrl = normalizeDecodedSourceUrl(decodedUrl) ?: continue
            if (normalizedUrl.contains("/apivtwo/clock.json", ignoreCase = true) ||
                normalizedUrl.contains("clock.json?", ignoreCase = true)
            ) {
                val clockBody = executeGet(httpClient, normalizedUrl, referer, userAgent) ?: continue
                results += parseClockJsonLinks(
                    clockJson = clockBody,
                    sourceName = "$displayName • $sourceName",
                    providerId = providerId,
                    audioLangs = audioLangs,
                    defaultReferer = referer,
                    userAgent = userAgent,
                )
            } else if (normalizedUrl.contains(".m3u8", true) || normalizedUrl.contains(".mp4", true)) {
                results += StreamCandidate(
                    url = normalizedUrl,
                    quality = StreamLanguageDetector.parseResolutionHeight(normalizedUrl)?.let { "${it}p" } ?: "Auto",
                    resolutionHeight = StreamLanguageDetector.parseResolutionHeight(normalizedUrl),
                    audioLanguages = audioLangs,
                    headers = mapOf("Referer" to referer, "User-Agent" to userAgent),
                    sourceName = "$displayName • $sourceName",
                    isDirectPlayable = true,
                    mimeType = StreamCandidate.inferMimeTypeFromUrl(normalizedUrl),
                    providerId = providerId,
                )
            } else {
                results += EmbedStreamExtractorRegistry.extractFromEmbed(
                    httpClient = httpClient,
                    embedUrl = normalizedUrl,
                    parentReferer = referer,
                    sourceName = displayName,
                    providerId = providerId,
                    fallbackLanguages = if (isDub) listOf("en") else listOf("ja"),
                    extraHeaders = configuredHeaders,
                )
            }
            if (results.size >= 4) break
        }

        return results.distinctBy { it.url }
    }

    /**
     * Decodes AllAnime's `--<hex>` XOR-0x38 sourceUrl encoding into a plain URL/path.
     */
    internal fun decodeAllAnimeSourceUrl(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("--")) return trimmed
        val hex = trimmed.removePrefix("--")
        if (hex.length < 2 || hex.length % 2 != 0) return trimmed
        val out = StringBuilder(hex.length / 2)
        var i = 0
        while (i < hex.length) {
            val byteVal = hex.substring(i, i + 2).toIntOrNull(16) ?: return trimmed
            out.append((byteVal xor 0x38).toChar())
            i += 2
        }
        return out.toString()
    }

    internal fun normalizeDecodedSourceUrl(decoded: String): String? {
        val trimmed = decoded.trim()
        if (trimmed.isEmpty()) return null
        val full = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> "https://${trimmed.removePrefix("http://")}"
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> {
                val fixedPath = if (trimmed.contains("/clock?") && !trimmed.contains("/clock.json?")) {
                    trimmed.replace("/clock?", "/clock.json?")
                } else {
                    trimmed
                }
                "$DEFAULT_CLOCK_HOST$fixedPath"
            }
            else -> return null
        }
        return UrlSecurity.sanitizeHttpsUrlOrNull(full)
    }

    internal fun pickBestShowId(searchBody: String, targetTitle: String, translationType: String): String? {
        val root = runCatching { JSONObject(searchBody) }.getOrNull() ?: return null
        val edges = root.optJSONObject("data")
            ?.optJSONObject("shows")
            ?.optJSONArray("edges")
            ?: return null
        val targetTokens = targetTitle.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }.toSet()
        var bestId: String? = null
        var bestScore = -1
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id").trim().takeIf { it.isNotEmpty() } ?: continue
            val name = item.optString("name").trim()
            val avail = item.optJSONObject("availableEpisodes")?.optInt(translationType, 0) ?: 0
            val nameTokens = name.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }.toSet()
            val overlap = targetTokens.intersect(nameTokens).size
            val exactBonus = if (name.equals(targetTitle.trim(), ignoreCase = true)) 10 else 0
            val availBonus = if (avail > 0) 3 else 0
            val score = overlap * 2 + exactBonus + availBonus
            if (score > bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }

    internal fun parseEpisodeSourceUrls(episodeBody: String): List<Pair<String, String>> {
        val root = runCatching { JSONObject(episodeBody) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONObject("data")
            ?.optJSONObject("episode")
            ?.optJSONArray("sourceUrls")
            ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawUrl = obj.optString("sourceUrl").trim()
            if (rawUrl.isEmpty()) continue
            val name = obj.optString("sourceName").trim().ifBlank { "Source ${i + 1}" }
            val decoded = decodeAllAnimeSourceUrl(rawUrl)
            out += name to decoded
        }
        return out
    }

    internal fun parseClockJsonLinks(
        clockJson: String,
        sourceName: String,
        providerId: String,
        audioLangs: List<String>,
        defaultReferer: String,
        userAgent: String,
    ): List<StreamCandidate> {
        val root = runCatching { JSONObject(clockJson) }.getOrNull() ?: return emptyList()
        val links: JSONArray = root.optJSONArray("links") ?: return emptyList()
        val out = mutableListOf<StreamCandidate>()
        for (i in 0 until links.length()) {
            val item = links.optJSONObject(i) ?: continue
            val rawLink = item.optString("link").trim()
            val safeLink = UrlSecurity.sanitizeHttpsUrlOrNull(rawLink) ?: continue
            if (StreamContentFilter.isBlockedAddonHost(safeLink)) continue
            val isHls = item.optBoolean("hls", false) || safeLink.contains(".m3u8", ignoreCase = true)
            val resLabel = item.optString("resolutionStr").trim().ifBlank {
                if (isHls) "HLS Auto" else "HD"
            }
            val height = StreamLanguageDetector.parseResolutionHeight(resLabel)
                ?: StreamLanguageDetector.parseResolutionHeight(safeLink)
            val linkHeaders = buildMap {
                put("Referer", defaultReferer)
                put("User-Agent", userAgent)
                val rawHeaders = item.optJSONObject("headers")
                if (rawHeaders != null) {
                    rawHeaders.keys().forEach { k ->
                        val v = rawHeaders.optString(k).trim()
                        if (v.isNotEmpty()) put(k, v)
                    }
                }
            }
            out += StreamCandidate(
                url = safeLink,
                quality = resLabel,
                resolutionHeight = height,
                audioLanguages = audioLangs,
                headers = linkHeaders,
                sourceName = sourceName,
                isDirectPlayable = true,
                mimeType = if (isHls) "application/x-mpegURL" else StreamCandidate.inferMimeTypeFromUrl(safeLink),
                providerId = providerId,
            )
        }
        return out
    }

    private suspend fun executeGet(
        httpClient: OkHttpClient,
        url: String,
        referer: String,
        userAgent: String,
    ): String? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(url) ?: return null
        val req = Request.Builder()
            .url(safeUrl)
            .header("Referer", referer)
            .header("Origin", referer.trimEnd('/'))
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, */*")
            .get()
            .build()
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
            boundedClient.newCall(req).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
