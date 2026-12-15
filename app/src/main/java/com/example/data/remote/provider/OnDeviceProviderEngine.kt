package com.example.data.remote.provider

import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.StreamQualityOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Normalized stream candidate returned by every on-device [StreamProvider]
 * (Stremio addons, Hindi movie/series extractors, Hindi anime extractors, Sub/Dub anime mirrors).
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
 * Unified query payload passed to every on-device [StreamProvider].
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
}

/**
 * Unified on-device streaming provider contract. Every Stremio addon and modular Hindi/Anime
 * extractor implements this interface and runs on-device via Kotlin Coroutines (`Dispatchers.IO`).
 */
interface StreamProvider {
    val providerId: String
    val displayName: String
    val supportsHindiAudio: Boolean get() = false

    suspend fun isEnabled(): Boolean
    suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate>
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
 * Coordinates all on-device [StreamProvider] instances concurrently on [Dispatchers.IO],
 * applying per-provider timeouts, blocklist hygiene, Hindi-first preference ranking, and
 * clean conversion into [ResolvedPlayback].
 */
class ProviderManager(
    private val providersSupplier: suspend () -> List<StreamProvider>,
    private val perProviderTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
    private val overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
) {
    suspend fun queryAllProviders(query: StreamQuery): List<StreamCandidate> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<StreamCandidate>()
        withTimeoutOrNull(overallTimeoutMs) {
            val enabled = providersSupplier().filter { provider ->
                runCatching { provider.isEnabled() }.getOrDefault(false) &&
                    !StreamContentFilter.isBlockedAddonHost(provider.providerId)
            }
            if (enabled.isEmpty()) return@withTimeoutOrNull

            coroutineScope {
                val channel = Channel<List<StreamCandidate>>(capacity = enabled.size)
                val jobs = enabled.map { provider ->
                    launch(Dispatchers.IO) {
                        val res = withTimeoutOrNull(perProviderTimeoutMs) {
                            try {
                                provider.resolveStreams(query)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                AppLogger.w("ProviderManager", "On-device provider ${provider.providerId} failed", e)
                                emptyList()
                            }
                        }.orEmpty()
                        channel.trySend(res)
                    }
                }

                var received = 0
                var graceDeadlineMs: Long? = null
                while (received < enabled.size) {
                    val waitMs = graceDeadlineMs?.let { (it - System.currentTimeMillis()).coerceAtLeast(1L) }
                    val item = if (waitMs != null) {
                        withTimeoutOrNull(waitMs) { channel.receive() }
                    } else {
                        channel.receive()
                    }
                    if (item == null) break
                    received++
                    if (item.isNotEmpty()) {
                        collected += item
                        if (graceDeadlineMs == null) {
                            graceDeadlineMs = System.currentTimeMillis() + PROGRESSIVE_GRACE_MS
                        }
                    }
                }
                jobs.forEach { it.cancel() }
                channel.close()
                coroutineContext.cancelChildren()
            }
        }

        filterAndRankCandidates(
            candidates = collected,
            preferredAudioLanguage = query.preferredAudioLanguage,
        )
    }

