package com.example.data.remote.provider

import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.local.dao.MediaStreamCacheDao
import com.example.data.local.entity.MediaStreamCacheEntity
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.VerifiedBackupStream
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
import java.util.concurrent.ConcurrentHashMap

enum class ServerHealthBadge(val label: String) {
    ACTIVE("Active"),
    AVAILABLE("Available"),
    BUSY("Busy"),
}

data class ServerStatusItem(
    val id: String,
    val displayName: String,
    val health: ServerHealthBadge,
    val isActive: Boolean = false,
)

data class ProviderHealthSnapshot(
    val providerId: String,
    val consecutiveFailures: Int = 0,
    val averageLatencyMs: Long = 0L,
    val lastHttpStatus: Int? = null,
    val circuitOpenUntilMs: Long = 0L,
) {
    fun isCircuitOpen(nowMs: Long): Boolean = circuitOpenUntilMs > nowMs
}

/**
 * Lightweight in-memory circuit breaker and health router for streaming providers.
 * - Tracks rolling latency and consecutive errors per provider ID.
 * - Trips open for [circuitOpenDurationMs] (default 5 minutes) on HTTP 429 / 5xx or 2+ consecutive failures,
 *   automatically deprioritizing unhealthy servers while routing traffic to healthy mirrors.
 */
class ProviderCircuitBreaker(
    private val circuitOpenDurationMs: Long = DEFAULT_CIRCUIT_OPEN_MS,
    private val consecutiveFailureThreshold: Int = 2,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val stats = ConcurrentHashMap<String, ProviderHealthSnapshot>()

    fun recordSuccess(providerId: String, latencyMs: Long) {
        val clampedLatency = latencyMs.coerceAtLeast(1L)
        stats.compute(providerId) { _, existing ->
            val prevAvg = existing?.averageLatencyMs ?: 0L
            val newAvg = if (prevAvg <= 0L) clampedLatency else (prevAvg * 7 + clampedLatency * 3) / 10
            ProviderHealthSnapshot(
                providerId = providerId,
                consecutiveFailures = 0,
                averageLatencyMs = newAvg,
                lastHttpStatus = 200,
                circuitOpenUntilMs = 0L,
            )
        }
    }

    fun recordFailure(providerId: String, httpStatus: Int? = null) {
        val now = clock()
        stats.compute(providerId) { _, existing ->
            val failures = (existing?.consecutiveFailures ?: 0) + 1
            val isServerOrRateLimit = httpStatus == 403 || httpStatus == 429 || (httpStatus != null && httpStatus >= 500)
            val shouldOpen = isServerOrRateLimit || failures >= consecutiveFailureThreshold
            val openUntil = if (shouldOpen) now + circuitOpenDurationMs else existing?.circuitOpenUntilMs ?: 0L
            ProviderHealthSnapshot(
                providerId = providerId,
                consecutiveFailures = failures,
                averageLatencyMs = existing?.averageLatencyMs ?: 0L,
                lastHttpStatus = httpStatus,
                circuitOpenUntilMs = openUntil,
            )
        }
    }

    fun isCircuitOpen(providerId: String): Boolean {
        val snapshot = stats[providerId] ?: return false
        return snapshot.isCircuitOpen(clock())
    }

    fun snapshot(providerId: String): ProviderHealthSnapshot =
        stats[providerId] ?: ProviderHealthSnapshot(providerId = providerId)

    fun reset(providerId: String) {
        stats.remove(providerId)
    }

    fun clearAll() {
        stats.clear()
    }

    /**
     * Orders candidate providers with healthy servers first (preserving configured priority when healthy,
     * preferring faster servers on ties) and circuit-tripped servers deprioritized to the end.
     */
    fun <T> orderCandidates(
        candidates: List<T>,
        idSelector: (T) -> String,
        preferredProviderId: String? = null,
        excludeProviderIds: Set<String> = emptySet(),
    ): List<T> {
        val now = clock()
        val filtered = candidates.filterNot { idSelector(it) in excludeProviderIds }
        val pool = filtered.ifEmpty { candidates }
        val indexed = pool.mapIndexed { idx, item -> idx to item }
        val healthy = indexed.filter { (_, item) ->
            !(stats[idSelector(item)]?.isCircuitOpen(now) ?: false)
        }
        val tripped = indexed.filter { (_, item) ->
            stats[idSelector(item)]?.isCircuitOpen(now) ?: false
        }

        val sortedHealthy = healthy.sortedWith(
            compareByDescending<Pair<Int, T>> { (_, item) ->
                preferredProviderId != null && idSelector(item) == preferredProviderId
            }.thenBy { (idx, item) ->
                val avg = stats[idSelector(item)]?.averageLatencyMs ?: 0L
                if (avg > 2_500L) idx + 100 else idx
            },
        ).map { it.second }

        val sortedTripped = tripped.sortedBy { (_, item) ->
            stats[idSelector(item)]?.circuitOpenUntilMs ?: Long.MAX_VALUE
        }.map { it.second }

        return sortedHealthy + sortedTripped
    }

    companion object {
        const val DEFAULT_CIRCUIT_OPEN_MS: Long = 5L * 60L * 1000L
    }
}

data class CachedAudioVariantDto(
    val id: String,
    val label: String,
    val languageCode: String? = null,
    val streamUrl: String,
    val mimeType: String = "application/x-mpegURL",
    val referer: String? = null,
    val origin: String? = null,
    val userAgent: String? = null,
    val cookie: String? = null,
)

/**
 * Central resilient backend orchestration engine for Movies & TV Series streams.
 * - Supports ordered failover across multiple HTTPS providers with 5-minute circuit breaking.
 * - Strictly enforces exact ID resolution (`imdbId` or `tmdbId` + season/episode).
 * - Automatically selects the best dubbed/subbed audio variant matching [AudioLanguagePreference].
 * - Evicts cached streams on HTTP 403/404/410, retries once, and fails over to the next healthy server.
 */
