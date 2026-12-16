package com.example.data.remote.provider

import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.core.UrlSecurity
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.StreamQualityOption

/**
 * Normalized stream candidate returned by every on-device provider extractor
 * (Stremio addons, JS plugins, MovieBox/HTTP providers).
 */
data class StreamCandidate(
    val url: String,
    val quality: String = "Auto",
    val resolutionHeight: Int? = null,
    val audioLanguages: List<String> = emptyList(),
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val sourceName: String,
    val isDirectPlayable: Boolean = true,
    val mimeType: String = inferMimeTypeFromUrl(url),
    val standaloneAudioUrl: String? = null,
    val standaloneAudioLanguage: String? = null,
    val sizeBytes: Long? = null,
    val providerId: String = sourceName.lowercase().replace(Regex("[^a-z0-9]+"), "_"),
) {
    val hasHindiAudio: Boolean
        get() = audioLanguages.any {
            it.equals("Hindi", ignoreCase = true) ||
                it.equals("Dual Audio", ignoreCase = true) ||
                it.equals("Multi Audio", ignoreCase = true) ||
                it.equals("hi", ignoreCase = true)
        } || standaloneAudioLanguage.equals("Hindi", ignoreCase = true) ||
            standaloneAudioLanguage.equals("hi", ignoreCase = true)

    companion object {
        fun inferMimeTypeFromUrl(url: String): String {
            val lower = url.lowercase()
            return when {
                lower.contains(".m3u8") -> "application/x-mpegURL"
                lower.contains(".mpd") -> "application/dash+xml"
                lower.contains(".mkv") -> "video/x-matroska"
                lower.contains(".webm") -> "video/webm"
                else -> "video/mp4"
            }
        }
    }
}

/**
 * Unified query payload passed across [StreamOrchestrator] and all [MediaStreamProvider] adapters.
 */
data class StreamQuery(
    val exactId: String,
    val source: MediaSource,
    val title: String = "",
    val year: String? = null,
    val imdbId: String? = null,
    val tmdbId: String? = null,
    val anilistId: Int? = null,
    val malId: Int? = null,
    val kitsuId: Int? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.HINDI,
    val episodeId: String? = null,
) {
    val effectiveImdbId: String?
        get() = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?: exactId.trim().takeIf { it.startsWith("tt", ignoreCase = true) }

    val effectiveTmdbId: String?
        get() {
            val explicit = tmdbId?.trim()?.removePrefix("tmdb:")?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            if (explicit != null) return explicit
            val trimmed = exactId.trim()
            return when {
                trimmed.startsWith("tmdb:", ignoreCase = true) ->
                    trimmed.substringAfter(':').trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                source != MediaSource.ANIME && trimmed.isNotEmpty() && trimmed.all(Char::isDigit) -> trimmed
                else -> null
            }
        }

    val searchTitle: String
        get() = title.trim().ifBlank { exactId.trim() }

    companion object {
        private val COLON_SEASON_EP_REGEX = Regex("""(?:^|:)(?:tt\d+|tmdb:\d+|\d+):(\d+):(\d+)$""", RegexOption.IGNORE_CASE)
        private val S_E_REGEX = Regex("""s(\d+)[\s:._-]*e(\d+)""", RegexOption.IGNORE_CASE)

        fun parseSeasonAndEpisodeFromId(episodeId: String?, fallbackEpisode: Int): Pair<Int, Int> {
            val trimmed = episodeId?.trim().orEmpty()
            if (trimmed.isNotEmpty()) {
                COLON_SEASON_EP_REGEX.find(trimmed)?.let { m ->
                    val s = m.groupValues[1].toIntOrNull()
                    val e = m.groupValues[2].toIntOrNull()
                    if (s != null && s > 0 && e != null && e > 0) return s to e
                }
                S_E_REGEX.find(trimmed)?.let { m ->
                    val s = m.groupValues[1].toIntOrNull()
                    val e = m.groupValues[2].toIntOrNull()
                    if (s != null && s > 0 && e != null && e > 0) return s to e
                }
            }
            return 1 to fallbackEpisode.coerceAtLeast(1)
        }
    }
}

/**
 * Detects canonical audio language tags (`Hindi`, `English`, `Japanese`, `Dual Audio`, `Multi Audio`,
 * `Tamil`, `Telugu`, etc.) from stream labels, file names, or extractor metadata.
 */
