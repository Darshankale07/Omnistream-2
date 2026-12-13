package com.example.anime.data.remote.provider

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.provider.StreamContentFilter
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Primary provider adapter wired to the live Anivexa-API routes:
 * - Episodes: `GET {baseUrl}/episodes/{anilistId}` (multi-provider response)
 * - Stream:   `GET {baseUrl}/watch/{provider}/{anilistId}/{sub|dub}/{provider}-{ep}`
 *
 * Probes upstream anime providers concurrently under a strict per-upstream timeout (5.5s)
 * and a hard 12-second overall resolver deadline so a hung upstream scraper never stalls playback.
 */
class AnivexaStreamProvider(
    httpClient: OkHttpClient,
    moshi: Moshi,
    private val baseUrlProvider: suspend () -> String?,
    override val providerId: String = PROVIDER_ID,
    private val preferredUpstreamIndex: Int = 0,
    private val serverHint: String? = null,
    private val perUpstreamTimeoutMs: Long = DEFAULT_PER_UPSTREAM_TIMEOUT_MS,
    private val overallHardTimeoutMs: Long = DEFAULT_HARD_OVERALL_TIMEOUT_MS,
) : AnimeStreamProvider {

    private val fastHttpClient: OkHttpClient = httpClient.newBuilder()
        .apply {
            // Prevent multi-attempt retry loops from hanging past the 12s anime resolver cap
            interceptors().removeAll { it.javaClass.simpleName.contains("Retry", ignoreCase = true) }
        }
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(perUpstreamTimeoutMs.coerceAtLeast(1_500L), TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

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

        val buckets = withTimeoutOrNull(overallHardTimeoutMs) {
            fetchAndCacheBuckets(baseUrl, anilistId, audioTrack)
        } ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)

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

        // Strict overall 12s deadline across catalog fetch + concurrent upstream watch scraping
        withTimeoutOrNull(overallHardTimeoutMs) {
            resolveEpisodeStreamBounded(
                baseUrl = baseUrl,
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                episodeId = episodeId,
                audioTrack = audioTrack,
            )
        } ?: run {
            AppLogger.w("AnivexaProvider", "Hard ${overallHardTimeoutMs}ms resolver timeout hit for $providerId Ep $episodeNumber")
            ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)
        }
    }

    private suspend fun resolveEpisodeStreamBounded(
        baseUrl: String,
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<AnimeResolvedStream> {
        val cacheKey = anilistId to audioTrack
        val buckets = upstreamCatalogCache[cacheKey]
            ?: withTimeoutOrNull(perUpstreamTimeoutMs) {
                fetchAndCacheBuckets(baseUrl, anilistId, audioTrack)
            }.orEmpty()

        val preferredPrefix = extractProviderPrefix(episodeId, episodeNumber)
        val rawCandidates = buildList {
            val matchingBuckets = buckets.filter { bucket ->
                bucket.episodes.any { it.number == episodeNumber }
            }
            if (preferredPrefix != null && preferredUpstreamIndex == 0) {
                matchingBuckets.firstOrNull { it.providerName == preferredPrefix }?.let { add(it.providerName) }
            }
            matchingBuckets.forEach { bucket ->
                if (bucket.providerName !in this) add(bucket.providerName)
            }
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
            return ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        }

        val trackParamsToTry = when (audioTrack) {
            AnimeAudioTrack.HINDI -> listOf("hindi", "hi", "dub")
            AnimeAudioTrack.DUB -> listOf("dub")
            AnimeAudioTrack.SUB -> listOf("sub")
        }

        // Probe up to 3 upstream providers concurrently so a dead scraper never delays healthy ones
        val primaryTrackParam = trackParamsToTry.first()
        val concurrentOutcome = probeUpstreamsConcurrently(
            baseUrl = baseUrl,
            upstreams = candidateProviders.take(4),
            anilistId = anilistId,
            episodeNumber = episodeNumber,
            audioTrack = audioTrack,
            trackParam = primaryTrackParam,
        )
        if (concurrentOutcome is ProviderResult.Success) {
            return concurrentOutcome
        }

        // For Hindi fallback tracks (e.g., "hi", "dub"), probe concurrently as well within remaining budget
        var lastFailure: ProviderResult.Failure = (concurrentOutcome as? ProviderResult.Failure)
            ?: ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
        for (fallbackTrackParam in trackParamsToTry.drop(1)) {
            val nextOutcome = probeUpstreamsConcurrently(
                baseUrl = baseUrl,
                upstreams = candidateProviders.take(4),
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                audioTrack = audioTrack,
                trackParam = fallbackTrackParam,
            )
            if (nextOutcome is ProviderResult.Success) {
                return nextOutcome
            }
            if (nextOutcome is ProviderResult.Failure) {
                lastFailure = nextOutcome
            }
        }

        return lastFailure
    }

    private suspend fun probeUpstreamsConcurrently(
        baseUrl: String,
        upstreams: List<String>,
        anilistId: Int,
        episodeNumber: Int,
        audioTrack: AnimeAudioTrack,
        trackParam: String,
    ): ProviderResult<AnimeResolvedStream> = coroutineScope {
        val deferreds = upstreams.map { upstream ->
            async(Dispatchers.IO) {
                withTimeoutOrNull(perUpstreamTimeoutMs) {
                    fetchSingleUpstreamWatch(
                        baseUrl = baseUrl,
                        upstream = upstream,
                        anilistId = anilistId,
                        episodeNumber = episodeNumber,
                        audioTrack = audioTrack,
                        trackParam = trackParam,
                    )
                } ?: ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)
            }
        }
        val results = deferreds.awaitAll()
        val firstSuccess = results.firstOrNull { it is ProviderResult.Success } as? ProviderResult.Success
        if (firstSuccess != null) {
            return@coroutineScope firstSuccess
        }
        val lastFailure = results.filterIsInstance<ProviderResult.Failure>().lastOrNull()
        lastFailure ?: ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
    }

    private fun fetchSingleUpstreamWatch(
        baseUrl: String,
        upstream: String,
        anilistId: Int,
        episodeNumber: Int,
        audioTrack: AnimeAudioTrack,
        trackParam: String,
    ): ProviderResult<AnimeResolvedStream> {
        val encodedProvider = encodeSegment(upstream)
        val encodedEpSlug = encodeSegment("$upstream-$episodeNumber")
        val serverQuery = serverHint?.takeIf { it.isNotBlank() }?.let { "?server=${encodeSegment(it)}" }.orEmpty()
        val watchUrls = buildList {
            if (serverQuery.isNotEmpty()) {
                add("$baseUrl/watch/$encodedProvider/$anilistId/$trackParam/$encodedEpSlug$serverQuery")
            }
            add("$baseUrl/watch/$encodedProvider/$anilistId/$trackParam/$encodedEpSlug")
        }

        var lastError = AnimeErrorReason.NO_PLAYABLE_STREAM
        for (watchUrl in watchUrls) {
            val body = executeGet(watchUrl)
            if (body == null) {
                lastError = AnimeErrorReason.NETWORK_ERROR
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
            val cleanSources = parsed.sources.filterNot { src ->
                StreamContentFilter.isBlockedAddonHost(src.url) ||
                    StreamContentFilter.hasBlockedStreamMetadata(src.quality, null, null)
            }
            if (cleanSources.isEmpty()) {
                lastError = AnimeErrorReason.NO_PLAYABLE_STREAM
                continue
            }
            val preferredSource = cleanSources.firstOrNull { it.isM3u8 } ?: cleanSources.first()
            return ProviderResult.Success(
                AnimeResolvedStream(
                    anilistId = anilistId,
                    episodeNumber = episodeNumber,
                    episodeId = "$upstream-$episodeNumber",
                    audioTrack = audioTrack,
                    providerId = providerId,
                    primaryUrl = preferredSource.url,
                    sources = cleanSources,
                    headers = parsed.headers,
                    subtitles = parsed.subtitles,
                ),
            )
        }
        return ProviderResult.Failure(providerId, lastError)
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

            val probeUrl = "$safeBase/health"
            val startedAt = System.currentTimeMillis()
            try {
                val request = Request.Builder()
                    .url(probeUrl)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                fastHttpClient.newCall(request).execute().use { response ->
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
            fastHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("AnivexaProvider", "HTTP ${response.code} for $url")
                    return null
                }
                response.body?.string()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLogger.w("AnivexaProvider", "Network error calling Anivexa provider", e)
            null
        }
    }

    companion object {
        const val PROVIDER_ID = "anivexa"
        const val DEFAULT_PER_UPSTREAM_TIMEOUT_MS: Long = 5_500L
        const val DEFAULT_HARD_OVERALL_TIMEOUT_MS: Long = 12_000L
    }
}
