package com.example.anime.data.remote.provider

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.core.UrlSecurity
import com.squareup.moshi.Moshi

internal data class UpstreamEpisodeBucket(
    val providerName: String,
    val episodes: List<AnimeEpisode>,
)

internal data class ParsedWatchPayload(
    val headers: AnimeStreamHeaders,
    val sources: List<AnimeStreamQualitySource>,
    val hasNonHttpsOnly: Boolean,
    val subtitles: List<AnimeSubtitleTrack>,
)

/**
 * Shared JSON parser for multi-provider anime episode APIs (Anivexa-API & Miruro-API)
 * and watch/sources responses. Uses Moshi's generic Any adapter so it stays 100% R8-safe
 * and resilient across upstream provider bucket shapes.
 */
internal class MultiProviderJsonParser(moshi: Moshi) {

    private val anyAdapter = moshi.adapter(Any::class.java)

    /**
     * Parses `GET /episodes/{anilistId}` responses across common Anivexa-API & Miruro-API schemas:
     * 1. `{ "providers": { "hianime": { "episodes": { "sub": [...], "dub": [...] } } } }`
     * 2. `{ "providers": { "hianime": { "sub": [...], "dub": [...] } } }`
     * 3. `{ "hianime": { "episodes": [...] }, "animepahe": { "episodes": [...] } }`
     * 4. `[ { "providerId": "hianime", "episodes": [...] }, ... ]`
     * 5. `{ "episodes": [ ... ] }`
     */
    fun parseMultiProviderEpisodes(
        rawJson: String,
        audioTrack: AnimeAudioTrack,
    ): List<UpstreamEpisodeBucket> {
        val root = try {
            anyAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        val buckets = mutableListOf<UpstreamEpisodeBucket>()

        when (root) {
            is List<*> -> {
                parseBucketList(root, audioTrack, buckets)
            }

            is Map<*, *> -> {
                val providersNode = root["providers"] ?: root["data"]
                when (providersNode) {
                    is Map<*, *> -> parseProviderMap(providersNode, audioTrack, buckets)
                    is List<*> -> parseBucketList(providersNode, audioTrack, buckets)
                }

                // Direct top-level provider map (e.g. { "hianime": { ... }, "gogoanime": { ... } })
                if (buckets.isEmpty()) {
                    val directEpisodes = root["episodes"]
                    if (directEpisodes is List<*>) {
                        val defaultProvider = (root["provider"] ?: root["providerId"])
                            ?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                            ?: "default"
                        val parsed = parseEpisodeItems(directEpisodes, defaultProvider, audioTrack)
                        if (parsed.isNotEmpty()) {
                            buckets.add(UpstreamEpisodeBucket(defaultProvider, parsed))
                        }
                    } else if (directEpisodes is Map<*, *>) {
                        parseProviderMap(directEpisodes, audioTrack, buckets)
                    } else {
                        parseProviderMap(root, audioTrack, buckets)
                    }
                }
            }
        }

        return buckets.filter { it.episodes.isNotEmpty() }
    }

    /**
     * Parses `/watch/...` or `/sources?...` payloads extracting Referer/Origin/User-Agent headers,
     * HTTPS-only HLS/MP4 sources, and external VTT/SRT subtitle tracks.
     */
    fun parseWatchPayload(rawJson: String): ParsedWatchPayload? {
        val root = try {
            anyAdapter.fromJson(rawJson) as? Map<*, *>
        } catch (_: Exception) {
            null
        } ?: return null

        val dataMap = (root["data"] as? Map<*, *>) ?: root
        val streamMap = dataMap["stream"] as? Map<*, *>

        // Collect headers from top-level, data, or nested stream object
        val mergedHeaders = mutableMapOf<String, String>()
        extractStringMap(root["headers"], mergedHeaders)
        extractStringMap(dataMap["headers"], mergedHeaders)
        extractStringMap(streamMap?.get("headers"), mergedHeaders)
        val sanitizedHeaders = AnimeStreamHeaders.fromRawMap(mergedHeaders)

        // Collect raw source entries
        val rawSources = mutableListOf<Map<*, *>>()
        collectMaps(dataMap["sources"], rawSources)
        collectMaps(dataMap["streams"], rawSources)
        collectMaps(streamMap?.get("sources"), rawSources)
        collectMaps(streamMap?.get("streams"), rawSources)
        val multiMap = streamMap?.get("multi") as? Map<*, *>
        (multiMap?.get("main") as? Map<*, *>)?.let { rawSources.add(it) }
        (multiMap?.get("backup") as? Map<*, *>)?.let { rawSources.add(it) }

        val nonBlankSourceUrls = rawSources.mapNotNull { src ->
            val rawUrl = (src["url"] ?: src["file"] ?: src["src"])?.toString()?.trim()
            if (rawUrl.isNullOrEmpty()) null else src to rawUrl
        }

        val httpsSources = nonBlankSourceUrls.mapNotNull { (src, rawUrl) ->
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return@mapNotNull null
            val quality = (src["quality"] ?: src["resolution"] ?: src["label"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "auto"
            val explicitHls = (src["isM3U8"] as? Boolean)
                ?: (src["isM3u8"] as? Boolean)
                ?: (src["type"]?.toString()?.equals("hls", ignoreCase = true) == true)
            val isHls = explicitHls || safeUrl.lowercase().contains(".m3u8")
            AnimeStreamQualitySource(url = safeUrl, quality = quality, isM3u8 = isHls)
        }

        // Collect external subtitle tracks
        val rawSubtitles = mutableListOf<Map<*, *>>()
        collectMaps(dataMap["subtitles"], rawSubtitles)
        collectMaps(dataMap["tracks"], rawSubtitles)
        collectMaps(streamMap?.get("subtitles"), rawSubtitles)
        collectMaps(streamMap?.get("tracks"), rawSubtitles)

        val subtitles = rawSubtitles.mapNotNull { sub ->
            val kind = sub["kind"]?.toString()?.trim()?.lowercase()
            if (kind == "thumbnails" || kind == "metadata") return@mapNotNull null
            val rawUrl = (sub["url"] ?: sub["file"] ?: sub["src"])?.toString()?.trim()
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return@mapNotNull null
            val lang = (sub["lang"] ?: sub["language"] ?: sub["label"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "und"
            val label = (sub["label"] ?: sub["lang"] ?: sub["language"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "Subtitles"
            val mime = if (safeUrl.lowercase().endsWith(".srt")) "application/x-subrip" else "text/vtt"
            AnimeSubtitleTrack(
                url = safeUrl,
                lang = lang,
                label = label,
                mimeType = mime,
            )
        }

        return ParsedWatchPayload(
            headers = sanitizedHeaders,
            sources = httpsSources,
            hasNonHttpsOnly = nonBlankSourceUrls.isNotEmpty() && httpsSources.isEmpty(),
            subtitles = subtitles,
        )
    }

    private fun parseProviderMap(
        map: Map<*, *>,
        audioTrack: AnimeAudioTrack,
        out: MutableList<UpstreamEpisodeBucket>,
    ) {
        val reservedKeys = setOf("id", "anilistid", "title", "status", "message", "error", "total", "mappings")
        map.forEach { (rawKey, rawValue) ->
            val providerName = rawKey?.toString()?.trim()?.lowercase().orEmpty()
            if (providerName.isEmpty() || providerName in reservedKeys) return@forEach

            val episodesList = extractEpisodesForTrack(rawValue, audioTrack)
            if (episodesList.isNotEmpty()) {
                val parsed = parseEpisodeItems(
                    rawList = episodesList,
                    providerName = providerName,
                    audioTrack = audioTrack,
                    bucketHasHindi = hasExplicitHindiBucket(rawValue),
                )
                if (parsed.isNotEmpty()) {
                    out.add(UpstreamEpisodeBucket(providerName, parsed))
                }
            }
        }
    }

    private fun parseBucketList(
        list: List<*>,
        audioTrack: AnimeAudioTrack,
        out: MutableList<UpstreamEpisodeBucket>,
    ) {
        list.forEach { entry ->
            val map = entry as? Map<*, *> ?: return@forEach
            val providerName = (map["providerId"] ?: map["provider"] ?: map["name"] ?: map["id"])
                ?.toString()?.trim()?.lowercase().orEmpty()
            if (providerName.isNotEmpty()) {
                val epItems = extractEpisodesForTrack(map, audioTrack)
                if (epItems.isNotEmpty()) {
                    val parsed = parseEpisodeItems(
                        rawList = epItems,
                        providerName = providerName,
                        audioTrack = audioTrack,
                        bucketHasHindi = hasExplicitHindiBucket(map),
                    )
                    if (parsed.isNotEmpty()) {
                        out.add(UpstreamEpisodeBucket(providerName, parsed))
                    }
                }
            }
        }
    }

    private fun extractEpisodesForTrack(node: Any?, audioTrack: AnimeAudioTrack): List<*> {
        val trackKey = audioTrack.apiParam
        return when (node) {
            is List<*> -> node
            is Map<*, *> -> {
                val episodesField = node["episodes"]
                when (episodesField) {
                    is List<*> -> episodesField
                    is Map<*, *> -> when (audioTrack) {
                        AnimeAudioTrack.HINDI -> findHindiList(episodesField)
                            ?: (episodesField["dub"] as? List<*>)
                            ?: (episodesField["sub"] as? List<*>)
                            ?: emptyList<Any>()
                        AnimeAudioTrack.DUB -> (episodesField["dub"] as? List<*>)
                            ?: emptyList<Any>()
                        AnimeAudioTrack.SUB -> (episodesField[trackKey] as? List<*>)
                            ?: (episodesField["sub"] as? List<*>)
                            ?: emptyList<Any>()
                    }
                    else -> when (audioTrack) {
                        AnimeAudioTrack.HINDI -> findHindiList(node)
                            ?: (node["dub"] as? List<*>)
                            ?: (node["sub"] as? List<*>)
                            ?: emptyList<Any>()
                        else -> (node[trackKey] as? List<*>) ?: emptyList<Any>()
                    }
                }
            }
            else -> emptyList<Any>()
        }
    }

    private fun hasExplicitHindiBucket(node: Any?): Boolean {
        val map = node as? Map<*, *> ?: return false
        if (findHindiList(map)?.isNotEmpty() == true) return true
        val episodesField = map["episodes"] as? Map<*, *> ?: return false
        return findHindiList(episodesField)?.isNotEmpty() == true
    }

    private fun findHindiList(map: Map<*, *>): List<*>? {
        for (key in HINDI_TRACK_KEYS) {
            val found = map[key] as? List<*>
            if (!found.isNullOrEmpty()) return found
        }
        return map.entries.firstOrNull { (k, v) ->
            val key = k?.toString()?.trim()?.lowercase().orEmpty()
            v is List<*> && v.isNotEmpty() && (key.contains("hindi") || key == "hi" || key == "hin")
        }?.value as? List<*>
    }

    private fun parseEpisodeItems(
        rawList: List<*>,
        providerName: String,
        audioTrack: AnimeAudioTrack,
        bucketHasHindi: Boolean = false,
    ): List<AnimeEpisode> {
        val isDub = audioTrack == AnimeAudioTrack.DUB
        val isHindi = audioTrack == AnimeAudioTrack.HINDI
        val providerHintHindi = providerName.contains("hindi") || providerName.contains("india")
        return rawList.mapIndexedNotNull { idx, item ->
            val map = item as? Map<*, *> ?: return@mapIndexedNotNull null
            val number = (map["number"] as? Number)?.toInt()
                ?: (map["episode"] as? Number)?.toInt()
                ?: map["number"]?.toString()?.toIntOrNull()
                ?: (idx + 1)
            val rawId = (map["id"] ?: map["episodeId"])?.toString()?.trim()
            val episodeId = rawId?.takeIf { it.isNotEmpty() } ?: "$providerName-$number"
            val title = (map["title"] ?: map["name"])?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "Episode $number"
            val thumb = UrlSecurity.sanitizeHttpsUrlOrNull(
                (map["image"] ?: map["img"] ?: map["thumbnail"])?.toString(),
            )
            val isFiller = (map["isFiller"] as? Boolean) ?: (map["filler"] as? Boolean) ?: false
            val langBlob = listOfNotNull(
                map["languages"]?.toString(),
                map["audio"]?.toString(),
                map["dubLanguages"]?.toString(),
            ).joinToString(" ").lowercase()
            val hasHindiFlag = bucketHasHindi ||
                providerHintHindi ||
                (map["hasHindi"] as? Boolean == true) ||
                (map["hasHindiDub"] as? Boolean == true) ||
                (map["hindi"] as? Boolean == true) ||
                langBlob.contains("hindi") ||
                Regex("""\b(hi|hin)\b""").containsMatchIn(langBlob)

            AnimeEpisode(
                episodeId = episodeId,
                number = number,
                title = title,
                thumbnailUrl = thumb,
                isFiller = isFiller,
                hasSub = !isDub || (map["hasSub"] as? Boolean != false),
                hasDub = isDub || (map["hasDub"] as? Boolean == true),
                hasHindiDub = hasHindiFlag || (isHindi && bucketHasHindi),
            )
        }.sortedBy { it.number }
    }

    private fun extractStringMap(node: Any?, dest: MutableMap<String, String>) {
        val map = node as? Map<*, *> ?: return
        map.forEach { (k, v) ->
            val key = k?.toString()?.trim()
            val value = v?.toString()?.trim()
            if (!key.isNullOrEmpty() && !value.isNullOrEmpty()) {
                dest[key] = value
            }
        }
    }

    private fun collectMaps(node: Any?, dest: MutableList<Map<*, *>>) {
        val list = node as? List<*> ?: return
        list.forEach { item ->
            if (item is Map<*, *>) dest.add(item)
        }
    }

    companion object {
        private val HINDI_TRACK_KEYS = listOf("hindi", "hi", "hin", "hindi-dub", "dub-hi", "hindi_dub")
    }
}