    companion object {
        const val DEFAULT_PROVIDER_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_OVERALL_TIMEOUT_MS: Long = 22_000L
        private const val PROGRESSIVE_GRACE_MS: Long = 350L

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
                    // Hindi-first fallback preference when user chose Hindi or Auto with Hindi streams available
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
}

/**
 * Multi-addon Stremio Addon Protocol engine implementing [StreamProvider] across all
 * enabled HTTPS Stremio addon manifests (IndiaStreams, DesiFlix, WebStreamr, user-added addons).
 */
class StremioAddonEngine(
    private val addonsSupplier: suspend () -> List<StremioAddonProvider>,
) : StreamProvider {
    override val providerId: String = "stremio_addon_engine"
    override val displayName: String = "Stremio Addons"
    override val supportsHindiAudio: Boolean = true

    override suspend fun isEnabled(): Boolean =
        addonsSupplier().any { it.isConfigured() }

    suspend fun fetchManifests(): List<StremioManifestSummary> = coroutineScope {
        addonsSupplier().map { addon ->
            async(Dispatchers.IO) { runCatching { addon.fetchManifest(forceRefresh = false) }.getOrNull() }
        }.awaitAll().filterNotNull()
    }

    suspend fun fetchCatalog(
        type: String,
        catalogId: String = "top",
        searchQuery: String? = null,
    ): List<MediaItem> = coroutineScope {
        addonsSupplier().map { addon ->
            async(Dispatchers.IO) {
                runCatching { addon.fetchCatalog(type, catalogId, searchQuery) }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten().distinctBy { it.exactId }
    }

    suspend fun fetchMeta(type: String, id: String): StremioMetaSummaryDto? {
        for (addon in addonsSupplier()) {
            val meta = runCatching { addon.fetchMeta(type, id) }.getOrNull()
            if (meta != null) return meta
        }
        return null
    }

    suspend fun fetchSubtitles(
        isSeries: Boolean,
        imdbOrContentId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
    ): List<ExternalSubtitleTrack> = coroutineScope {
        addonsSupplier().map { addon ->
            async(Dispatchers.IO) {
                runCatching {
                    addon.fetchSubtitles(isSeries, imdbOrContentId, seasonNumber, episodeNumber)
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten().distinctBy { it.url }
    }

    override suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<StreamCandidate>()
        withTimeoutOrNull(ProviderManager.DEFAULT_OVERALL_TIMEOUT_MS) {
            val addons = addonsSupplier().filter { it.isConfigured() }
            if (addons.isEmpty()) return@withTimeoutOrNull

            coroutineScope {
                val channel = Channel<List<StreamCandidate>>(capacity = addons.size)
                val jobs = addons.map { addon ->
                    launch(Dispatchers.IO) {
                        val items = withTimeoutOrNull(ProviderManager.DEFAULT_PROVIDER_TIMEOUT_MS) {
                            when (val res = addon.resolveByQuery(query)) {
                                is PlaybackResolutionResult.Success -> playbackToCandidates(res.playback, addon.providerId)
                                is PlaybackResolutionResult.Failure -> emptyList()
                            }
                        }.orEmpty()
                        channel.trySend(items)
                    }
                }
                var received = 0
                var graceDeadlineMs: Long? = null
                while (received < addons.size) {
                    val waitMs = graceDeadlineMs?.let { (it - System.currentTimeMillis()).coerceAtLeast(1L) }
                    val item = if (waitMs != null) {
                        withTimeoutOrNull(waitMs) { channel.receive() }
                    } else {
                        channel.receive()
                    }
                    if (item == null) break
                    received++
                    if (item.isNotEmpty()) {
                        collected += item
                        if (graceDeadlineMs == null) {
                            graceDeadlineMs = System.currentTimeMillis() + 350L
                        }
                    }
                }
                jobs.forEach { it.cancel() }
                channel.close()
                coroutineContext.cancelChildren()
            }
        }

        ProviderManager.filterAndRankCandidates(collected, query.preferredAudioLanguage)
    }

    private fun playbackToCandidates(
        playback: ResolvedPlayback,
        sourceName: String,
    ): List<StreamCandidate> {
        val out = mutableListOf<StreamCandidate>()
        val primaryLangs = playback.audioLanguages.ifEmpty {
            StreamLanguageDetector.detectLanguages(
                listOfNotNull(playback.title, playback.activeAudioVariantId, sourceName).joinToString(" "),
            )
        }
        out += StreamCandidate(
            url = playback.streamUrl,
            quality = playback.availableQualities.firstOrNull { it.streamUrl == playback.streamUrl }?.label ?: "Auto",
            resolutionHeight = playback.availableQualities.firstOrNull { it.streamUrl == playback.streamUrl }?.resolutionHeight,
            audioLanguages = primaryLangs,
            subtitles = playback.externalSubtitles,
            headers = playback.effectiveHeadersMap(),
            sourceName = sourceName,
            isDirectPlayable = true,
            mimeType = playback.mimeType,
            standaloneAudioUrl = playback.standaloneAudioUrl,
            standaloneAudioLanguage = playback.standaloneAudioLanguage,
            providerId = playback.providerId ?: sourceName,
        )
        playback.availableAudioVariants.forEach { variant ->
            val langs = StreamLanguageDetector.detectLanguages(
                "${variant.label} ${variant.languageCode.orEmpty()}",
            )
            out += StreamCandidate(
                url = variant.streamUrl,
                quality = variant.label,
                resolutionHeight = StreamLanguageDetector.parseResolutionHeight(variant.label),
                audioLanguages = langs,
                subtitles = variant.subtitles.ifEmpty { playback.externalSubtitles },
                headers = variant.effectiveHeadersMap().ifEmpty { playback.effectiveHeadersMap() },
                sourceName = sourceName,
                isDirectPlayable = true,
                mimeType = variant.mimeType,
                providerId = playback.providerId ?: sourceName,
            )
        }
        playback.availableQualities.forEach { q ->
            if (out.none { it.url == q.streamUrl }) {
                out += StreamCandidate(
                    url = q.streamUrl,
                    quality = q.label,
                    resolutionHeight = q.resolutionHeight,
                    audioLanguages = StreamLanguageDetector.detectLanguages(q.label, primaryLangs),
                    subtitles = playback.externalSubtitles,
                    headers = q.effectiveHeadersMap().ifEmpty { playback.effectiveHeadersMap() },
                    sourceName = sourceName,
                    isDirectPlayable = true,
                    mimeType = q.mimeType,
                    sizeBytes = q.sizeBytes,
                    providerId = playback.providerId ?: sourceName,
                )
            }
        }
        return out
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
