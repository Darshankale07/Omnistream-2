package com.example.data.remote.provider.jsplugin

import com.example.core.UrlSecurity
import com.example.data.remote.provider.StreamCandidate
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StreamLanguageDetector
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * Normalized descriptor for a single Nuvio-compatible JavaScript scraper plugin
 * parsed from a GitHub repository `manifest.json` (e.g. SA7ANI/cb-providers).
 */
data class NuvioPluginDescriptor(
    val id: String,
    val name: String,
    val description: String = "",
    val version: String = "1.0.0",
    val scriptUrl: String,
    val repoId: String,
    val repoName: String,
    val repoManifestUrl: String,
    val supportedTypes: List<String> = listOf("movie", "tv"),
    val contentLanguages: List<String> = emptyList(),
    val formats: List<String> = emptyList(),
    val enabledInManifest: Boolean = true,
) {
    /** Unique composite key distinguishing plugins across multiple repositories. */
    val qualifiedId: String
        get() = "${repoId.lowercase()}:${id.lowercase()}"

    /** Normalized plugin identifier for cross-repository deduplication (e.g. `vega-movies` == `VegaMovies`). */
    fun normalizedIdKey(): String =
        id.trim().lowercase().replace(NON_ALNUM_REGEX, "")

    /** Normalized plugin display name for cross-repository deduplication (e.g. `Vega Movies` == `VegaMovies`). */
    fun normalizedNameKey(): String =
        name.trim().lowercase().replace(NON_ALNUM_REGEX, "")

    fun supportsMediaSource(source: MediaSource): Boolean {
        if (supportedTypes.isEmpty()) return true
        val normalized = supportedTypes.map { it.trim().lowercase() }
        return when (source) {
            MediaSource.ANIME -> {
                normalized.any { it == "anime" || it == "tv" || it == "series" || it == "show" || it == "all" } ||
                    isAnimeFocusedPlugin()
            }
            MediaSource.CINEMETA_SERIES, MediaSource.TMDB_TV, MediaSource.TVMAZE_TV -> {
                normalized.any { it == "tv" || it == "series" || it == "show" || it == "all" }
            }
            MediaSource.CINEMETA_MOVIE, MediaSource.TMDB_MOVIE, MediaSource.ARCHIVE_MOVIE -> {
                normalized.any { it == "movie" || it == "movies" || it == "film" || it == "all" }
            }
            MediaSource.IPTV_CHANNEL -> false
        }
    }

    fun isHindiOrAnimePriority(): Boolean {
        val hay = "$id $name $repoId ${contentLanguages.joinToString(" ")}".lowercase()
        return PRIORITY_PLUGIN_KEYWORDS.any { hay.contains(it) }
    }

    fun isAnimeFocusedPlugin(): Boolean {
        val hay = "$id $name $description".lowercase()
        return ANIME_PLUGIN_KEYWORDS.any { hay.contains(it) }
    }

    fun priorityRank(): Int = priorityRankFor(MediaSource.TMDB_MOVIE)

    fun priorityRankFor(source: MediaSource): Int {
        val lowerId = id.lowercase()
        val lowerName = name.lowercase()
        val normId = normalizedIdKey()
        val normName = normalizedNameKey()
        val keywords = when {
            source == MediaSource.ANIME -> ANIME_PRIORITY_KEYWORDS
            source.isSeries -> TV_PRIORITY_KEYWORDS
            else -> MOVIE_PRIORITY_KEYWORDS
        }
        val exactIndex = keywords.indexOfFirst { token ->
            val tokenNorm = token.replace("-", "")
            if (token == "dahmermovies" && (lowerId.contains("dahmermovies-tv") || normId.contains("dahmermoviestv") || lowerName.contains("dahmermovies tv"))) {
                false
            } else {
                lowerId.contains(token) ||
                    lowerName.contains(token) ||
                    normId.contains(tokenNorm) ||
                    normName.contains(tokenNorm)
            }
        }
        if (exactIndex >= 0) return exactIndex
        if (source == MediaSource.ANIME && isAnimeFocusedPlugin()) return 15
        if (contentLanguages.any { it.equals("hi", true) || it.equals("hindi", true) }) return 20
        return 100
    }

    companion object {
        val MOVIE_PRIORITY_KEYWORDS = listOf(
            "netmirror",
            "flixtrz",
            "vidrock",
            "dahmermovies",
            "vegamovies",
            "hdhub4u",
            "moviesmod",
            "4khdhub",
            "castle",
            "moviebox",
        )

        val TV_PRIORITY_KEYWORDS = listOf(
            "netmirror",
            "flixtrz",
            "vidrock",
            "dahmermovies-tv",
            "vegamovies",
            "hdhub4u",
            "moviesmod",
            "4khdhub",
            "castle",
            "moviebox",
        )

        val MOVIE_SERIES_PRIORITY_KEYWORDS = (MOVIE_PRIORITY_KEYWORDS + TV_PRIORITY_KEYWORDS).distinct()

        val ANIME_PRIORITY_KEYWORDS = listOf(
            "animesalt",
            "anizen",
            "anikage",
            "anizone",
            "animeworld",
            "toonstream",
            "reanime",
            "animesky",
            "watchanimeworld",
            "hianime",
            "aniwatch",
            "animepahe",
            "anime",
        )

        val PRIORITY_PLUGIN_KEYWORDS = (MOVIE_SERIES_PRIORITY_KEYWORDS + ANIME_PRIORITY_KEYWORDS).distinct()

        private val ANIME_PLUGIN_KEYWORDS = listOf(
            "animesalt",
            "anizen",
            "anikage",
            "anizone",
            "animeworld",
            "watchanimeworld",
            "toonstream",
            "animesky",
            "reanime",
            "hianime",
            "aniwatch",
            "animepahe",
            "anime",
        )

        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
    }
}

