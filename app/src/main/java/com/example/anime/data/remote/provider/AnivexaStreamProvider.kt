package com.example.anime.data.remote.provider

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Primary provider adapter wired to the actual Anivexa-API routes:
 * - Episodes: `GET {baseUrl}/episodes/{anilistId}` (multi-provider response)
 * - Stream:   `GET {baseUrl}/watch/{provider}/{anilistId}/{sub|dub}/{provider}-{ep}`
 *
 * Automatically fails over across every upstream provider returned by `/episodes/{anilistId}`
 * before letting [FallbackAnimeStreamCoordinator] fall back to Miruro-API.
 */
class AnivexaStreamProvider(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val baseUrlProvider: suspend () -> String?,
    override val providerId: String = PROVIDER_ID,
    private val preferredUpstreamIndex: Int = 0,
    private val serverHint: String? = null,
) : AnimeStreamProvider {

    private val parser = MultiProviderJsonParser(moshi)
    private val upstreamCatalogCache = ConcurrentHashMap<Pair<Int, AnimeAudioTrack>, List<UpstreamEpisodeBucket>>()

    override suspend fun isConfigured(): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider()) != null

    override suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<List<AnimeEpisode>> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider())?.trimEnd('/')
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.PROVIDER_NOT_CONFIGURED)

        val buckets = fetchAndCacheBuckets(baseUrl, anilistId, audioTrack)
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)

        if (buckets.isEmpty()) {
            return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        }

        // Merge ALL episodes across all upstream providers by exact episode number (never capped!)
        val mergedByNumber = linkedMapOf<Int, AnimeEpisode>()
        buckets.forEach { bucket ->
            bucket.episodes.forEach { ep ->
                val existing = mergedByNumber[ep.number]
                if (existing == null) {
                    mergedByNumber[ep.number] = ep.copy(
                        episodeId = "${bucket.providerName}-${ep.number}",
                    )
                } else {
                    mergedByNumber[ep.number] = existing.copy(
                        hasSub = existing.hasSub || ep.hasSub,
                        hasDub = existing.hasDub || ep.hasDub,
                        hasHindiDub = existing.hasHindiDub || ep.hasHindiDub,
                    )
                }
            }
        }

        val sorted = mergedByNumber.values.sortedBy { it.number }
        if (sorted.isEmpty()) {
            ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        } else {
            ProviderResult.Success(sorted)
        }
    }

    override suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<AnimeResolvedStream> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider())?.trimEnd('/')
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.PROVIDER_NOT_CONFIGURED)

        if (anilistId <= 0 || episodeNumber <= 0) {
            return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        }

        val cacheKey = anilistId to audioTrack
        val buckets = upstreamCatalogCache[cacheKey]
            ?: fetchAndCacheBuckets(baseUrl, anilistId, audioTrack).orEmpty()

        val preferredPrefix = extractProviderPrefix(episodeId, episodeNumber)
        val rawCandidates = buildList {
            // 1. Prioritize providers that actually list this exact episodeNumber
            val matchingBuckets = buckets.filter { bucket ->
                bucket.episodes.any { it.number == episodeNumber }
            }
            if (preferredPrefix != null && preferredUpstreamIndex == 0) {
                matchingBuckets.firstOrNull { it.providerName == preferredPrefix }?.let { add(it.providerName) }
            }
            matchingBuckets.forEach { bucket ->
                if (bucket.providerName !in this) add(bucket.providerName)
            }
            // 2. If episode catalog was empty or lacked an explicit match, fall back to prefix if present
            if (isEmpty() && preferredPrefix != null) {
                add(preferredPrefix)
            }
            if (isEmpty()) {
                buckets.forEach { if (it.providerName !in this) add(it.providerName) }
            }
        }

        val candidateProviders = if (rawCandidates.size > 1 && preferredUpstreamIndex > 0) {
            val offset = preferredUpstreamIndex % rawCandidates.size
            rawCandidates.drop(offset) + rawCandidates.take(offset)
        } else {
            rawCandidates
        }

        if (candidateProviders.isEmpty()) {
            return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        }

        val trackParamsToTry = when (audioTrack) {
            AnimeAudioTrack.HINDI -> listOf("hindi", "hi", "dub")
            AnimeAudioTrack.DUB -> listOf("dub")
            AnimeAudioTrack.SUB -> listOf("sub")
        }

        var lastError = AnimeErrorReason.NO_PLAYABLE_STREAM
        for (upstream in candidateProviders) {
            val encodedProvider = encodeSegment(upstream)
            val encodedEpSlug = encodeSegment("$upstream-$episodeNumber")
            for (trackParam in trackParamsToTry) {
                val serverQuery = serverHint?.takeIf { it.isNotBlank() }?.let { "?server=${encodeSegment(it)}" }.orEmpty()
                val watchUrls = buildList {
                    if (serverQuery.isNotEmpty()) {
                        add("$baseUrl/watch/$encodedProvider/$anilistId/$trackParam/$encodedEpSlug$serverQuery")
                    }
                    add("$baseUrl/watch/$encodedProvider/$anilistId/$trackParam/$encodedEpSlug")
                }

                for (watchUrl in watchUrls) {
                    val body = executeGet(watchUrl)
                    if (body == null) {
                        lastError = AnimeErrorReason.NETWORK_ERROR
                        AppLogger.w("AnivexaProvider", "Upstream '$upstream' ($providerId) failed HTTP for Ep $episodeNumber; trying next")
                        continue
                    }

                    val parsed = parser.parseWatchPayload(body)
                    if (parsed == null) {
                        lastError = AnimeErrorReason.INVALID_RESPONSE
                        continue
                    }
                    if (parsed.hasNonHttpsOnly) {
                        lastError = AnimeErrorReason.NON_HTTPS_BLOCKED
                        continue
                    }
                    if (parsed.sources.isEmpty()) {
                        lastError = AnimeErrorReason.NO_PLAYABLE_STREAM
                        AppLogger.w("AnivexaProvider", "Upstream '$upstream' ($providerId) returned no playable sources; trying next")
                        continue
                    }

                    val preferredSource = parsed.sources.firstOrNull { it.isM3u8 } ?: parsed.sources.first()
                    return@withContext ProviderResult.Success(
                        AnimeResolvedStream(
                            anilistId = anilistId,
                            episodeNumber = episodeNumber,
                            episodeId = "$upstream-$episodeNumber",
                            audioTrack = audioTrack,
                            providerId = providerId,
                            primaryUrl = preferredSource.url,
                            sources = parsed.sources,
                            headers = parsed.headers,
                            subtitles = parsed.subtitles,
                        ),
                    )
                }
            }
        }

        ProviderResult.Failure(providerId, lastError)
    }

    override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult =
        withContext(Dispatchers.IO) {
            val rawUrl = (overrideBaseUrl ?: baseUrlProvider())?.trim().orEmpty()
            if (rawUrl.isEmpty()) {
                return@withContext ProviderHealthResult(
                    providerId = providerId,
                    isHealthy = false,
                    statusReason = ProviderHealthStatus.NOT_CONFIGURED,
                )
            }
            val safeBase = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)?.trimEnd('/')
                ?: return@withContext ProviderHealthResult(
                    providerId = providerId,
                    isHealthy = false,
                    statusReason = ProviderHealthStatus.INVALID_HTTPS_URL,
                )

            val probeUrl = "$safeBase/episodes/$HEALTH_PROBE_ANILIST_ID"
            val startedAt = System.currentTimeMillis()
            try {
                val request = Request.Builder()
                    .url(probeUrl)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                    if (response.isSuccessful) {
                        ProviderHealthResult(
                            providerId = providerId,
                            isHealthy = true,
                            latencyMs = elapsed,
                            statusReason = ProviderHealthStatus.CONNECTED,
                        )
                    } else {
                        ProviderHealthResult(
                            providerId = providerId,
                            isHealthy = false,
                            latencyMs = elapsed,
                            statusReason = ProviderHealthStatus.UNEXPECTED_STATUS,
                        )
                    }
                }
            } catch (e: Exception) {
                val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                AppLogger.w("AnivexaProvider", "Health check failed for Anivexa provider", e)
                ProviderHealthResult(
                    providerId = providerId,
                    isHealthy = false,
                    latencyMs = elapsed,
                    statusReason = ProviderHealthStatus.UNREACHABLE,
                )
            }
        }

    private fun fetchAndCacheBuckets(
        baseUrl: String,
        anilistId: Int,
        audioTrack: AnimeAudioTrack,
    ): List<UpstreamEpisodeBucket>? {
        val url = "$baseUrl/episodes/$anilistId"
        val body = executeGet(url) ?: return null
        val buckets = parser.parseMultiProviderEpisodes(body, audioTrack)
        if (buckets.isNotEmpty()) {
            upstreamCatalogCache[anilistId to audioTrack] = buckets
        }
        return buckets
    }

    private fun extractProviderPrefix(episodeId: String, episodeNumber: Int): String? {
        val clean = episodeId.trim()
        val suffix = "-$episodeNumber"
        if (clean.endsWith(suffix) && clean.length > suffix.length) {
            return clean.removeSuffix(suffix).trim().lowercase().takeIf { it.isNotEmpty() }
        }
        return null
    }

    private fun encodeSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    private fun executeGet(url: String): String? {
        if (!UrlSecurity.isSafeHttpsUrl(url)) return null
        return try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("AnivexaProvider", "HTTP ${response.code} for $url")
                    return null
                }
                response.body?.string()
            }
        } catch (e: Exception) {
            AppLogger.w("AnivexaProvider", "Network error calling Anivexa provider", e)
            null
        }
    }

    companion object {
        const val PROVIDER_ID = "anivexa"
        private const val HEALTH_PROBE_ANILIST_ID = 21
    }
}
