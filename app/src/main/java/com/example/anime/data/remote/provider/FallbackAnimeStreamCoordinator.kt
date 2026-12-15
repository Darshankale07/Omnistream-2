package com.example.anime.data.remote.provider

import com.example.anime.data.local.dao.AnimeStreamCacheDao
import com.example.anime.data.local.entity.AnimeStreamCacheEntity
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.anime.domain.model.AnimeVerifiedBackupStream
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.provider.ProviderCircuitBreaker
import com.example.data.remote.provider.ServerStatusItem
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.classifyCleanServerHealth
import com.example.data.remote.provider.defaultCleanServerMirrors
import com.example.data.remote.provider.formatCleanServerLabel
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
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
 * Orchestrates concurrent probing and automatic failover across registered AnimeStreamProviders
 * (e.g., Anivexa mirrors + Miruro) with a strict 6s per-provider timeout, a hard 12s overall
 * resolver cap, pre-playback verification, and ordered pre-verified backup URLs for silent failover.
 */
class FallbackAnimeStreamCoordinator(
    private val providersSupplier: suspend () -> List<AnimeStreamProvider>,
    private val streamCacheDao: AnimeStreamCacheDao,
    moshi: Moshi,
    private val streamTtlMs: Long = DEFAULT_STREAM_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    val circuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker(clock = clock),
    private val streamVerifier: StreamCandidateVerifier? = null,
    private val perProviderTimeoutMs: Long = DEFAULT_PER_PROVIDER_TIMEOUT_MS,
    private val overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
) {
    constructor(
        providers: List<AnimeStreamProvider>,
        streamCacheDao: AnimeStreamCacheDao,
        moshi: Moshi,
        streamTtlMs: Long = DEFAULT_STREAM_TTL_MS,
        clock: () -> Long = { System.currentTimeMillis() },
        circuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker(clock = clock),
        streamVerifier: StreamCandidateVerifier? = null,
        perProviderTimeoutMs: Long = DEFAULT_PER_PROVIDER_TIMEOUT_MS,
        overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
    ) : this(
        providersSupplier = { providers },
        streamCacheDao = streamCacheDao,
        moshi = moshi,
        streamTtlMs = streamTtlMs,
        clock = clock,
        circuitBreaker = circuitBreaker,
        streamVerifier = streamVerifier,
        perProviderTimeoutMs = perProviderTimeoutMs,
        overallTimeoutMs = overallTimeoutMs,
    )

    private val streamAdapter = moshi.adapter(AnimeResolvedStream::class.java)
    private val subtitlesListType = Types.newParameterizedType(List::class.java, AnimeSubtitleTrack::class.java)
    private val subtitlesAdapter = moshi.adapter<List<AnimeSubtitleTrack>>(subtitlesListType)

    fun resetServerCircuit(providerId: String) {
        circuitBreaker.reset(providerId)
    }

    suspend fun getServerStatuses(activeProviderId: String? = null): List<ServerStatusItem> {
        val now = clock()
        val configured = providersSupplier().filter { it.isConfigured() }.distinctBy { it.providerId }
        if (configured.isEmpty()) {
            return defaultCleanServerMirrors(activeProviderId = activeProviderId)
        }
        return configured.mapIndexed { index, provider ->
            val snap = circuitBreaker.snapshot(provider.providerId)
            val isActive = !activeProviderId.isNullOrBlank() &&
                provider.providerId.equals(activeProviderId, ignoreCase = true)
            val health = classifyCleanServerHealth(
                isActive = isActive,
                snapshot = snap,
                nowMs = now,
            )
            ServerStatusItem(
                id = provider.providerId,
                displayName = formatCleanServerLabel(index),
                health = health,
                isActive = isActive,
            )
        }
    }

    suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    ): AnimeServiceResult<List<AnimeEpisode>> = withContext(Dispatchers.IO) {
        val configured = providersSupplier().filter { it.isConfigured() }
        if (configured.isEmpty()) {
            return@withContext AnimeServiceResult.Failure(AnimeErrorReason.PROVIDER_NOT_CONFIGURED)
        }

        val ordered = circuitBreaker.orderCandidates(configured, idSelector = { it.providerId })
        var lastError = AnimeErrorReason.NETWORK_ERROR
        for (provider in ordered) {
            val start = clock()
            when (val result = provider.getEpisodes(anilistId, audioTrack)) {
                is ProviderResult.Success -> {
                    circuitBreaker.recordSuccess(provider.providerId, (clock() - start).coerceAtLeast(1L))
                    return@withContext AnimeServiceResult.Success(result.data, fromCache = false)
                }

                is ProviderResult.Failure -> {
                    val status = when (result.reason) {
                        AnimeErrorReason.RATE_LIMITED -> 429
                        AnimeErrorReason.NETWORK_ERROR -> 503
                        else -> null
                    }
                    circuitBreaker.recordFailure(provider.providerId, status)
                    AppLogger.w(
                        "StreamCoordinator",
                        "Provider '${result.providerId}' failed episodes (${result.reason}); trying next fallback",
                    )
                    lastError = result.reason
                }
            }
        }
        AnimeServiceResult.Failure(lastError)
    }

    suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
        forceRefresh: Boolean = false,
        preferredProviderId: String? = null,
        excludeProviderIds: Set<String> = emptySet(),
    ): AnimeServiceResult<AnimeResolvedStream> = withContext(Dispatchers.IO) {
        val now = clock()
        val cacheKey = AnimeStreamCacheEntity.buildKey(anilistId, episodeId, audioTrack)
        val configured = providersSupplier().filter { it.isConfigured() }
        val serverIds = configured.map { it.providerId }.distinct()

        if (!forceRefresh && preferredProviderId == null && excludeProviderIds.isEmpty()) {
            val cached = streamCacheDao.getValidStream(cacheKey, nowMs = now)
            if (cached != null && !circuitBreaker.isCircuitOpen(cached.providerId)) {
                val restored = restoreFromEntity(cached)?.copy(availableServers = serverIds)
                if (restored != null && !StreamContentFilter.isBlockedAddonHost(restored.primaryUrl)) {
                    val cacheOk = if (streamVerifier != null) {
                        when (
                            streamVerifier.verify(
                                streamUrl = restored.primaryUrl,
                                headers = restored.headers.toRequestProperties(),
                                expectedDurationSeconds = DEFAULT_ANIME_EPISODE_DURATION_SEC,
                                isLive = false,
                            )
                        ) {
                            is StreamProbeResult.Verified -> true
                            is StreamProbeResult.Rejected -> {
                                streamCacheDao.deleteByKey(cacheKey)
                                false
                            }
                        }
                    } else {
                        true
                    }
                    if (cacheOk) {
                        return@withContext AnimeServiceResult.Success(restored, fromCache = true)
                    }
                } else {
                    streamCacheDao.deleteByKey(cacheKey)
                }
            }
        }

        if (configured.isEmpty()) {
            return@withContext AnimeServiceResult.Failure(AnimeErrorReason.PROVIDER_NOT_CONFIGURED)
        }

        val ordered = circuitBreaker.orderCandidates(
            candidates = configured,
            idSelector = { it.providerId },
            preferredProviderId = preferredProviderId,
            excludeProviderIds = excludeProviderIds,
        )

        fetchFromProviders(
            orderedProviders = ordered,
            allServerIds = serverIds,
            cacheKey = cacheKey,
            anilistId = anilistId,
            episodeNumber = episodeNumber,
            episodeId = episodeId,
            audioTrack = audioTrack,
            now = now,
            preferredProviderId = preferredProviderId,
        )
    }

    /**
     * Called when ExoPlayer receives an HTTP 403/404/410 on an active stream URL.
     * 1. Invalidates the cached stream row immediately.
     * 2. If the failed URL came from cache and hasn't been freshly retried yet, re-fetches once
     *    from the SAME provider before falling back to secondary providers (e.g., amvstrm).
     * 3. Falls back to remaining configured providers matched strictly by anilistId + episodeNumber.
     */
    suspend fun recoverAfterPlaybackHttpError(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        failedProviderId: String,
        wasFromCache: Boolean,
        alreadyRetriedSameProvider: Boolean,
    ): AnimeServiceResult<AnimeResolvedStream> = withContext(Dispatchers.IO) {
        val now = clock()
        val cacheKey = AnimeStreamCacheEntity.buildKey(anilistId, episodeId, audioTrack)
        streamCacheDao.deleteByKey(cacheKey)

        val configured = providersSupplier().filter { it.isConfigured() }
        if (configured.isEmpty()) {
            return@withContext AnimeServiceResult.Failure(AnimeErrorReason.PROVIDER_NOT_CONFIGURED)
        }

        val serverIds = configured.map { it.providerId }.distinct()
        val orderedRecoveryProviders = buildList {
            if (wasFromCache && !alreadyRetriedSameProvider) {
                configured.firstOrNull { it.providerId == failedProviderId }?.let { add(it) }
            } else {
                circuitBreaker.recordFailure(failedProviderId, 503)
            }
            addAll(configured.filter { it.providerId != failedProviderId })
        }

        if (orderedRecoveryProviders.isEmpty()) {
            return@withContext AnimeServiceResult.Failure(AnimeErrorReason.NO_PLAYABLE_STREAM)
        }

        fetchFromProviders(
            orderedProviders = orderedRecoveryProviders,
            allServerIds = serverIds,
            cacheKey = cacheKey,
            anilistId = anilistId,
            episodeNumber = episodeNumber,
            episodeId = episodeId,
            audioTrack = audioTrack,
            now = now,
            preferredProviderId = if (wasFromCache && !alreadyRetriedSameProvider) failedProviderId else null,
        )
    }

    suspend fun invalidateStreamCache(
        anilistId: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
    ) = withContext(Dispatchers.IO) {
        val cacheKey = AnimeStreamCacheEntity.buildKey(anilistId, episodeId, audioTrack)
        streamCacheDao.deleteByKey(cacheKey)
    }

    suspend fun testProviderConnection(
        providerId: String,
        overrideBaseUrl: String? = null,
    ): ProviderHealthResult = withContext(Dispatchers.IO) {
        val provider = providersSupplier().firstOrNull { it.providerId == providerId }
            ?: return@withContext ProviderHealthResult(
                providerId = providerId,
                isHealthy = false,
                statusReason = ProviderHealthStatus.NOT_CONFIGURED,
            )
        provider.testConnection(overrideBaseUrl)
    }

    suspend fun clearStreamCache() = withContext(Dispatchers.IO) {
        streamCacheDao.clearAll()
        circuitBreaker.clearAll()
    }

    private data class VerifiedAnimeCandidate(
        val provider: AnimeStreamProvider,
        val stream: AnimeResolvedStream,
        val latencyMs: Long,
        val intraBackups: List<AnimeVerifiedBackupStream> = emptyList(),
        val isSoftFallback: Boolean = false,
    )

    private suspend fun fetchFromProviders(
        orderedProviders: List<AnimeStreamProvider>,
        allServerIds: List<String>,
        cacheKey: String,
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        now: Long,
        preferredProviderId: String? = null,
    ): AnimeServiceResult<AnimeResolvedStream> {
        // Hard overall 12-second anime resolver timeout so a hung upstream never stalls the app forever
        val boundedResult = withTimeoutOrNull(overallTimeoutMs) {
            fetchFromProvidersInternal(
                orderedProviders = orderedProviders,
                allServerIds = allServerIds,
                cacheKey = cacheKey,
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                episodeId = episodeId,
                audioTrack = audioTrack,
                now = now,
                preferredProviderId = preferredProviderId,
            )
        }
        return boundedResult ?: run {
            AppLogger.w("StreamCoordinator", "Hard ${overallTimeoutMs}ms anime resolver timeout hit for AniList $anilistId Ep $episodeNumber")
            AnimeServiceResult.Failure(AnimeErrorReason.NETWORK_ERROR)
        }
    }

    private suspend fun fetchFromProvidersInternal(
        orderedProviders: List<AnimeStreamProvider>,
        allServerIds: List<String>,
        cacheKey: String,
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        now: Long,
        preferredProviderId: String? = null,
    ): AnimeServiceResult<AnimeResolvedStream> {
        var lastError = AnimeErrorReason.NO_PLAYABLE_STREAM
        val softFallbackPool = java.util.Collections.synchronizedList(mutableListOf<VerifiedAnimeCandidate>())

        val remaining = if (preferredProviderId != null) {
            val chosen = orderedProviders.firstOrNull { it.providerId == preferredProviderId }
            if (chosen != null) {
                val (verifiedList, failure) = probeAnimeBatchConcurrently(
                    batch = listOf(chosen),
                    anilistId = anilistId,
                    episodeNumber = episodeNumber,
                    episodeId = episodeId,
                    audioTrack = audioTrack,
                    softFallbackPool = softFallbackPool,
                )
                val best = verifiedList.firstOrNull()
                if (best != null) {
                    val withBackups = attachAnimeBackups(best, verifiedList)
                    return persistAndReturnSuccess(withBackups, allServerIds, cacheKey, now)
                }
                if (failure != null) lastError = failure
                orderedProviders.filterNot { it.providerId == chosen.providerId }
            } else {
                orderedProviders
            }
        } else {
            orderedProviders
        }

        if (remaining.isEmpty()) {
            val rankedSoft = rankAnimeCandidates(synchronized(softFallbackPool) { softFallbackPool.toList() }, audioTrack)
            val bestSoft = rankedSoft.firstOrNull()
            if (bestSoft != null) {
                val withBackups = attachAnimeBackups(bestSoft, rankedSoft)
                AppLogger.w("StreamCoordinator", "Using HTTP 403 soft-fallback anime stream from ${bestSoft.provider.providerId}")
                return persistAndReturnSuccess(withBackups, allServerIds, cacheKey, now, persistToCache = false)
            }
            return AnimeServiceResult.Failure(lastError)
        }

        val healthy = remaining.filterNot { circuitBreaker.isCircuitOpen(it.providerId) }
        val tripped = remaining.filter { circuitBreaker.isCircuitOpen(it.providerId) }
        val batches = buildList {
            if (healthy.isNotEmpty()) add(healthy)
            if (tripped.isNotEmpty()) add(tripped)
        }

        for (batch in batches) {
            val (verifiedList, failure) = probeAnimeBatchConcurrently(
                batch = batch,
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                episodeId = episodeId,
                audioTrack = audioTrack,
                softFallbackPool = softFallbackPool,
            )
            val best = verifiedList.firstOrNull()
            if (best != null) {
                val withBackups = attachAnimeBackups(best, verifiedList)
                return persistAndReturnSuccess(withBackups, allServerIds, cacheKey, now)
            }
            if (failure != null) lastError = failure
        }

        val rankedSoft = rankAnimeCandidates(synchronized(softFallbackPool) { softFallbackPool.toList() }, audioTrack)
        val bestSoft = rankedSoft.firstOrNull()
        if (bestSoft != null) {
            val withBackups = attachAnimeBackups(bestSoft, rankedSoft)
            AppLogger.w("StreamCoordinator", "0 strictly verified anime streams passed; using HTTP 403 soft-fallback from ${bestSoft.provider.providerId}")
            return persistAndReturnSuccess(withBackups, allServerIds, cacheKey, now, persistToCache = false)
        }

        return AnimeServiceResult.Failure(lastError)
    }

    private suspend fun probeAnimeBatchConcurrently(
        batch: List<AnimeStreamProvider>,
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        softFallbackPool: MutableList<VerifiedAnimeCandidate>? = null,
    ): Pair<List<VerifiedAnimeCandidate>, AnimeErrorReason?> = coroutineScope {
        val channel = Channel<Pair<AnimeStreamProvider, Pair<VerifiedAnimeCandidate?, AnimeErrorReason?>>>(
            capacity = batch.size.coerceAtLeast(1),
        )
        val jobs = batch.map { provider ->
            launch(Dispatchers.IO) {
                val timed = withTimeoutOrNull(perProviderTimeoutMs) {
                    invokeAndVerifyAnimeProvider(
                        provider = provider,
                        anilistId = anilistId,
                        episodeNumber = episodeNumber,
                        episodeId = episodeId,
                        audioTrack = audioTrack,
                        softFallbackPool = softFallbackPool,
                    )
                }
                channel.trySend(timed ?: (provider to (null to AnimeErrorReason.NETWORK_ERROR)))
            }
        }

        val verified = mutableListOf<VerifiedAnimeCandidate>()
        var lastError: AnimeErrorReason? = null
        var received = 0
        var graceDeadlineMs: Long? = null

        while (received < batch.size) {
            val waitMs = graceDeadlineMs?.let { (it - System.currentTimeMillis()).coerceAtLeast(1L) }
            val next = if (waitMs != null) {
                withTimeoutOrNull(waitMs) { channel.receive() }
            } else {
                channel.receive()
            }
            if (next == null) {
                break
            }
            received++
            val (provider, pair) = next
            val cand = pair.first
            val err = pair.second
            if (cand != null) {
                circuitBreaker.recordSuccess(provider.providerId, cand.latencyMs)
                verified += cand
                val hindiSatisfied = audioTrack != AnimeAudioTrack.HINDI ||
                    cand.stream.audioLanguages.any {
                        it.equals("Hindi", true) || it.equals("Dual Audio", true) || it.equals("Multi Audio", true)
                    } ||
                    !cand.stream.standaloneAudioUrl.isNullOrBlank()
                if (hindiSatisfied || batch.size == 1) {
                    break
                }
                if (graceDeadlineMs == null) {
                    graceDeadlineMs = System.currentTimeMillis() + PROGRESSIVE_WIN_GRACE_MS
                }
            } else {
                val reason = err ?: AnimeErrorReason.NO_PLAYABLE_STREAM
                recordAnimeFailure(ProviderResult.Failure(provider.providerId, reason))
                lastError = reason
            }
        }

        jobs.forEach { it.cancel() }
        channel.close()
        coroutineContext.cancelChildren()

        val ranked = rankAnimeCandidates(verified, audioTrack)
        ranked to lastError
    }

    private fun rankAnimeCandidates(
        candidates: List<VerifiedAnimeCandidate>,
        audioTrack: AnimeAudioTrack,
    ): List<VerifiedAnimeCandidate> = candidates.sortedWith(
        compareByDescending<VerifiedAnimeCandidate> { cand ->
            if (audioTrack != AnimeAudioTrack.HINDI) {
                0
            } else {
                val hasHindiMeta = cand.stream.audioLanguages.any {
                    it.equals("Hindi", true) || it.equals("Dual Audio", true) || it.equals("Multi Audio", true)
                } || !cand.stream.standaloneAudioUrl.isNullOrBlank()
                val lowerId = cand.provider.providerId.lowercase()
                val isHindiProvider = lowerId.contains("hindi") || lowerId.contains("animeworld") ||
                    lowerId.contains("animedekho") || lowerId.contains("animesalt") || lowerId.contains("desidub")
                when {
                    hasHindiMeta -> 2
                    isHindiProvider -> 1
                    else -> 0
                }
            }
        }.thenBy { it.latencyMs },
    )

    private suspend fun invokeAndVerifyAnimeProvider(
        provider: AnimeStreamProvider,
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        softFallbackPool: MutableList<VerifiedAnimeCandidate>? = null,
    ): Pair<AnimeStreamProvider, Pair<VerifiedAnimeCandidate?, AnimeErrorReason?>> {
        val start = clock()
        val raw = try {
            provider.getEpisodeStream(
                anilistId = anilistId,
                episodeNumber = episodeNumber,
                episodeId = episodeId,
                audioTrack = audioTrack,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLogger.w("StreamCoordinator", "Provider '${provider.providerId}' threw error", e)
            ProviderResult.Failure(provider.providerId, AnimeErrorReason.NETWORK_ERROR)
        }

        if (raw is ProviderResult.Failure) {
            return provider to (null to raw.reason)
        }

        val resolved = (raw as ProviderResult.Success).data
        val safePrimary = UrlSecurity.sanitizeHttpsUrlOrNull(resolved.primaryUrl)
            ?: return provider to (null to AnimeErrorReason.NO_PLAYABLE_STREAM)

        if (StreamContentFilter.isBlockedAddonHost(safePrimary)) {
            return provider to (null to AnimeErrorReason.NO_PLAYABLE_STREAM)
        }

        val verifier = streamVerifier
        if (verifier == null) {
            val elapsed = (clock() - start).coerceAtLeast(1L)
            val backups = resolved.sources
                .mapNotNull { src ->
                    val safe = UrlSecurity.sanitizeHttpsUrlOrNull(src.url) ?: return@mapNotNull null
                    if (safe == safePrimary || StreamContentFilter.isBlockedAddonHost(safe)) return@mapNotNull null
                    AnimeVerifiedBackupStream(
                        streamUrl = safe,
                        providerId = resolved.providerId,
                        quality = src.quality,
                        isM3u8 = src.isM3u8,
                        headers = resolved.headers,
                        subtitles = resolved.subtitles,
                        latencyMs = elapsed,
                    )
                }
                .distinctBy { it.streamUrl }
                .take(MAX_VERIFIED_BACKUPS)
            return provider to (
                VerifiedAnimeCandidate(
                    provider = provider,
                    stream = resolved.copy(primaryUrl = safePrimary),
                    latencyMs = elapsed,
                    intraBackups = backups,
                ) to null
                )
        }

        // Gather all non-blocked source URLs, pre-sort by audio/quality, probe in parallel batches of 6,
        // and stop early as soon as 3 verified playable streams pass.
        val headersMap = resolved.headers.toRequestProperties()
        data class AnimeProbeCandidate(
            val url: String,
            val quality: String,
            val resolutionHeight: Int,
            val audioPriority: Int,
            val order: Int,
        )

        fun animeCandidateAudioScore(quality: String): Int {
            val lower = quality.lowercase()
            return when (audioTrack) {
                AnimeAudioTrack.HINDI -> if (lower.contains("hindi") || lower.contains("dual") || lower.contains("multi")) 10 else 0
                AnimeAudioTrack.DUB -> if (lower.contains("dub") || lower.contains("eng")) 10 else 0
                AnimeAudioTrack.SUB -> if (lower.contains("sub") || lower.contains("jpn") || lower.contains("japanese")) 10 else 0
            }
        }

        fun parseAnimeHeight(label: String): Int =
            Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE).find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (label.contains("4k", ignoreCase = true) || label.contains("uhd", ignoreCase = true)) 2160 else 0

        val primaryQuality = resolved.sources.firstOrNull { it.url == resolved.primaryUrl }?.quality ?: "Auto"
        val candidates = buildList {
            var order = 0
            add(
                AnimeProbeCandidate(
                    url = safePrimary,
                    quality = primaryQuality,
                    resolutionHeight = parseAnimeHeight(primaryQuality),
                    audioPriority = animeCandidateAudioScore(primaryQuality),
                    order = order++,
                ),
            )
            resolved.sources.forEach { src ->
                val safe = UrlSecurity.sanitizeHttpsUrlOrNull(src.url) ?: return@forEach
                if (safe != safePrimary && !StreamContentFilter.isBlockedAddonHost(safe) && none { it.url == safe }) {
                    add(
                        AnimeProbeCandidate(
                            url = safe,
                            quality = src.quality,
                            resolutionHeight = parseAnimeHeight(src.quality),
                            audioPriority = animeCandidateAudioScore(src.quality),
                            order = order++,
                        ),
                    )
                }
            }
        }.sortedWith(
            compareByDescending<AnimeProbeCandidate> { it.audioPriority }
                .thenByDescending { it.resolutionHeight }
                .thenBy { it.order },
        )

        val probeResults = mutableListOf<Triple<String, String, StreamProbeResult>>()
        val verifiedAccumulator = mutableListOf<Triple<String, String, StreamProbeResult.Verified>>()

        for (batch in candidates.chunked(ANIME_PROBE_BATCH_SIZE)) {
            if (verifiedAccumulator.size >= ANIME_EARLY_STOP_VERIFIED_COUNT) break
            val batchResults = coroutineScope {
                batch.map { cand ->
                    async(Dispatchers.IO) {
                        Triple(
                            cand.url,
                            cand.quality,
                            verifier.verify(
                                streamUrl = cand.url,
                                headers = headersMap,
                                expectedDurationSeconds = DEFAULT_ANIME_EPISODE_DURATION_SEC,
                                isLive = false,
                            ),
                        )
                    }
                }.awaitAll()
            }
            probeResults += batchResults
            batchResults.forEach { (url, quality, res) ->
                when (res) {
                    is StreamProbeResult.Verified -> verifiedAccumulator += Triple(url, quality, res)
                    is StreamProbeResult.Rejected -> {
                        AppLogger.d("StreamCoordinator", "Rejected anime stream $url (${provider.providerId}): ${res.reason}")
                    }
                }
            }
            if (verifiedAccumulator.size >= ANIME_EARLY_STOP_VERIFIED_COUNT) break
        }

        val verifiedSources = verifiedAccumulator.sortedBy { it.third.latencyMs }

        if (verifiedSources.isEmpty()) {
            val soft403Sources = probeResults.mapNotNull { (url, quality, res) ->
                val rejected = res as? StreamProbeResult.Rejected ?: return@mapNotNull null
                if (rejected.isSoftFallback403Eligible &&
                    !StreamContentFilter.isBlockedAddonEndpoint(provider.providerId, url)
                ) {
                    url to quality
                } else {
                    null
                }
            }
            if (soft403Sources.isNotEmpty() && softFallbackPool != null) {
                val (primarySoftUrl, _) = soft403Sources.first()
                val elapsed = (clock() - start).coerceAtLeast(1L)
                val softUrlSet = soft403Sources.map { it.first }.toSet()
                val softBackups = soft403Sources.drop(1).map { (url, quality) ->
                    AnimeVerifiedBackupStream(
                        streamUrl = url,
                        providerId = resolved.providerId,
                        quality = quality,
                        isM3u8 = url.contains(".m3u8", ignoreCase = true),
                        headers = resolved.headers,
                        subtitles = resolved.subtitles,
                        latencyMs = elapsed,
                    )
                }
                softFallbackPool += VerifiedAnimeCandidate(
                    provider = provider,
                    stream = resolved.copy(
                        primaryUrl = primarySoftUrl,
                        sources = resolved.sources.filter { it.url in softUrlSet }.ifEmpty { resolved.sources },
                    ),
                    latencyMs = elapsed,
                    intraBackups = softBackups,
                    isSoftFallback = true,
                )
            }
            val rateLimited = probeResults.any { (it.third as? StreamProbeResult.Rejected)?.httpStatus == 429 }
            val reason = if (rateLimited) AnimeErrorReason.RATE_LIMITED else AnimeErrorReason.NO_PLAYABLE_STREAM
            return provider to (null to reason)
        }

        val (_, _, bestProbe) = verifiedSources.first()
        val totalLatency = (clock() - start).coerceAtLeast(bestProbe.latencyMs).coerceAtLeast(1L)
        val verifiedUrlSet = verifiedSources.map { it.first }.toSet()
        val filteredSources = resolved.sources.filter { it.url in verifiedUrlSet }.ifEmpty { resolved.sources }
        val intraBackups = verifiedSources.drop(1).map { (_, quality, probe) ->
            AnimeVerifiedBackupStream(
                streamUrl = probe.resolvedUrl,
                providerId = resolved.providerId,
                quality = quality,
                isM3u8 = (probe.detectedMimeType ?: "").contains("mpegurl", ignoreCase = true) ||
                    probe.resolvedUrl.contains(".m3u8", ignoreCase = true),
                headers = resolved.headers,
                subtitles = resolved.subtitles,
                latencyMs = probe.latencyMs,
            )
        }

        return provider to (
            VerifiedAnimeCandidate(
                provider = provider,
                stream = resolved.copy(
                    primaryUrl = bestProbe.resolvedUrl,
                    sources = filteredSources,
                ),
                latencyMs = totalLatency,
                intraBackups = intraBackups,
            ) to null
            )
    }

    private fun attachAnimeBackups(
        winner: VerifiedAnimeCandidate,
        rankedAll: List<VerifiedAnimeCandidate>,
    ): AnimeResolvedStream {
        val seen = linkedSetOf(winner.stream.primaryUrl)
        val backups = mutableListOf<AnimeVerifiedBackupStream>()

        rankedAll.drop(1).forEach { alt ->
            if (seen.add(alt.stream.primaryUrl) && backups.size < MAX_VERIFIED_BACKUPS) {
                backups += AnimeVerifiedBackupStream(
                    streamUrl = alt.stream.primaryUrl,
                    providerId = alt.stream.providerId,
                    quality = alt.stream.sources.firstOrNull()?.quality ?: "Auto",
                    isM3u8 = alt.stream.primaryUrl.contains(".m3u8", ignoreCase = true),
                    headers = alt.stream.headers,
                    subtitles = alt.stream.subtitles,
                    latencyMs = alt.latencyMs,
                    standaloneAudioUrl = alt.stream.standaloneAudioUrl,
                    standaloneAudioLanguage = alt.stream.standaloneAudioLanguage,
                    audioLanguages = alt.stream.audioLanguages,
                )
            }
        }
        rankedAll.forEach { cand ->
            cand.intraBackups.forEach { b ->
                if (seen.add(b.streamUrl) && backups.size < MAX_VERIFIED_BACKUPS) {
                    backups += b
                }
            }
        }
        return winner.stream.copy(verifiedBackups = backups)
    }

    private fun recordAnimeFailure(failure: ProviderResult.Failure) {
        val status = when (failure.reason) {
            AnimeErrorReason.RATE_LIMITED -> 429
            AnimeErrorReason.NETWORK_ERROR -> 503
            else -> null
        }
        circuitBreaker.recordFailure(failure.providerId, status)
        AppLogger.w(
            "StreamCoordinator",
            "Provider '${failure.providerId}' failed stream (${failure.reason}); continuing parallel failover",
        )
    }

    private suspend fun persistAndReturnSuccess(
        resolved: AnimeResolvedStream,
        allServerIds: List<String>,
        cacheKey: String,
        now: Long,
        persistToCache: Boolean = true,
    ): AnimeServiceResult.Success<AnimeResolvedStream> {
        val sanitizedHeaders = resolved.headers.sanitized()
        val normalized = resolved.copy(
            headers = sanitizedHeaders,
            availableServers = allServerIds,
        )
        if (persistToCache) {
            val json = streamAdapter.toJson(normalized)
            val subtitlesJson = subtitlesAdapter.toJson(normalized.subtitles)
            streamCacheDao.upsertStream(
                AnimeStreamCacheEntity(
                    cacheKey = cacheKey,
                    anilistId = normalized.anilistId,
                    episodeNumber = normalized.episodeNumber,
                    episodeId = normalized.episodeId,
                    audioTrack = normalized.audioTrack.name,
                    providerId = normalized.providerId,
                    primaryUrl = normalized.primaryUrl,
                    refererHeader = sanitizedHeaders.referer,
                    originHeader = sanitizedHeaders.origin,
                    userAgentHeader = sanitizedHeaders.userAgent,
                    cookieHeader = sanitizedHeaders.cookie,
                    subtitlesJson = subtitlesJson,
                    payloadJson = json,
                    cachedAt = now,
                    expiresAt = now + streamTtlMs,
                ),
            )
            streamCacheDao.pruneExpired(now)
        }
        return AnimeServiceResult.Success(normalized, fromCache = false)
    }

    private fun restoreFromEntity(entity: AnimeStreamCacheEntity): AnimeResolvedStream? {
        val decoded = try {
            streamAdapter.fromJson(entity.payloadJson)
        } catch (_: Exception) {
            null
        } ?: return null

        val columnHeaders = AnimeStreamHeaders(
            referer = entity.refererHeader,
            origin = entity.originHeader,
            userAgent = entity.userAgentHeader,
            cookie = entity.cookieHeader,
        ).sanitized()
        val effectiveHeaders = if (
            columnHeaders.referer != null ||
            columnHeaders.origin != null ||
            columnHeaders.userAgent != null ||
            columnHeaders.cookie != null
        ) {
            columnHeaders
        } else {
            decoded.headers.sanitized()
        }

        val columnSubtitles = try {
            subtitlesAdapter.fromJson(entity.subtitlesJson).orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        val effectiveSubtitles = columnSubtitles.ifEmpty { decoded.subtitles }

        return decoded.copy(
            episodeNumber = entity.episodeNumber,
            headers = effectiveHeaders,
            subtitles = effectiveSubtitles,
        )
    }

    companion object {
        // Short 15-minute TTL for expiring HLS stream links
        const val DEFAULT_STREAM_TTL_MS: Long = 15L * 60L * 1000L
        const val DEFAULT_PER_PROVIDER_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_OVERALL_TIMEOUT_MS: Long = 22_000L
        const val MAX_VERIFIED_BACKUPS: Int = 5
        const val ANIME_PROBE_BATCH_SIZE: Int = 6
        const val ANIME_EARLY_STOP_VERIFIED_COUNT: Int = 3
        private const val PROGRESSIVE_WIN_GRACE_MS: Long = 350L
        private const val DEFAULT_ANIME_EPISODE_DURATION_SEC: Long = 1_440L
    }
}