data class NuvioRepoManifest(
    val repoId: String,
    val name: String,
    val version: String,
    val manifestUrl: String,
    val plugins: List<NuvioPluginDescriptor>,
)

data class JsPluginRepoStatus(
    val repoId: String,
    val displayName: String,
    val manifestUrl: String,
    val isUserAdded: Boolean = false,
    val isLoaded: Boolean = false,
    val pluginCount: Int = 0,
    val enabledPluginCount: Int = 0,
    val lastSyncedAtMs: Long = 0L,
    val errorMessage: String? = null,
)

data class LoadedJsPluginInfo(
    val descriptor: NuvioPluginDescriptor,
    val isEnabledByUser: Boolean,
    val isScriptCached: Boolean,
) {
    val isActive: Boolean
        get() = descriptor.enabledInManifest && isEnabledByUser
}

data class JsPluginCatalogSnapshot(
    val repositories: List<JsPluginRepoStatus> = emptyList(),
    val plugins: List<LoadedJsPluginInfo> = emptyList(),
)

data class JsPluginExecutionResult(
    val plugin: NuvioPluginDescriptor,
    val candidates: List<StreamCandidate> = emptyList(),
    val latencyMs: Long = 0L,
    val errorMessage: String? = null,
    val consoleLogs: List<String> = emptyList(),
)

/**
 * Parses Nuvio-compatible GitHub plugin repository `manifest.json` files and normalizes
 * JS `getStreams(...)` JSON output into OmniStream [StreamCandidate] entries.
 */
object NuvioManifestParser {

    fun parseRepositoryManifest(
        repoId: String,
        manifestUrl: String,
        rawJson: String,
    ): NuvioRepoManifest {
        val safeManifestUrl = UrlSecurity.sanitizeHttpsUrlOrNull(manifestUrl)
            ?: throw IllegalArgumentException("Unsafe manifest URL: $manifestUrl")
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return NuvioRepoManifest(
                repoId = repoId,
                name = repoId,
                version = "1.0.0",
                manifestUrl = safeManifestUrl,
                plugins = emptyList(),
            )
        }

        val rootObj: JSONObject?
        val rawArray: JSONArray?
        if (trimmed.startsWith("[")) {
            rootObj = null
            rawArray = JSONArray(trimmed)
        } else {
            rootObj = JSONObject(trimmed)
            rawArray = rootObj.optJSONArray("scrapers")
                ?: rootObj.optJSONArray("plugins")
                ?: rootObj.optJSONArray("providers")
                ?: rootObj.optJSONArray("sources")
        }

        val repoName = rootObj?.optString("name", "")?.trim()?.takeIf { it.isNotEmpty() } ?: repoId
        val repoVersion = rootObj?.optString("version", "")?.trim()?.takeIf { it.isNotEmpty() } ?: "1.0.0"

