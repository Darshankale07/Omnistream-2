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

/**
 * Automatic fallback provider adapter for Miruro-API:
 * - Resolves episodes via `GET {baseUrl}/episodes/{anilistId}`
 * - Resolves HLS streams strictly by exact `anilistId` + exact `episodeNumber` via
 *   `GET {baseUrl}/sources?episodeId={encodedEpId}&provider={provider}&category={sub|dub}`
 *   with automatic failover across Miruro's upstream providers and `/watch/...` fallback route.
 */
class MiruroStreamProvider(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val baseUrlProvider: suspend () -> String?,
) : AnimeStreamProvider {

    override val providerId: String = PROVIDER_ID

    private val parser = MultiProviderJsonParser(moshi)

    override suspend fun isConfigured(): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider()) != null

    override suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack,
    ): ProviderResult<List<AnimeEpisode>> = withContext(Dispatchers.IO) {
        val baseUrl = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrlProvider())?.trimEnd('/')
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.PROVIDER_NOT_CONFIGURED)

        val buckets = fetchBuckets(baseUrl, anilistId, audioTrack)
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)

        if (buckets.isEmpty()) {
            return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        }

        val merged = linkedMapOf<Int, AnimeEpisode>()
        buckets.forEach { bucket ->
            bucket.episodes.forEach { ep ->
                if (!merged.containsKey(ep.number)) {
                    merged[ep.number] = ep
                }
            }
        }

        val sorted = merged.values.sortedBy { it.number }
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

        // Strict verification: resolve Miruro's exact episode entry by anilistId + exact episodeNumber
        val buckets = fetchBuckets(baseUrl, anilistId, audioTrack)
            ?: return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)

        val matchedCandidates = buckets.mapNotNull { bucket ->
            val match = bucket.episodes.firstOrNull { it.number == episodeNumber } ?: return@mapNotNull null
            bucket.providerName to match
        }
        if (matchedCandidates.isEmpty()) {
            return@withContext ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        }

        var lastError = AnimeErrorReason.NO_PLAYABLE_STREAM
        for ((upstream, matchedEp) in matchedCandidates) {
            val encodedEpId = encodeParam(matchedEp.episodeId)
            val encodedProvider = encodeParam(upstream)
            val candidateUrls = if (audioTrack == AnimeAudioTrack.HINDI) {
                listOf(
                    "$baseUrl/sources?episodeId=$encodedEpId&provider=$encodedProvider&category=hindi",
                    "$baseUrl/sources?episodeId=$encodedEpId&provider=$encodedProvider&category=hi",
                    "$baseUrl/watch/$encodedProvider/$anilistId/hindi/${encodeParam("$upstream-$episodeNumber")}",
                    "$baseUrl/sources?episodeId=$encodedEpId&provider=$encodedProvider&category=dub",
                )
            } else {
                listOf(
                    "$baseUrl/sources?episodeId=$encodedEpId&provider=$encodedProvider&category=${audioTrack.apiParam}",
                    "$baseUrl/watch/$encodedProvider/$anilistId/${audioTrack.apiParam}/${encodeParam("$upstream-$episodeNumber")}",
                )
            }

            for (streamUrl in candidateUrls) {
                val body = executeGet(streamUrl)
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
                if (parsed.sources.isEmpty()) {
                    lastError = AnimeErrorReason.NO_PLAYABLE_STREAM
                    continue
                }

                val preferredSource = parsed.sources.firstOrNull { it.isM3u8 } ?: parsed.sources.first()
                return@withContext ProviderResult.Success(
                    AnimeResolvedStream(
                        anilistId = anilistId,
                        episodeNumber = episodeNumber,
                        episodeId = matchedEp.episodeId,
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
                AppLogger.w("MiruroProvider", "Health check failed for Miruro provider", e)
                ProviderHealthResult(
                    providerId = providerId,
                    isHealthy = false,
                    latencyMs = elapsed,
                    statusReason = ProviderHealthStatus.UNREACHABLE,
                )
            }
        }

    private fun fetchBuckets(
        baseUrl: String,
        anilistId: Int,
        audioTrack: AnimeAudioTrack,
    ): List<UpstreamEpisodeBucket>? {
        val url = "$baseUrl/episodes/$anilistId"
        val body = executeGet(url) ?: return null
        return parser.parseMultiProviderEpisodes(body, audioTrack)
    }

    private fun encodeParam(raw: String): String =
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
                    AppLogger.w("MiruroProvider", "HTTP ${response.code} for $url")
                    return null
                }
                response.body?.string()
            }
        } catch (e: Exception) {
            AppLogger.w("MiruroProvider", "Network error calling Miruro fallback provider", e)
            null
        }
    }

    companion object {
        const val PROVIDER_ID = "miruro"
        private const val HEALTH_PROBE_ANILIST_ID = 21
    }
}