object StreamLanguageDetector {
    private val HINDI_REGEX = Regex("""\b(hindi|hin|hi-in|desi|bollywood|hindidub|hindi[\s._-]?dub)\b""", RegexOption.IGNORE_CASE)
    private val DUAL_AUDIO_REGEX = Regex("""\b(dual[\s._-]?audio|dual[\s._-]?lang|hi\+en|hin\+eng)\b""", RegexOption.IGNORE_CASE)
    private val MULTI_AUDIO_REGEX = Regex("""\b(multi[\s._-]?audio|multi[\s._-]?lang|multi[\s._-]?dub)\b""", RegexOption.IGNORE_CASE)
    private val ENGLISH_REGEX = Regex("""\b(english|eng|en-us|en-gb|eng[\s._-]?dub)\b""", RegexOption.IGNORE_CASE)
    private val JAPANESE_REGEX = Regex("""\b(japanese|jpn|jap|subbed|raw)\b""", RegexOption.IGNORE_CASE)
    private val TAMIL_REGEX = Regex("""\b(tamil|tam)\b""", RegexOption.IGNORE_CASE)
    private val TELUGU_REGEX = Regex("""\b(telugu|tel)\b""", RegexOption.IGNORE_CASE)
    private val MALAYALAM_REGEX = Regex("""\b(malayalam|mal)\b""", RegexOption.IGNORE_CASE)
    private val KANNADA_REGEX = Regex("""\b(kannada|kan)\b""", RegexOption.IGNORE_CASE)

    fun detectLanguages(text: String, fallbackLanguages: List<String> = emptyList()): List<String> {
        val tags = linkedSetOf<String>()
        if (text.isNotBlank()) {
            if (HINDI_REGEX.containsMatchIn(text)) tags += "Hindi"
            if (DUAL_AUDIO_REGEX.containsMatchIn(text)) {
                tags += "Dual Audio"
                if ("Hindi" !in tags) tags += "Hindi"
            }
            if (MULTI_AUDIO_REGEX.containsMatchIn(text)) {
                tags += "Multi Audio"
            }
            if (ENGLISH_REGEX.containsMatchIn(text)) tags += "English"
            if (JAPANESE_REGEX.containsMatchIn(text)) tags += "Japanese"
            if (TAMIL_REGEX.containsMatchIn(text)) tags += "Tamil"
            if (TELUGU_REGEX.containsMatchIn(text)) tags += "Telugu"
            if (MALAYALAM_REGEX.containsMatchIn(text)) tags += "Malayalam"
            if (KANNADA_REGEX.containsMatchIn(text)) tags += "Kannada"
        }
        if (tags.isEmpty()) {
            fallbackLanguages.forEach { code ->
                canonicalLabel(code)?.let { tags += it }
            }
        }
        return tags.toList()
    }

    fun canonicalLabel(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "hi", "hin", "hindi" -> "Hindi"
        "en", "eng", "english" -> "English"
        "ja", "jpn", "jap", "japanese" -> "Japanese"
        "ta", "tam", "tamil" -> "Tamil"
        "te", "tel", "telugu" -> "Telugu"
        "ml", "mal", "malayalam" -> "Malayalam"
        "kn", "kan", "kannada" -> "Kannada"
        "dual", "dual audio" -> "Dual Audio"
        "multi", "multi audio" -> "Multi Audio"
        else -> null
    }

    fun matchesPreference(candidate: StreamCandidate, pref: AudioLanguagePreference): Boolean {
        if (pref == AudioLanguagePreference.AUTO) return false
        if (pref == AudioLanguagePreference.HINDI && candidate.hasHindiAudio) return true
        return candidate.audioLanguages.any { pref.matchesLanguage(it) } ||
            pref.matchesLanguage(candidate.standaloneAudioLanguage)
    }