        val parsedPlugins = mutableListOf<NuvioPluginDescriptor>()
        if (rawArray != null) {
            for (i in 0 until rawArray.length()) {
                val item = rawArray.optJSONObject(i) ?: continue
                val rawId = item.optString("id", "").trim()
                    .ifBlank { item.optString("name", "").trim().lowercase().replace(Regex("[^a-z0-9]+"), "_") }
                if (rawId.isBlank()) continue
                val displayName = item.optString("name", "").trim().ifBlank { rawId }
                val rawFileOrUrl = item.optString("filename", "").trim()
                    .ifBlank { item.optString("url", "").trim() }
                    .ifBlank { item.optString("scriptUrl", "").trim() }
                    .ifBlank { item.optString("file", "").trim() }
                    .ifBlank { item.optString("src", "").trim() }
                if (rawFileOrUrl.isBlank()) continue

                val resolvedScriptUrl = resolveScriptUrl(safeManifestUrl, rawFileOrUrl) ?: continue
                if (StreamContentFilter.isBlockedAddonEndpoint(rawId, resolvedScriptUrl) ||
                    StreamContentFilter.isBlockedAddonHost(displayName)
                ) {
                    continue
                }

                val enabled = when {
                    item.has("enabled") -> {
                        when (val rawEnabled = item.opt("enabled")) {
                            is Boolean -> rawEnabled
                            is String -> !rawEnabled.trim().equals("false", ignoreCase = true) && rawEnabled.trim() != "0"
                            is Number -> rawEnabled.toInt() != 0
                            null -> true
                            else -> item.optBoolean("enabled", true)
                        }
                    }
                    item.has("disabled") -> !item.optBoolean("disabled", false)
                    else -> true
                }
                val supportedTypes = parseStringArray(
                    item.optJSONArray("supportedTypes")
                        ?: item.optJSONArray("types"),
                ).ifEmpty { listOf("movie", "tv") }
                val contentLanguages = parseStringArray(
                    item.optJSONArray("contentLanguage")
                        ?: item.optJSONArray("languages")
                        ?: item.optJSONArray("language"),
                ).ifEmpty {
                    val singleLang = item.optString("contentLanguage", "").trim()
                        .ifBlank { item.optString("language", "").trim() }
                    if (singleLang.isNotBlank()) listOf(singleLang) else emptyList()
                }
                val formats = parseStringArray(item.optJSONArray("formats"))

                parsedPlugins += NuvioPluginDescriptor(
                    id = rawId,
                    name = displayName,
                    description = item.optString("description", "").trim(),
                    version = item.optString("version", "").trim().ifBlank { repoVersion },
                    scriptUrl = resolvedScriptUrl,
                    repoId = repoId,
                    repoName = repoName,
                    repoManifestUrl = safeManifestUrl,
                    supportedTypes = supportedTypes,
                    contentLanguages = contentLanguages,
                    formats = formats,
                    enabledInManifest = enabled,
                )
            }
        }