class StreamOrchestrator(
    private val providersSupplier: suspend () -> List<MediaStreamProvider>,
    private val streamCacheDao: MediaStreamCacheDao,
    moshi: Moshi,
    val circuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker(),
    val mirrorHealthScorer: MirrorHealthScorer = MirrorHealthScorer(),
    private val cacheTtlMs: Long = MediaStreamCoordinator.DEFAULT_STREAM_CACHE_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val streamVerifier: StreamCandidateVerifier? = null,
    private val perProviderTimeoutMs: Long = DEFAULT_PER_PROVIDER_TIMEOUT_MS,
    private val maxVideoHeightCapProvider: suspend () -> Int? = { null },
    private val overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
) {
    private val subtitleListType = Types.newParameterizedType(List::class.java, CachedSubtitleDto::class.java)
    private val subtitleListAdapter = moshi.adapter<List<CachedSubtitleDto>>(subtitleListType)

    private val variantListType = Types.newParameterizedType(List::class.java, CachedAudioVariantDto::class.java)
    private val variantListAdapter = moshi.adapter<List<CachedAudioVariantDto>>(variantListType)

    suspend fun hasConfiguredProvider(): Boolean =
        providersSupplier().any { it.isConfigured() }

    suspend fun getAvailableServerIds(): List<String> =
        providersSupplier().filter { it.isConfigured() }.map { it.providerId }.distinct()

    fun resetCircuit(providerId: String) {
        circuitBreaker.reset(providerId)
    }

    suspend fun getServerStatuses(activeProviderId: String? = null): List<ServerStatusItem> {
        val now = clock()
        val configuredProviders = providersSupplier()
            .filter { it.isConfigured() }
            .distinctBy { it.providerId }

        if (configuredProviders.isEmpty()) {
            return defaultCleanServerMirrors(activeProviderId = activeProviderId)
        }

        val rankedProviders = configuredProviders.sortedByDescending { provider ->
            mirrorHealthScorer.effectiveHealthScore(provider.providerId, now)
        }

        return rankedProviders.mapIndexed { index, provider ->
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

    suspend fun resolveStream(
        source: MediaSource,
        exactId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.AUTO,
        preferredProviderId: String? = null,
        excludeProviderIds: Set<String> = emptySet(),
        forceRefresh: Boolean = false,
        expectedDurationSeconds: Long? = null,
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        if (cleanId.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val isSeries = source.isSeries
        if (isSeries && ((seasonNumber ?: 0) <= 0 || (episodeNumber ?: 0) <= 0)) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }

        val now = clock()
        mirrorHealthScorer.hydrateIfNeeded()
        val safeSeason = if (isSeries) seasonNumber ?: 1 else 0
        val safeEpisode = if (isSeries) episodeNumber ?: 1 else 0
        val cacheKey = buildCacheKey(source, cleanId, safeSeason, safeEpisode)

        val configuredProviders = providersSupplier()
            .filter { it.isConfigured() && !StreamContentFilter.isBlockedAddonEndpoint(it.providerId, null) }
            .distinctBy { it.providerId }
        val serverIds = configuredProviders.map { it.providerId }

        val activeMaxHeightCap = runCatching { maxVideoHeightCapProvider() }.getOrNull()

        if (!forceRefresh && preferredProviderId == null && excludeProviderIds.isEmpty()) {
            val cached = streamCacheDao.getByKey(cacheKey)
            if (cached != null && cached.expiresAt > now && !circuitBreaker.isCircuitOpen(cached.providerId)) {
                val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(cached.streamUrl)
                if (safeUrl != null && !StreamContentFilter.isBlockedAddonEndpoint(cached.providerId, safeUrl)) {
                    val restored = applyHeightCapToPlayback(
                        playback = restoreFromCache(
                            cached = cached,
                            source = source,
                            exactId = cleanId,
                            preferredAudioLanguage = preferredAudioLanguage,
                            serverIds = serverIds,
                        ),
                        maxHeightCap = activeMaxHeightCap,
                    )
                    val cacheStillValid = if (streamVerifier != null) {
                        when (
                            streamVerifier.verify(
                                streamUrl = restored.streamUrl,
                                headers = restored.effectiveHeadersMap(),
                                expectedDurationSeconds = expectedDurationSeconds,
                                isLive = restored.isLive,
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
                    if (cacheStillValid) {
                        return@withContext PlaybackResolutionResult.Success(restored)
                    }
                } else {
                    streamCacheDao.deleteByKey(cacheKey)
                }
            }
        } else if (forceRefresh) {
            streamCacheDao.deleteByKey(cacheKey)
        }

        if (configuredProviders.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)
        }

        val orderedProviders = circuitBreaker.orderCandidates(
            candidates = configuredProviders,
            idSelector = { it.providerId },
            preferredProviderId = preferredProviderId,
            excludeProviderIds = excludeProviderIds,
        )

        var lastFailure: PlaybackErrorReason = PlaybackErrorReason.NO_PLAYABLE_STREAM
        val softFallbackPool = java.util.Collections.synchronizedList(mutableListOf<VerifiedProviderCandidate>())

        val bounded = withTimeoutOrNull(overallTimeoutMs) {
            val remainingProviders = if (preferredProviderId != null) {
                val chosen = orderedProviders.firstOrNull { it.providerId == preferredProviderId }
                if (chosen != null) {
                    when (
                        val chosenOutcome = probeAndVerifyBatchConcurrently(
                            candidates = listOf(chosen),
                            source = source,
                            exactId = cleanId,
                            isSeries = isSeries,
                            seasonNumber = safeSeason,
                            episodeNumber = safeEpisode,
                            preferredAudioLanguage = preferredAudioLanguage,
                            expectedDurationSeconds = expectedDurationSeconds,
                            nowMs = now,
                            maxHeightCap = activeMaxHeightCap,
                            softFallbackPool = softFallbackPool,
                        )
                    ) {
                        is ParallelProbeOutcome.VerifiedPool -> {
                            val winner = chosenOutcome.rankedWinners.first()
                            val cappedWinnerPlayback = applyHeightCapToPlayback(winner.playback, activeMaxHeightCap)
                            val adapted = finalizeWinningPlayback(
                                provider = winner.provider,
                                playback = cappedWinnerPlayback,
                                verifiedBackups = buildVerifiedBackupList(
                                    primaryUrl = cappedWinnerPlayback.streamUrl,
                                    winners = chosenOutcome.rankedWinners,
                                ),
                                preferredAudioLanguage = preferredAudioLanguage,
                                serverIds = serverIds,
                                cacheKey = cacheKey,
                                cleanId = cleanId,
                                source = source,
                                seasonNumber = safeSeason,
                                episodeNumber = safeEpisode,
                                now = now,
                                maxHeightCap = activeMaxHeightCap,
                            )
                            return@withTimeoutOrNull PlaybackResolutionResult.Success(adapted)
                        }

                        is ParallelProbeOutcome.AllFailed -> {
                            lastFailure = chosenOutcome.lastReason
                        }
                    }
                    orderedProviders.filterNot { it.providerId == chosen.providerId }
                } else {
                    orderedProviders
                }
            } else {
                orderedProviders
            }

            if (remainingProviders.isEmpty()) {
                val fallbackWinner = pickBestSoftFallback(
                    softFallbackPool = softFallbackPool,
                    preferredAudioLanguage = preferredAudioLanguage,
                    maxHeightCap = activeMaxHeightCap,
                )
                if (fallbackWinner != null) {
                    val rankedFallbacks = rankVerifiedCandidates(
                        candidates = synchronized(softFallbackPool) { softFallbackPool.toList() },
                        preferredAudioLanguage = preferredAudioLanguage,
                        maxHeightCap = activeMaxHeightCap,
                    )
                    val capped = applyHeightCapToPlayback(fallbackWinner.playback, activeMaxHeightCap)
                    val adapted = finalizeWinningPlayback(
                        provider = fallbackWinner.provider,
                        playback = capped,
                        verifiedBackups = buildVerifiedBackupList(capped.streamUrl, rankedFallbacks),
                        preferredAudioLanguage = preferredAudioLanguage,
                        serverIds = serverIds,
                        cacheKey = cacheKey,
                        cleanId = cleanId,
                        source = source,
                        seasonNumber = safeSeason,
                        episodeNumber = safeEpisode,
                        now = now,
                        maxHeightCap = activeMaxHeightCap,
                        persistToCache = false,
                    )
                    AppLogger.w(
                        "StreamOrchestrator",
                        "Using HTTP 403 soft-fallback stream from ${fallbackWinner.provider.providerId} for $cleanId",
                    )
                    return@withTimeoutOrNull PlaybackResolutionResult.Success(adapted)
                }
                return@withTimeoutOrNull PlaybackResolutionResult.Failure(lastFailure)
            }

            // Probe healthy providers concurrently first; only try circuit-tripped cooldown providers
            // if every healthy provider fails verification.
            val healthyBatch = remainingProviders
                .filterNot { circuitBreaker.isCircuitOpen(it.providerId) }
                .sortedByDescending { mirrorHealthScorer.effectiveHealthScore(it.providerId, now) }
            val cooldownBatch = remainingProviders.filter { circuitBreaker.isCircuitOpen(it.providerId) }

            val batches = buildList {
                if (healthyBatch.isNotEmpty()) add(healthyBatch)
                if (cooldownBatch.isNotEmpty()) add(cooldownBatch)
            }

            for (batch in batches) {
                when (
                    val outcome = probeAndVerifyBatchConcurrently(
                        candidates = batch,
                        source = source,
                        exactId = cleanId,
                        isSeries = isSeries,
                        seasonNumber = safeSeason,
                        episodeNumber = safeEpisode,
                        preferredAudioLanguage = preferredAudioLanguage,
                        expectedDurationSeconds = expectedDurationSeconds,
                        nowMs = now,
                        maxHeightCap = activeMaxHeightCap,
                        softFallbackPool = softFallbackPool,
                    )
                ) {
                    is ParallelProbeOutcome.VerifiedPool -> {
                        val winner = outcome.rankedWinners.first()
                        val cappedWinnerPlayback = applyHeightCapToPlayback(winner.playback, activeMaxHeightCap)
                        val backups = buildVerifiedBackupList(
                            primaryUrl = cappedWinnerPlayback.streamUrl,
                            winners = outcome.rankedWinners,
                        )
                        val adapted = finalizeWinningPlayback(
                            provider = winner.provider,
                            playback = cappedWinnerPlayback,
                            verifiedBackups = backups,
                            preferredAudioLanguage = preferredAudioLanguage,
                            serverIds = serverIds,
                            cacheKey = cacheKey,
                            cleanId = cleanId,
                            source = source,
                            seasonNumber = safeSeason,
                            episodeNumber = safeEpisode,
                            now = now,
                            maxHeightCap = activeMaxHeightCap,
                        )
                        return@withTimeoutOrNull PlaybackResolutionResult.Success(adapted)
                    }

                    is ParallelProbeOutcome.AllFailed -> {
                        lastFailure = outcome.lastReason
                    }
                }
            }

            val fallbackWinner = pickBestSoftFallback(
                softFallbackPool = softFallbackPool,
                preferredAudioLanguage = preferredAudioLanguage,
                maxHeightCap = activeMaxHeightCap,
            )
            if (fallbackWinner != null) {
                val rankedFallbacks = rankVerifiedCandidates(
                    candidates = synchronized(softFallbackPool) { softFallbackPool.toList() },
                    preferredAudioLanguage = preferredAudioLanguage,
                    maxHeightCap = activeMaxHeightCap,
                )
                val capped = applyHeightCapToPlayback(fallbackWinner.playback, activeMaxHeightCap)
                val adapted = finalizeWinningPlayback(
                    provider = fallbackWinner.provider,
                    playback = capped,
                    verifiedBackups = buildVerifiedBackupList(capped.streamUrl, rankedFallbacks),
                    preferredAudioLanguage = preferredAudioLanguage,
                    serverIds = serverIds,
                    cacheKey = cacheKey,
                    cleanId = cleanId,
                    source = source,
                    seasonNumber = safeSeason,
                    episodeNumber = safeEpisode,
                    now = now,
                    maxHeightCap = activeMaxHeightCap,
                    persistToCache = false,
                )
                AppLogger.w(
                    "StreamOrchestrator",
                    "0 strictly verified streams passed; falling back to HTTP 403 soft-fallback candidate from ${fallbackWinner.provider.providerId} for $cleanId",
                )
                return@withTimeoutOrNull PlaybackResolutionResult.Success(adapted)
            }

            PlaybackResolutionResult.Failure(lastFailure)
        }

        bounded ?: run {
            AppLogger.w("StreamOrchestrator", "Hard ${overallTimeoutMs}ms resolver timeout hit for $cleanId")
            PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
        }
    }

    private data class VerifiedProviderCandidate(
        val provider: MediaStreamProvider,
        val playback: ResolvedPlayback,
        val totalLatencyMs: Long,
        val ewmaScore: Double,
        val backupCandidates: List<VerifiedBackupStream> = emptyList(),
        val isSoftFallback: Boolean = false,
    )

    private sealed interface ParallelProbeOutcome {
        data class VerifiedPool(
            val rankedWinners: List<VerifiedProviderCandidate>,
        ) : ParallelProbeOutcome

        data class AllFailed(
            val lastReason: PlaybackErrorReason,
        ) : ParallelProbeOutcome
    }

    private suspend fun probeAndVerifyBatchConcurrently(
        candidates: List<MediaStreamProvider>,
        source: MediaSource,
        exactId: String,
        isSeries: Boolean,
        seasonNumber: Int,
        episodeNumber: Int,
        preferredAudioLanguage: AudioLanguagePreference,
        expectedDurationSeconds: Long?,
        nowMs: Long,
        maxHeightCap: Int? = null,
        softFallbackPool: MutableList<VerifiedProviderCandidate>? = null,
    ): ParallelProbeOutcome {
        if (candidates.isEmpty()) {
            return ParallelProbeOutcome.AllFailed(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val effectiveTimeoutMs = if (perProviderTimeoutMs == DEFAULT_PER_PROVIDER_TIMEOUT_MS) {
            StreamContentFilter.activeProbeTimeoutMs().coerceIn(3_000L, DEFAULT_PER_PROVIDER_TIMEOUT_MS)
        } else {
            perProviderTimeoutMs
        }

        return coroutineScope {
            val channel = Channel<Pair<MediaStreamProvider, Pair<VerifiedProviderCandidate?, PlaybackErrorReason>>>(
                capacity = candidates.size,
            )
            val jobs = candidates.map { provider ->
                launch(Dispatchers.IO) {
                    val timedOutcome = withTimeoutOrNull(effectiveTimeoutMs) {
                        invokeAndVerifyProvider(
                            provider = provider,
                            source = source,
                            exactId = exactId,
                            isSeries = isSeries,
                            seasonNumber = seasonNumber,
                            episodeNumber = episodeNumber,
                            preferredAudioLanguage = preferredAudioLanguage,
                            expectedDurationSeconds = expectedDurationSeconds,
                            nowMs = nowMs,
                            softFallbackPool = softFallbackPool,
                        )
                    }
                    val result = timedOutcome ?: (
                        provider to Pair<VerifiedProviderCandidate?, PlaybackErrorReason>(
                            null,
                            PlaybackErrorReason.NETWORK_ERROR,
                        )
                        )
                    channel.trySend(result)
                }
            }

            val verified = mutableListOf<VerifiedProviderCandidate>()
            var lastFailure = PlaybackErrorReason.NO_PLAYABLE_STREAM
            var received = 0
            var graceDeadlineMs: Long? = null

            while (received < candidates.size) {
                val waitMs = graceDeadlineMs?.let { (it - System.currentTimeMillis()).coerceAtLeast(1L) }
                val item = if (waitMs != null) {
                    withTimeoutOrNull(waitMs) { channel.receive() }
                } else {
                    channel.receive()
                }
                if (item == null) {
                    // First verified stream already secured; cancel remaining slow/dead providers immediately
                    break
                }
                received++
                val (provider, outcome) = item
                val winner = outcome.first
                val failureReason = outcome.second
                if (winner != null) {
                    circuitBreaker.recordSuccess(provider.providerId, winner.totalLatencyMs)
                    verified += winner
                    if (candidates.size == 1) {
                        break
                    }
                    if (graceDeadlineMs == null) {
                        val graceMs = (effectiveTimeoutMs / 2L).coerceIn(150L, PROGRESSIVE_WIN_GRACE_MS)
                        graceDeadlineMs = System.currentTimeMillis() + graceMs
                    }
                } else {
                    recordProviderFailure(provider.providerId, failureReason)
                    lastFailure = failureReason
                }
            }

            jobs.forEach { it.cancel() }
            channel.close()
            coroutineContext.cancelChildren()

            if (verified.isEmpty()) {
                ParallelProbeOutcome.AllFailed(lastFailure)
            } else {
                val ranked = rankVerifiedCandidates(
                    candidates = verified,
                    preferredAudioLanguage = preferredAudioLanguage,
                    maxHeightCap = maxHeightCap,
                )
                ParallelProbeOutcome.VerifiedPool(ranked)
            }
        }
    }

    private fun rankVerifiedCandidates(
        candidates: List<VerifiedProviderCandidate>,
        preferredAudioLanguage: AudioLanguagePreference,
        maxHeightCap: Int?,
    ): List<VerifiedProviderCandidate> = candidates.sortedWith(
        compareByDescending<VerifiedProviderCandidate> {
            matchesPreferredAudio(it.playback, it.provider.providerId, preferredAudioLanguage)
        }.thenByDescending {
            if (it.ewmaScore >= 0.45) 1 else 0
        }.thenByDescending {
            resolutionScoreForPlayback(it.playback, maxHeightCap)
        }.thenBy {
            val ewmaBonusMs = ((it.ewmaScore - 0.5) * 400.0).toLong()
            (it.totalLatencyMs - ewmaBonusMs).coerceAtLeast(1L)
        },
    )

    private fun pickBestSoftFallback(
        softFallbackPool: List<VerifiedProviderCandidate>,
        preferredAudioLanguage: AudioLanguagePreference,
        maxHeightCap: Int?,
    ): VerifiedProviderCandidate? {
        val snapshot = synchronized(softFallbackPool) { softFallbackPool.toList() }
        if (snapshot.isEmpty()) return null
        return rankVerifiedCandidates(snapshot, preferredAudioLanguage, maxHeightCap).firstOrNull()
    }

    private fun matchesPreferredAudio(
        playback: ResolvedPlayback,
        providerId: String,
        preferredAudioLanguage: AudioLanguagePreference,
    ): Int {
        if (preferredAudioLanguage == AudioLanguagePreference.AUTO) {
            val dynamicLangs = StreamContentFilter.activePreferredAudioLanguages()
            val allAudioTags = (
                playback.audioLanguages +
                    listOfNotNull(playback.standaloneAudioLanguage) +
                    playback.availableAudioVariants.flatMap { listOfNotNull(it.languageCode, it.label, it.id) }
                ).map { it.trim().lowercase() }
            if (allAudioTags.isNotEmpty() && dynamicLangs.isNotEmpty()) {
                val bestRank = dynamicLangs.indexOfFirst { pref ->
                    allAudioTags.any { tag -> tag == pref || tag.contains(pref) }
                }
                if (bestRank >= 0) {
                    return (dynamicLangs.size - bestRank).coerceAtLeast(1)
                }
            }
            return 0
        }
        if (playback.audioLanguages.any { lang ->
                preferredAudioLanguage.matchesLanguage(lang) ||
                    (preferredAudioLanguage == AudioLanguagePreference.HINDI &&
                        (lang.equals("Hindi", true) || lang.equals("Dual Audio", true) || lang.equals("Multi Audio", true)))
            }
        ) {
            return 2
        }
        if (playback.standaloneAudioLanguage != null &&
            preferredAudioLanguage.matchesLanguage(playback.standaloneAudioLanguage)
        ) {
            return 2
        }
        if (playback.availableAudioVariants.any { v ->
                preferredAudioLanguage.matchesLanguage(v.languageCode) ||
                    preferredAudioLanguage.matchesLanguage(v.label) ||
                    preferredAudioLanguage.matchesLanguage(v.id)
            }
        ) {
            return 2
        }
        if (preferredAudioLanguage == AudioLanguagePreference.HINDI) {
            val lowerId = providerId.lowercase()
            if (lowerId.contains("hindi") || lowerId.contains("bolly") || lowerId.contains("desi") ||
                lowerId.contains("vega") || lowerId.contains("hdhub") || lowerId.contains("moviesdrive") ||
                lowerId.contains("multimovies") || lowerId.contains("india")
            ) {
                return 1
            }
        }
        return 0
    }

    private fun resolutionScoreForPlayback(
        playback: ResolvedPlayback,
        maxHeightCap: Int? = null,
    ): Int {
        val heights = playback.availableQualities.mapNotNull { it.resolutionHeight }
        if (maxHeightCap != null && maxHeightCap > 0) {
            val withinCap = heights.filter { it <= maxHeightCap }.maxOrNull()
            if (withinCap != null) {
                // Strongly prefer streams that offer an explicit variant at or below the Mobile Data Saver cap
                return 100 + withinCap
            }
            val minAvailable = heights.minOrNull() ?: return 50
            // Penalize candidates whose lowest resolution exceeds the cap
            return (50 - (minAvailable - maxHeightCap).coerceAtMost(49)).coerceAtLeast(1)
        }
        val maxHeight = heights.maxOrNull() ?: 0
        return when {
            maxHeight >= 1080 -> 3
            maxHeight >= 720 -> 2
            maxHeight >= 480 -> 1
            else -> 0
        }
    }

    internal fun applyHeightCapToPlayback(
        playback: ResolvedPlayback,
        maxHeightCap: Int?,
    ): ResolvedPlayback {
        if (maxHeightCap == null || maxHeightCap <= 0) return playback
        val cappedOption = playback.availableQualities
            .filter { (it.resolutionHeight ?: Int.MAX_VALUE) <= maxHeightCap }
            .maxByOrNull { it.resolutionHeight ?: 0 }
            ?: return playback
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(cappedOption.streamUrl) ?: return playback
        if (safeUrl == playback.streamUrl) return playback
        val effectiveHeaders = if (cappedOption.effectiveHeadersMap().isNotEmpty()) {
            cappedOption.headers
        } else {
            playback.headers
        }
        val effectiveMap = if (cappedOption.effectiveHeadersMap().isNotEmpty()) {
            cappedOption.effectiveHeadersMap()
        } else {
            playback.effectiveHeadersMap()
        }
        return playback.copy(
            streamUrl = safeUrl,
            mimeType = cappedOption.mimeType.ifBlank { playback.mimeType },
            headers = effectiveHeaders,
            requestHeaders = effectiveMap,
        )
    }

    private suspend fun invokeAndVerifyProvider(
        provider: MediaStreamProvider,
        source: MediaSource,
        exactId: String,
        isSeries: Boolean,
        seasonNumber: Int,
        episodeNumber: Int,
        preferredAudioLanguage: AudioLanguagePreference,
        expectedDurationSeconds: Long?,
        nowMs: Long,
        softFallbackPool: MutableList<VerifiedProviderCandidate>? = null,
    ): Pair<MediaStreamProvider, Pair<VerifiedProviderCandidate?, PlaybackErrorReason>> {
        val startNano = System.nanoTime()
        val rawResult = try {
            if (isSeries) {
                provider.resolveEpisodeByExactId(
                    exactId = exactId,
                    source = source,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                )
            } else {
                provider.resolveMovieByExactId(
                    exactId = exactId,
                    source = source,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLogger.w("StreamOrchestrator", "Provider ${provider.providerId} threw error", e)
            PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
        }

        if (rawResult is PlaybackResolutionResult.Failure) {
            return provider to (null to rawResult.reason)
        }

        val playback = (rawResult as PlaybackResolutionResult.Success).playback
        val safePrimaryUrl = UrlSecurity.sanitizeHttpsUrlOrNull(playback.streamUrl)
            ?: return provider to (null to PlaybackErrorReason.NON_HTTPS_STREAM)

        val primaryQualityLabel = playback.availableQualities
            .firstOrNull { it.streamUrl == safePrimaryUrl }
            ?.label
        if (StreamContentFilter.isBlockedAddonEndpoint(provider.providerId, safePrimaryUrl) ||
            StreamContentFilter.isBlockedAddonEndpoint(playback.providerId, safePrimaryUrl) ||
            StreamContentFilter.hasBlockedStreamMetadata(playback.title, primaryQualityLabel, playback.providerId) ||
            StreamContentFilter.isPlaceholderDuration(
                actualDurationSeconds = playback.durationSeconds,
                expectedDurationSeconds = expectedDurationSeconds,
                isLive = playback.isLive,
                isMovie = !isSeries,
            )
        ) {
            return provider to (null to PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val filteredAudioVariants = playback.availableAudioVariants.filterNot { variant ->
            StreamContentFilter.isBlockedAddonHost(variant.streamUrl) ||
                StreamContentFilter.hasBlockedStreamMetadata(variant.label, variant.id, null)
        }
        val filteredQualities = playback.availableQualities.filterNot { q ->
            StreamContentFilter.isBlockedAddonHost(q.streamUrl) ||
                StreamContentFilter.hasBlockedStreamMetadata(q.label, null, null)
        }

        val verifier = streamVerifier
        if (verifier == null) {
            val elapsed = ((System.nanoTime() - startNano) / 1_000_000L).coerceAtLeast(1L)
            val backups = filteredQualities
                .filter { it.streamUrl != safePrimaryUrl }
                .take(MAX_VERIFIED_BACKUPS)
                .map { q ->
                    VerifiedBackupStream(
                        streamUrl = q.streamUrl,
                        mimeType = q.mimeType,
                        headers = if (q.effectiveHeadersMap().isNotEmpty()) q.headers else playback.headers,
                        requestHeaders = if (q.effectiveHeadersMap().isNotEmpty()) q.effectiveHeadersMap() else playback.effectiveHeadersMap(),
                        providerId = playback.providerId ?: provider.providerId,
                        label = q.label,
                        latencyMs = elapsed,
                        subtitles = playback.externalSubtitles,
                    )
                }
            return provider to (
                VerifiedProviderCandidate(
                    provider = provider,
                    playback = playback.copy(
                        streamUrl = safePrimaryUrl,
                        availableQualities = filteredQualities,
                        availableAudioVariants = filteredAudioVariants,
                    ),
                    totalLatencyMs = elapsed,
                    ewmaScore = mirrorHealthScorer.effectiveHealthScore(provider.providerId, nowMs),
                    backupCandidates = backups,
                ) to PlaybackErrorReason.NO_PLAYABLE_STREAM
                )
        }

        // Build all candidate URLs from this provider, pre-sorted by preferred audio & resolution quality,
        // and probe in parallel batches of 6, stopping early as soon as 3 verified playable streams pass.
        data class UrlCandidate(
            val url: String,
            val mimeType: String,
            val headers: AnimeStreamHeaders,
            val headersMap: Map<String, String>,
            val label: String,
            val resolutionHeight: Int,
            val audioPriority: Int,
            val originalOrder: Int,
        )

        val audioLangByUrl = filteredAudioVariants.groupBy { it.streamUrl }

        fun audioScoreForCandidate(url: String, label: String): Int {
            val lowerLabel = label.lowercase()
            val variantTags = audioLangByUrl[url].orEmpty()
                .flatMap { listOfNotNull(it.languageCode, it.label, it.id) }
                .map { it.trim().lowercase() }
            val allTags = (variantTags + lowerLabel).filter { it.isNotEmpty() }
            return when (preferredAudioLanguage) {
                AudioLanguagePreference.AUTO -> {
                    val dynamicLangs = StreamContentFilter.activePreferredAudioLanguages()
                    val idx = dynamicLangs.indexOfFirst { pref ->
                        allTags.any { tag -> tag == pref || tag.contains(pref) }
                    }
                    if (idx >= 0) (dynamicLangs.size - idx).coerceAtLeast(1) else 0
                }
                else -> {
                    val matched = allTags.any { tag ->
                        preferredAudioLanguage.matchesLanguage(tag) ||
                            (preferredAudioLanguage == AudioLanguagePreference.HINDI &&
                                (tag.contains("hindi") || tag.contains("dual audio") || tag.contains("multi audio")))
                    }
                    if (matched) 10 else 0
                }
            }
        }

        val primaryHeight = playback.availableQualities
            .firstOrNull { it.streamUrl == safePrimaryUrl }
            ?.resolutionHeight
            ?: StreamLanguageDetector.parseResolutionHeight(primaryQualityLabel.orEmpty())
            ?: 0

        val candidatesToProbe = buildList {
            var order = 0
            add(
                UrlCandidate(
                    url = safePrimaryUrl,
                    mimeType = playback.mimeType,
                    headers = playback.headers,
                    headersMap = playback.effectiveHeadersMap(),
                    label = primaryQualityLabel ?: "Auto",
                    resolutionHeight = primaryHeight,
                    audioPriority = audioScoreForCandidate(safePrimaryUrl, primaryQualityLabel ?: "Auto"),
                    originalOrder = order++,
                ),
            )
            filteredQualities.forEach { q ->
                val qSafe = UrlSecurity.sanitizeHttpsUrlOrNull(q.streamUrl) ?: return@forEach
                if (qSafe != safePrimaryUrl &&
                    !StreamContentFilter.isBlockedAddonHost(qSafe) &&
                    !StreamContentFilter.hasBlockedStreamMetadata(q.label, null, null) &&
                    none { it.url == qSafe }
                ) {
                    val qHeaders = if (q.effectiveHeadersMap().isNotEmpty()) q.headers else playback.headers
                    val qMap = if (q.effectiveHeadersMap().isNotEmpty()) q.effectiveHeadersMap() else playback.effectiveHeadersMap()
                    val qHeight = q.resolutionHeight ?: StreamLanguageDetector.parseResolutionHeight(q.label) ?: 0
                    add(
                        UrlCandidate(
                            url = qSafe,
                            mimeType = q.mimeType,
                            headers = qHeaders,
                            headersMap = qMap,
                            label = q.label,
                            resolutionHeight = qHeight,
                            audioPriority = audioScoreForCandidate(qSafe, q.label),
                            originalOrder = order++,
                        ),
                    )
                }
            }
        }.sortedWith(
            compareByDescending<UrlCandidate> { it.audioPriority }
                .thenByDescending { it.resolutionHeight }
                .thenBy { it.originalOrder },
        )

        val probeResults = mutableListOf<Pair<UrlCandidate, StreamProbeResult>>()
        val verifiedAccumulator = mutableListOf<Pair<UrlCandidate, StreamProbeResult.Verified>>()

        for (batch in candidatesToProbe.chunked(CANDIDATE_PROBE_BATCH_SIZE)) {
            if (verifiedAccumulator.size >= EARLY_STOP_VERIFIED_COUNT) break
            val batchResults = coroutineScope {
                batch.map { candidate ->
                    async(Dispatchers.IO) {
                        candidate to verifier.verify(
                            streamUrl = candidate.url,
                            headers = candidate.headersMap,
                            expectedDurationSeconds = expectedDurationSeconds,
                            isLive = playback.isLive,
                        )
                    }
                }.awaitAll()
            }
            probeResults += batchResults
            batchResults.forEach { (cand, res) ->
                when (res) {
                    is StreamProbeResult.Verified -> verifiedAccumulator += (cand to res)
                    is StreamProbeResult.Rejected -> {
                        AppLogger.d("StreamOrchestrator", "Rejected candidate ${cand.url} from ${provider.providerId}: ${res.reason}")
                    }
                }
            }
            if (verifiedAccumulator.size >= EARLY_STOP_VERIFIED_COUNT) {
                break
            }
        }

        val verifiedCandidates = verifiedAccumulator.sortedWith(
            compareByDescending<Pair<UrlCandidate, StreamProbeResult.Verified>> { it.first.audioPriority }
                .thenBy { it.second.latencyMs },
        )

        if (verifiedCandidates.isEmpty()) {
            val soft403Candidates = probeResults.mapNotNull { (cand, res) ->
                val rejected = res as? StreamProbeResult.Rejected ?: return@mapNotNull null
                if (rejected.isSoftFallback403Eligible &&
                    !StreamContentFilter.isBlockedAddonEndpoint(provider.providerId, cand.url) &&
                    !StreamContentFilter.isBlockedAddonEndpoint(playback.providerId, cand.url)
                ) {
                    cand
                } else {
                    null
                }
            }
            if (soft403Candidates.isNotEmpty() && softFallbackPool != null) {
                val primarySoft = soft403Candidates.first()
                val elapsed = ((System.nanoTime() - startNano) / 1_000_000L).coerceAtLeast(1L)
                val softUrls = soft403Candidates.map { it.url }.toSet()
                val softPlayback = playback.copy(
                    streamUrl = primarySoft.url,
                    mimeType = primarySoft.mimeType,
                    headers = primarySoft.headers,
                    requestHeaders = primarySoft.headersMap,
                    availableQualities = filteredQualities.filter { it.streamUrl in softUrls }.ifEmpty { filteredQualities },
                    availableAudioVariants = filteredAudioVariants,
                )
                val softBackups = soft403Candidates.drop(1).map { cand ->
                    VerifiedBackupStream(
                        streamUrl = cand.url,
                        mimeType = cand.mimeType,
                        headers = cand.headers,
                        requestHeaders = cand.headersMap,
                        providerId = playback.providerId ?: provider.providerId,
                        label = cand.label,
                        latencyMs = elapsed,
                        subtitles = playback.externalSubtitles,
                    )
                }
                softFallbackPool += VerifiedProviderCandidate(
                    provider = provider,
                    playback = softPlayback,
                    totalLatencyMs = elapsed,
                    ewmaScore = mirrorHealthScorer.effectiveHealthScore(provider.providerId, nowMs),
                    backupCandidates = softBackups,
                    isSoftFallback = true,
                )
                AppLogger.d(
                    "StreamOrchestrator",
                    "Queued ${soft403Candidates.size} HTTP 403 soft-fallback candidate(s) from ${provider.providerId}",
                )
            }
            val any429Or403 = probeResults.any {
                val status = (it.second as? StreamProbeResult.Rejected)?.httpStatus
                status == 403 || status == 429
            }
            val reason = if (any429Or403) PlaybackErrorReason.ANTI_BOT_OR_BLOCKED else PlaybackErrorReason.NO_PLAYABLE_STREAM
            return provider to (null to reason)
        }

        val (bestCand, bestProbe) = verifiedCandidates.first()
        val totalLatency = ((System.nanoTime() - startNano) / 1_000_000L).coerceAtLeast(bestProbe.latencyMs).coerceAtLeast(1L)
        val verifiedUrls = verifiedCandidates.map { it.first.url }.toSet()
        val updatedPlayback = playback.copy(
            streamUrl = bestProbe.resolvedUrl,
            mimeType = bestProbe.detectedMimeType ?: bestCand.mimeType,
            durationSeconds = bestProbe.reportedDurationSeconds ?: playback.durationSeconds,
            headers = bestCand.headers,
            requestHeaders = bestCand.headersMap,
            availableQualities = playback.availableQualities.filter { it.streamUrl in verifiedUrls },
        )
        val intraProviderBackups = verifiedCandidates.drop(1).map { (cand, probe) ->
            VerifiedBackupStream(
                streamUrl = probe.resolvedUrl,
                mimeType = probe.detectedMimeType ?: cand.mimeType,
                headers = cand.headers,
                requestHeaders = cand.headersMap,
                providerId = playback.providerId ?: provider.providerId,
                label = cand.label,
                latencyMs = probe.latencyMs,
                subtitles = playback.externalSubtitles,
            )
        }

        return provider to (
            VerifiedProviderCandidate(
                provider = provider,
                playback = updatedPlayback,
                totalLatencyMs = totalLatency,
                ewmaScore = mirrorHealthScorer.effectiveHealthScore(provider.providerId, nowMs),
                backupCandidates = intraProviderBackups,
            ) to PlaybackErrorReason.NO_PLAYABLE_STREAM
            )
    }

    private fun buildVerifiedBackupList(
        primaryUrl: String,
        winners: List<VerifiedProviderCandidate>,
    ): List<VerifiedBackupStream> {
        val seen = linkedSetOf(primaryUrl)
        val out = mutableListOf<VerifiedBackupStream>()

        // 1. Prefer verified streams from OTHER healthy providers first for true server diversity
        winners.drop(1).forEach { alt ->
            val url = alt.playback.streamUrl
            if (seen.add(url) && out.size < MAX_VERIFIED_BACKUPS) {
                out += VerifiedBackupStream(
                    streamUrl = url,
                    mimeType = alt.playback.mimeType,
                    headers = alt.playback.headers,
                    requestHeaders = alt.playback.effectiveHeadersMap(),
                    providerId = alt.playback.providerId ?: alt.provider.providerId,
                    label = alt.playback.availableQualities.firstOrNull()?.label ?: "Backup Mirror",
                    latencyMs = alt.totalLatencyMs,
                    subtitles = alt.playback.externalSubtitles,
                    standaloneAudioUrl = alt.playback.standaloneAudioUrl,
                    standaloneAudioLanguage = alt.playback.standaloneAudioLanguage,
                    audioLanguages = alt.playback.audioLanguages,
                )
            }
        }

        // 2. Fill remaining backup slots (up to 3 total) with verified alternate URLs from winners
        winners.forEach { w ->
            w.backupCandidates.forEach { backup ->
                if (seen.add(backup.streamUrl) && out.size < MAX_VERIFIED_BACKUPS) {
                    out += backup
                }
            }
        }
        return out
    }

    private fun recordProviderFailure(providerId: String, reason: PlaybackErrorReason) {
        val simulatedStatus = when (reason) {
            PlaybackErrorReason.ANTI_BOT_OR_BLOCKED -> 403
            PlaybackErrorReason.NETWORK_ERROR -> 503
            PlaybackErrorReason.NO_PLAYABLE_STREAM -> 404
            else -> null
        }
        circuitBreaker.recordFailure(providerId, simulatedStatus)
        mirrorHealthScorer.recordPlaybackFailure(providerId)
        AppLogger.w(
            "StreamOrchestrator",
            "Provider $providerId failed ($reason); continuing parallel failover",
        )
    }

    private suspend fun finalizeWinningPlayback(
        provider: MediaStreamProvider,
        playback: ResolvedPlayback,
        verifiedBackups: List<VerifiedBackupStream>,
        preferredAudioLanguage: AudioLanguagePreference,
        serverIds: List<String>,
        cacheKey: String,
        cleanId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
        now: Long,
        maxHeightCap: Int? = null,
        persistToCache: Boolean = true,
    ): ResolvedPlayback {
        val resolvedProviderId = playback.providerId ?: provider.providerId
        val rankedQualities = mirrorHealthScorer.orderQualityMirrors(
            options = playback.availableQualities,
            fallbackProviderId = resolvedProviderId,
            nowMs = now,
        )
        val bestQuality = if (streamVerifier == null) {
            if (maxHeightCap != null && maxHeightCap > 0) {
                rankedQualities
                    .filter { (it.resolutionHeight ?: Int.MAX_VALUE) <= maxHeightCap }
                    .maxByOrNull { it.resolutionHeight ?: 0 }
                    ?: rankedQualities.firstOrNull()
            } else {
                rankedQualities.firstOrNull()
            }
        } else {
            null
        }
        val withBestMirror = if (bestQuality != null && bestQuality.streamUrl != playback.streamUrl) {
            val bestHeaders = if (bestQuality.effectiveHeadersMap().isNotEmpty()) bestQuality.headers else playback.headers
            val bestHeadersMap = if (bestQuality.effectiveHeadersMap().isNotEmpty()) {
                bestQuality.effectiveHeadersMap()
            } else {
                playback.effectiveHeadersMap()
            }
            playback.copy(
                streamUrl = bestQuality.streamUrl,
                mimeType = bestQuality.mimeType,
                headers = bestHeaders,
                requestHeaders = bestHeadersMap,
                providerId = resolvedProviderId,
                availableServers = serverIds,
                availableQualities = rankedQualities,
                verifiedBackups = verifiedBackups.filterNot { it.streamUrl == bestQuality.streamUrl },
            )
        } else {
            playback.copy(
                providerId = resolvedProviderId,
                availableServers = serverIds,
                availableQualities = rankedQualities,
                verifiedBackups = verifiedBackups.filterNot { it.streamUrl == playback.streamUrl },
            )
        }
        val adapted = applyHeightCapToPlayback(
            playback = applyPreferredAudioVariant(
                playback = withBestMirror,
                preferredAudioLanguage = preferredAudioLanguage,
            ),
            maxHeightCap = maxHeightCap,
        )
        if (persistToCache) {
            cacheResolvedPlayback(
                cacheKey = cacheKey,
                cleanId = cleanId,
                source = source,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                playback = adapted,
                now = now,
            )
        }
        return adapted
    }

    /**
     * Automatic stream recovery when ExoPlayer hits HTTP 403/404/410 on an active stream.
     * Evicts the Room cache row, refreshes once on the same server if it came from cache,
     * and otherwise trips failover to the next healthy provider.
     */
    suspend fun recoverAfterHttpError(
        source: MediaSource,
        exactId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        failedProviderId: String?,
        httpStatusCode: Int?,
        wasFromCache: Boolean,
        alreadyRetriedSameProvider: Boolean,
        preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.AUTO,
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        val safeSeason = if (source.isSeries) seasonNumber ?: 1 else 0
        val safeEpisode = if (source.isSeries) episodeNumber ?: 1 else 0
        streamCacheDao.deleteByKey(buildCacheKey(source, cleanId, safeSeason, safeEpisode))

        val canRetrySame = wasFromCache && !alreadyRetriedSameProvider && !failedProviderId.isNullOrBlank()
        if (!canRetrySame && !failedProviderId.isNullOrBlank()) {
            circuitBreaker.recordFailure(failedProviderId, httpStatusCode ?: 503)
            mirrorHealthScorer.recordPlaybackFailure(failedProviderId)
        }

        val excluded = if (!canRetrySame && !failedProviderId.isNullOrBlank()) {
            setOf(failedProviderId)
        } else {
            emptySet()
        }

        resolveStream(
            source = source,
            exactId = cleanId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            preferredAudioLanguage = preferredAudioLanguage,
            preferredProviderId = if (canRetrySame) failedProviderId else null,
            excludeProviderIds = excluded,
            forceRefresh = true,
        )
    }

    suspend fun invalidateCache(
        source: MediaSource,
        exactId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
    ) = withContext(Dispatchers.IO) {
        val safeSeason = if (source.isSeries) seasonNumber ?: 1 else 0
        val safeEpisode = if (source.isSeries) episodeNumber ?: 1 else 0
        streamCacheDao.deleteByKey(buildCacheKey(source, exactId.trim(), safeSeason, safeEpisode))
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        streamCacheDao.clearAll()
        circuitBreaker.clearAll()
        mirrorHealthScorer.clearAll()
    }

    private fun restoreFromCache(
        cached: MediaStreamCacheEntity,
        source: MediaSource,
        exactId: String,
        preferredAudioLanguage: AudioLanguagePreference,
        serverIds: List<String>,
    ): ResolvedPlayback {
        val subs = parseCachedSubtitles(cached.subtitlesJson)
        val variants = parseCachedVariants(cached.variantsJson)
        val base = ResolvedPlayback(
            exactId = exactId,
            source = source,
            title = exactId,
            streamUrl = cached.streamUrl,
            mimeType = cached.mimeType,
            durationSeconds = null,
            isLive = false,
            externalSubtitles = subs,
            headers = AnimeStreamHeaders(
                referer = cached.refererHeader,
                origin = cached.originHeader,
                userAgent = cached.userAgentHeader,
                cookie = cached.cookieHeader,
            ).sanitized(),
            providerId = cached.providerId,
            seasonNumber = if (source.isSeries) cached.seasonNumber else null,
            episodeNumber = if (source.isSeries) cached.episodeNumber else null,
            fromCache = true,
            availableAudioVariants = variants,
            activeAudioVariantId = cached.audioVariant.takeIf { it.isNotBlank() },
            availableServers = serverIds,
        )
        return applyPreferredAudioVariant(base, preferredAudioLanguage)
    }

    private suspend fun cacheResolvedPlayback(
        cacheKey: String,
        cleanId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
        playback: ResolvedPlayback,
        now: Long,
    ) {
        val subsJson = subtitleListAdapter.toJson(
            playback.externalSubtitles.map {
                CachedSubtitleDto(
                    label = it.label,
                    url = it.url,
                    mimeType = it.mimeType,
                    language = it.language,
                )
            },
        )
        val variantsJson = variantListAdapter.toJson(
            playback.availableAudioVariants.map {
                CachedAudioVariantDto(
                    id = it.id,
                    label = it.label,
                    languageCode = it.languageCode,
                    streamUrl = it.streamUrl,
                    mimeType = it.mimeType,
                    referer = it.headers.referer,
                    origin = it.headers.origin,
                    userAgent = it.headers.userAgent,
                    cookie = it.headers.cookie,
                )
            },
        )
        streamCacheDao.upsert(
            MediaStreamCacheEntity(
                cacheKey = cacheKey,
                tmdbId = cleanId.toLongOrNull() ?: 0L,
                mediaType = source.name,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                providerId = playback.providerId ?: HttpMediaStreamProvider.PROVIDER_ID,
                streamUrl = playback.streamUrl,
                mimeType = playback.mimeType,
                refererHeader = playback.headers.referer,
                originHeader = playback.headers.origin,
                userAgentHeader = playback.headers.userAgent,
                cookieHeader = playback.headers.cookie,
                subtitlesJson = subsJson,
                cachedAt = now,
                expiresAt = now + cacheTtlMs,
                contentId = cleanId,
                audioVariant = playback.activeAudioVariantId ?: "auto",
                variantsJson = variantsJson,
            ),
        )
    }

    private fun parseCachedSubtitles(rawJson: String): List<ExternalSubtitleTrack> = runCatching {
        subtitleListAdapter.fromJson(rawJson).orEmpty().mapNotNull { dto ->
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.url) ?: return@mapNotNull null
            ExternalSubtitleTrack(
                label = dto.label,
                url = safeUrl,
                mimeType = dto.mimeType,
                language = dto.language,
            )
        }
    }.getOrDefault(emptyList())

    private fun parseCachedVariants(rawJson: String): List<StreamAudioVariant> = runCatching {
        variantListAdapter.fromJson(rawJson).orEmpty().mapNotNull { dto ->
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.streamUrl) ?: return@mapNotNull null
            StreamAudioVariant(
                id = dto.id,
                label = dto.label,
                languageCode = dto.languageCode,
                streamUrl = safeUrl,
                mimeType = dto.mimeType,
                headers = AnimeStreamHeaders(
                    referer = dto.referer,
                    origin = dto.origin,
                    userAgent = dto.userAgent,
                    cookie = dto.cookie,
                ).sanitized(),
            )
        }
    }.getOrDefault(emptyList())

    companion object {
        private const val EWMA_TIER_GAP = 0.12
        const val DEFAULT_PER_PROVIDER_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_OVERALL_TIMEOUT_MS: Long = 22_000L
        const val MAX_VERIFIED_BACKUPS: Int = 5
        const val CANDIDATE_PROBE_BATCH_SIZE: Int = 6
        const val EARLY_STOP_VERIFIED_COUNT: Int = 3
        private const val PROGRESSIVE_WIN_GRACE_MS: Long = 350L

        fun buildCacheKey(
            source: MediaSource,
            exactId: String,
            seasonNumber: Int = 0,
            episodeNumber: Int = 0,
        ): String = if (source.isSeries) {
            "series:$exactId:s$seasonNumber:e$episodeNumber"
        } else {
            "movie:$exactId"
        }

        /**
         * Picks the best matching dubbed/subbed variant from [playback.availableAudioVariants]
         * according to the user's [AudioLanguagePreference].
         */
        fun applyPreferredAudioVariant(
            playback: ResolvedPlayback,
            preferredAudioLanguage: AudioLanguagePreference,
        ): ResolvedPlayback {
            val variants = playback.availableAudioVariants
            if (variants.isEmpty() || preferredAudioLanguage == AudioLanguagePreference.AUTO) {
                return playback
            }
            val match = variants.firstOrNull { variant ->
                preferredAudioLanguage.matchesLanguage(variant.languageCode) ||
                    preferredAudioLanguage.matchesLanguage(variant.id) ||
                    preferredAudioLanguage.matchesLanguage(variant.label)
            } ?: return playback

            val effectiveHeaders = if (match.headers.toRequestProperties().isNotEmpty()) match.headers else playback.headers
            return playback.copy(
                streamUrl = match.streamUrl,
                mimeType = match.mimeType,
                headers = effectiveHeaders,
                requestHeaders = effectiveHeaders.toRequestProperties(),
                externalSubtitles = (match.subtitles + playback.externalSubtitles).distinctBy { it.url },
                activeAudioVariantId = match.id,
            )
        }
    }
}

internal fun classifyCleanServerHealth(
    isActive: Boolean,
    snapshot: ProviderHealthSnapshot,
    nowMs: Long,
): ServerHealthBadge {
    if (isActive) return ServerHealthBadge.ACTIVE
    if (snapshot.isCircuitOpen(nowMs) || snapshot.consecutiveFailures > 0) {
        return ServerHealthBadge.BUSY
    }
    return ServerHealthBadge.AVAILABLE
}

internal fun formatCleanServerLabel(index: Int): String = when (index) {
    0 -> "Server 1 • Auto"
    1 -> "Server 2 • HD Mirror"
    2 -> "Server 3 • Backup"
    else -> "Server ${index + 1} • Backup"
}

internal fun defaultCleanServerMirrors(activeProviderId: String? = null): List<ServerStatusItem> = listOf(
    ServerStatusItem(
        id = "server_auto_1",
        displayName = "Server 1 • Auto",
        health = if (activeProviderId == "server_auto_1") ServerHealthBadge.ACTIVE else ServerHealthBadge.AVAILABLE,
        isActive = activeProviderId == "server_auto_1",
    ),
    ServerStatusItem(
        id = "server_hd_2",
        displayName = "Server 2 • HD Mirror",
        health = if (activeProviderId == "server_hd_2") ServerHealthBadge.ACTIVE else ServerHealthBadge.AVAILABLE,
        isActive = activeProviderId == "server_hd_2",
    ),
    ServerStatusItem(
        id = "server_backup_3",
        displayName = "Server 3 • Backup",
        health = if (activeProviderId == "server_backup_3") ServerHealthBadge.ACTIVE else ServerHealthBadge.AVAILABLE,
        isActive = activeProviderId == "server_backup_3",
    ),
)