    fun parseResolutionHeight(text: String): Int? {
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
}

/**
 * Shared HTTPS sanitization, blocklist filtering, deduplication, and audio/quality ranking
 * for [StreamCandidate] batches.
 */
object StreamCandidateRanker {
    fun filterAndRankCandidates(
        candidates: List<StreamCandidate>,
        preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.HINDI,
    ): List<StreamCandidate> {
        val cleaned = candidates.mapNotNull { candidate ->
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(candidate.url) ?: return@mapNotNull null
            if (StreamContentFilter.isBlockedAddonHost(safeUrl)) return@mapNotNull null
            if (StreamContentFilter.hasBlockedStreamMetadata(candidate.sourceName, candidate.quality, null)) {
                return@mapNotNull null
            }
            val safeAudioUrl = candidate.standaloneAudioUrl?.let { UrlSecurity.sanitizeHttpsUrlOrNull(it) }
            candidate.copy(url = safeUrl, standaloneAudioUrl = safeAudioUrl)
        }.distinctBy { it.url }

        return cleaned.sortedWith(
            compareByDescending<StreamCandidate> {
                StreamLanguageDetector.matchesPreference(it, preferredAudioLanguage)
            }.thenByDescending {
                if (preferredAudioLanguage == AudioLanguagePreference.HINDI) it.hasHindiAudio else false
            }.thenByDescending {
                it.isDirectPlayable
            }.thenByDescending {
                it.resolutionHeight ?: StreamLanguageDetector.parseResolutionHeight(it.quality) ?: 0
            }.thenByDescending {
                it.mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
                    it.mimeType.equals("application/dash+xml", ignoreCase = true)
            },
        )
    }
}

/**
 * Helper converting ranked [StreamCandidate] entries into a [ResolvedPlayback] payload
 * compatible with [StreamOrchestrator] and Media3 `MergingMediaSource`.
 */
fun List<StreamCandidate>.toResolvedPlaybackOrNull(
    exactId: String,
    source: MediaSource,
    title: String,
    providerId: String,
    seasonNumber: Int? = null,
    episodeNumber: Int? = null,
): ResolvedPlayback? {
    val primary = firstOrNull() ?: return null
    val qualities = distinctBy { it.url }.map { c ->
        StreamQualityOption(
            label = buildString {
                append(c.quality)
                if (c.hasHindiAudio && !c.quality.contains("Hindi", ignoreCase = true)) {
                    append(" • Hindi")
                }
            },
            resolutionHeight = c.resolutionHeight ?: StreamLanguageDetector.parseResolutionHeight(c.quality),
            streamUrl = c.url,
            mimeType = c.mimeType,
            sizeBytes = c.sizeBytes,
            headers = AnimeStreamHeaders.fromRawMap(c.headers),
            requestHeaders = c.headers,
        )
    }
    val audioVariants = mapIndexedNotNull { idx, c ->
        val primaryLang = c.audioLanguages.firstOrNull() ?: c.standaloneAudioLanguage ?: return@mapIndexedNotNull null
        val code = when {
            primaryLang.equals("Hindi", ignoreCase = true) || primaryLang.equals("Dual Audio", ignoreCase = true) -> "hi"
            primaryLang.equals("English", ignoreCase = true) -> "en"
            primaryLang.equals("Japanese", ignoreCase = true) -> "ja"
            primaryLang.equals("Tamil", ignoreCase = true) -> "ta"
            primaryLang.equals("Telugu", ignoreCase = true) -> "te"
            else -> primaryLang.take(2).lowercase()
        }
        StreamAudioVariant(
            id = "${providerId}_${code}_$idx",
            label = if (c.audioLanguages.isNotEmpty()) c.audioLanguages.joinToString(" / ") else primaryLang,
            languageCode = code,
            streamUrl = c.url,
            mimeType = c.mimeType,
            headers = AnimeStreamHeaders.fromRawMap(c.headers),
            subtitles = c.subtitles,
            requestHeaders = c.headers,
        )
    }.distinctBy { "${it.languageCode}:${it.streamUrl}" }

    val mergedSubs = flatMap { it.subtitles }.distinctBy { it.url }

    return ResolvedPlayback(
        exactId = exactId,
        source = source,
        title = title.ifBlank { exactId },
        streamUrl = primary.url,
        mimeType = primary.mimeType,
        durationSeconds = null,
        isLive = false,
        externalSubtitles = mergedSubs,
        headers = AnimeStreamHeaders.fromRawMap(primary.headers),
        providerId = providerId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        fromCache = false,
        availableAudioVariants = audioVariants,
        activeAudioVariantId = audioVariants.firstOrNull { it.streamUrl == primary.url }?.id,
        availableQualities = qualities,
        requestHeaders = primary.headers,
        standaloneAudioUrl = primary.standaloneAudioUrl,
        standaloneAudioLanguage = primary.standaloneAudioLanguage,
        audioLanguages = primary.audioLanguages,
    )
}