        return NuvioRepoManifest(
            repoId = repoId,
            name = repoName,
            version = repoVersion,
            manifestUrl = safeManifestUrl,
            plugins = parsedPlugins.distinctBy { it.id.lowercase() },
        )
    }

    /**
     * Resolves a relative plugin `filename` (e.g. `"providers/hdhub4u.js"` or `"./animesalt.js"`)
     * against the parent directory of [manifestUrl], or validates an absolute HTTPS URL.
     */
    fun resolveScriptUrl(manifestUrl: String, fileOrUrl: String): String? {
        val raw = fileOrUrl.trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("https://", ignoreCase = true) || raw.startsWith("http://", ignoreCase = true)) {
            return UrlSecurity.sanitizeHttpsUrlOrNull(raw)
        }
        val baseDir = manifestUrl.substringBefore('?').substringBeforeLast('/') + "/"
        val cleanedRel = raw.removePrefix("./").removePrefix("/")
        return UrlSecurity.sanitizeHttpsUrlOrNull(baseDir + cleanedRel)
    }

    /**
     * Normalizes JSON output returned by a plugin's `getStreams(tmdbId, mediaType, season, episode)`
     * into validated OmniStream [StreamCandidate] objects with full header preservation.
     */
    fun parseJsStreamOutput(
        rawJson: String?,
        plugin: NuvioPluginDescriptor,
    ): List<StreamCandidate> {
        val text = rawJson?.trim().orEmpty()
        if (text.isEmpty() || text == "null" || text == "undefined" || text == "[]") {
            return emptyList()
        }

        val itemsArray: JSONArray = when {
            text.startsWith("[") -> runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
            text.startsWith("{") -> {
                val obj = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
                obj.optJSONArray("streams")
                    ?: obj.optJSONArray("sources")
                    ?: obj.optJSONArray("results")
                    ?: if (obj.has("url") || obj.has("streamUrl") || obj.has("file")) {
                        JSONArray().put(obj)
                    } else {
                        return emptyList()
                    }
            }
            else -> return emptyList()
        }

        val candidates = mutableListOf<StreamCandidate>()
        for (i in 0 until itemsArray.length()) {
            val item = itemsArray.optJSONObject(i) ?: continue
            val rawUrl = item.optString("url", "").trim()
                .ifBlank { item.optString("streamUrl", "").trim() }
                .ifBlank { item.optString("file", "").trim() }
                .ifBlank { item.optString("link", "").trim() }
            if (rawUrl.isBlank()) continue

            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: continue
            if (StreamContentFilter.isBlockedAddonHost(safeUrl)) continue

            val name = item.optString("name", "").trim()
            val title = item.optString("title", "").trim()
            val rawQuality = item.optString("quality", "").trim()
            if (StreamContentFilter.hasBlockedStreamMetadata(name, title, rawQuality)) continue

            val headersMap = parseHeadersObject(item.optJSONObject("headers"))
            val nestedBehaviorHeaders = item.optJSONObject("behaviorHints")
                ?.optJSONObject("proxyHeaders")
                ?.optJSONObject("request")
                ?.let { parseHeadersObject(it) }
                .orEmpty()
            val mergedHeaders = LinkedHashMap<String, String>().apply {
                putAll(nestedBehaviorHeaders)
                putAll(headersMap)
            }

            val subtitles = parseSubtitlesArray(
                item.optJSONArray("subtitles") ?: item.optJSONArray("tracks"),
            )

            val combinedLabel = listOf(rawQuality, name, title)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" • ")
                .ifBlank { plugin.name }
            val height = StreamLanguageDetector.parseResolutionHeight(combinedLabel)
            val displayQuality = when {
                rawQuality.isNotBlank() -> rawQuality
                height != null -> "${height}p"
                name.isNotBlank() -> name.take(40)
                title.isNotBlank() -> title.take(40)
                else -> "Auto"
            }

            val detectedLangs = StreamLanguageDetector.detectLanguages(
                text = "$combinedLabel ${plugin.name} ${plugin.id} ${plugin.contentLanguages.joinToString(" ")}",
                fallbackLanguages = plugin.contentLanguages,
            )

            val explicitFormat = item.optString("format", "").trim()
                .ifBlank { item.optString("type", "").trim() }
                .lowercase()
            val inferredMime = when {
                explicitFormat.contains("hls") || explicitFormat.contains("m3u8") -> "application/x-mpegURL"
                explicitFormat.contains("dash") || explicitFormat.contains("mpd") -> "application/dash+xml"
                explicitFormat.contains("mkv") || explicitFormat.contains("matroska") -> "video/x-matroska"
                explicitFormat.contains("webm") -> "video/webm"
                explicitFormat.contains("mp4") -> "video/mp4"
                else -> StreamCandidate.inferMimeTypeFromUrl(safeUrl)
            }

            val sizeBytes = item.optLong("size", -1L).takeIf { it > 0L }
                ?: item.optLong("sizeBytes", -1L).takeIf { it > 0L }

            candidates += StreamCandidate(
                url = safeUrl,
                quality = displayQuality,
                resolutionHeight = height,
                audioLanguages = detectedLangs,
                subtitles = subtitles,
                headers = mergedHeaders,
                sourceName = plugin.name,
                isDirectPlayable = true,
                mimeType = inferredMime,
                sizeBytes = sizeBytes,
                providerId = "js_${plugin.id.lowercase().replace(Regex("[^a-z0-9]+"), "_")}",
            )
        }

        return candidates.distinctBy { it.url }
    }

    private fun parseStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "").trim()
            if (v.isNotEmpty()) out += v
        }
        return out
    }

    private fun parseHeadersObject(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()?.trim().orEmpty()
            if (key.isEmpty()) continue
            val value = obj.opt(key)?.toString()?.trim().orEmpty()
            if (value.isNotEmpty() && !value.equals("null", ignoreCase = true)) {
                out[key] = value
            }
        }
        return out
    }

    private fun parseSubtitlesArray(arr: JSONArray?): List<ExternalSubtitleTrack> {
        if (arr == null) return emptyList()
        val out = mutableListOf<ExternalSubtitleTrack>()
        for (i in 0 until arr.length()) {
            val sub = arr.optJSONObject(i) ?: continue
            val rawUrl = sub.optString("url", "").trim()
                .ifBlank { sub.optString("file", "").trim() }
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: continue
            val lang = sub.optString("lang", "").trim()
                .ifBlank { sub.optString("language", "").trim() }
                .takeIf { it.isNotEmpty() }
            val label = sub.optString("label", "").trim()
                .ifBlank { sub.optString("name", "").trim() }
                .ifBlank { lang?.uppercase() ?: "Subtitles" }
            val lower = safeUrl.lowercase()
            val mime = when {
                lower.endsWith(".srt") -> "application/x-subrip"
                lower.endsWith(".ass") || lower.endsWith(".ssa") -> "text/x-ssa"
                else -> "text/vtt"
            }
            out += ExternalSubtitleTrack(
                label = label,
                url = safeUrl,
                mimeType = mime,
                language = lang,
            )
        }
        return out.distinctBy { it.url }
    }
}
