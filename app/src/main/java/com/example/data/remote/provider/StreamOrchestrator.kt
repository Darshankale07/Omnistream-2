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
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
            .filter { it.isConfigured() }
            .distinctBy { it.providerId }
        val serverIds = configuredProviders.map { it.providerId }

        if (!forceRefresh && preferredProviderId == null && excludeProviderIds.isEmpty()) {
            val cached = streamCacheDao.getByKey(cacheKey)
            if (cached != null && cached.expiresAt > now && !circuitBreaker.isCircuitOpen(cached.providerId)) {
                val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(cached.streamUrl)
                if (safeUrl != null) {
                    val restored = restoreFromCache(
                        cached = cached,
                        source = source,
                        exactId = cleanId,
                        preferredAudioLanguage = preferredAudioLanguage,
                        serverIds = serverIds,
                    )
                    return@withContext PlaybackResolutionResult.Success(restored)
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

        // If the user explicitly selected a server, target it first before falling back in parallel.
        val remainingProviders = if (preferredProviderId != null) {
            val chosen = orderedProviders.firstOrNull { it.providerId == preferredProviderId }
            if (chosen != null) {
                when (
                    val chosenOutcome = raceProvidersInParallel(
                        candidates = listOf(chosen),
                        source = source,
                        exactId = cleanId,
                        isSeries = isSeries,
                        seasonNumber = safeSeason,
                        episodeNumber = safeEpisode,
                    )
                ) {
                    is ParallelRaceOutcome.Winner -> {
                        val adapted = finalizeWinningPlayback(
                            provider = chosenOutcome.provider,
                            playback = chosenOutcome.playback,
                            preferredAudioLanguage = preferredAudioLanguage,
                            serverIds = serverIds,
                            cacheKey = cacheKey,
                            cleanId = cleanId,
                            source = source,
                            seasonNumber = safeSeason,
                            episodeNumber = safeEpisode,
                            now = now,
                        )
                        return@withContext PlaybackResolutionResult.Success(adapted)
                    }

                    is ParallelRaceOutcome.AllFailed -> {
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
            return@withContext PlaybackResolutionResult.Failure(lastFailure)
        }

        // Partition healthy vs cooldown providers, ordering healthy mirrors by EWMA health score
        // so reliable servers automatically take priority over recently degraded ones.
        val healthyBatch = remainingProviders
            .filterNot { circuitBreaker.isCircuitOpen(it.providerId) }
            .sortedByDescending { mirrorHealthScorer.effectiveHealthScore(it.providerId, now) }
        val cooldownBatch = remainingProviders.filter { circuitBreaker.isCircuitOpen(it.providerId) }

        val batches = buildList {
            if (healthyBatch.isNotEmpty()) {
                val topScore = mirrorHealthScorer.effectiveHealthScore(healthyBatch.first().providerId, now)
                val primaryTier = healthyBatch.filter {
                    topScore - mirrorHealthScorer.effectiveHealthScore(it.providerId, now) < EWMA_TIER_GAP
                }
                val secondaryTier = healthyBatch.filterNot { it in primaryTier }
                if (primaryTier.isNotEmpty()) add(primaryTier)
                if (secondaryTier.isNotEmpty()) add(secondaryTier)
            }
            if (cooldownBatch.isNotEmpty()) add(cooldownBatch)
        }

        for (batch in batches) {
            when (
                val outcome = raceProvidersInParallel(
                    candidates = batch,
                    source = source,
                    exactId = cleanId,
                    isSeries = isSeries,
                    seasonNumber = safeSeason,
                    episodeNumber = safeEpisode,
                )
            ) {
                is ParallelRaceOutcome.Winner -> {
                    val adapted = finalizeWinningPlayback(
                        provider = outcome.provider,
                        playback = outcome.playback,
                        preferredAudioLanguage = preferredAudioLanguage,
                        serverIds = serverIds,
                        cacheKey = cacheKey,
                        cleanId = cleanId,
                        source = source,
                        seasonNumber = safeSeason,
                        episodeNumber = safeEpisode,
                        now = now,
                    )
                    return@withContext PlaybackResolutionResult.Success(adapted)
                }

                is ParallelRaceOutcome.AllFailed -> {
                    lastFailure = outcome.lastReason
                }
            }
        }

        PlaybackResolutionResult.Failure(lastFailure)
    }

    private sealed interface ParallelRaceOutcome {
        data class Winner(
            val provider: MediaStreamProvider,
            val playback: ResolvedPlayback,
            val elapsedMs: Long,
        ) : ParallelRaceOutcome

        data class AllFailed(
            val lastReason: PlaybackErrorReason,
        ) : ParallelRaceOutcome
    }

    private suspend fun raceProvidersInParallel(
        candidates: List<MediaStreamProvider>,
        source: MediaSource,
        exactId: String,
        isSeries: Boolean,
        seasonNumber: Int,
        episodeNumber: Int,
    ): ParallelRaceOutcome {
        if (candidates.isEmpty()) {
            return ParallelRaceOutcome.AllFailed(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }
        if (candidates.size == 1) {
            val provider = candidates.first()
            val (result, elapsed) = invokeProviderSafely(
                provider = provider,
                source = source,
                exactId = exactId,
                isSeries = isSeries,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            )
            return when (result) {
                is PlaybackResolutionResult.Success -> {
                    circuitBreaker.recordSuccess(provider.providerId, elapsed)
                    ParallelRaceOutcome.Winner(provider, result.playback, elapsed)
                }

                is PlaybackResolutionResult.Failure -> {
                    recordProviderFailure(provider.providerId, result.reason)
                    ParallelRaceOutcome.AllFailed(result.reason)
                }
            }
        }

        return coroutineScope {
            val resultsChannel = Channel<Triple<MediaStreamProvider, PlaybackResolutionResult, Long>>(
                capacity = candidates.size,
            )
            val jobs = candidates.map { provider ->
                launch(Dispatchers.IO) {
                    val (result, elapsed) = invokeProviderSafely(
                        provider = provider,
                        source = source,
                        exactId = exactId,
                        isSeries = isSeries,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                    )
                    resultsChannel.trySend(Triple(provider, result, elapsed))
                }
            }

            var lastFailure = PlaybackErrorReason.NO_PLAYABLE_STREAM
            var winner: ParallelRaceOutcome.Winner? = null

            try {
                for (attempt in 0 until candidates.size) {
                    val (provider, result, elapsed) = resultsChannel.receive()
                    when (result) {
                        is PlaybackResolutionResult.Success -> {
                            circuitBreaker.recordSuccess(provider.providerId, elapsed)
                            winner = ParallelRaceOutcome.Winner(provider, result.playback, elapsed)
                            jobs.forEach { it.cancel() }
                            break
                        }

                        is PlaybackResolutionResult.Failure -> {
                            recordProviderFailure(provider.providerId, result.reason)
                            lastFailure = result.reason
                        }
                    }
                }
            } finally {
                jobs.forEach { it.cancel() }
                resultsChannel.close()
            }

            winner ?: ParallelRaceOutcome.AllFailed(lastFailure)
        }
    }

    private suspend fun invokeProviderSafely(
        provider: MediaStreamProvider,
        source: MediaSource,
        exactId: String,
        isSeries: Boolean,
        seasonNumber: Int,
        episodeNumber: Int,
    ): Pair<PlaybackResolutionResult, Long> {
        val start = clock()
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
        val elapsed = (clock() - start).coerceAtLeast(1L)

        val verified = when (rawResult) {
            is PlaybackResolutionResult.Success -> {
                val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawResult.playback.streamUrl)
                if (safeUrl != null) {
                    PlaybackResolutionResult.Success(rawResult.playback.copy(streamUrl = safeUrl))
                } else {
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM)
                }
            }

            is PlaybackResolutionResult.Failure -> rawResult
        }
        return verified to elapsed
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
        preferredAudioLanguage: AudioLanguagePreference,
        serverIds: List<String>,
        cacheKey: String,
        cleanId: String,
        source: MediaSource,
        seasonNumber: Int,
        episodeNumber: Int,
        now: Long,
    ): ResolvedPlayback {
        val resolvedProviderId = playback.providerId ?: provider.providerId
        val rankedQualities = mirrorHealthScorer.orderQualityMirrors(
            options = playback.availableQualities,
            fallbackProviderId = resolvedProviderId,
            nowMs = now,
        )
        val bestQuality = rankedQualities.firstOrNull()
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
            )
        } else {
            playback.copy(
                providerId = resolvedProviderId,
                availableServers = serverIds,
                availableQualities = rankedQualities,
            )
        }
        val adapted = applyPreferredAudioVariant(
            playback = withBestMirror,
            preferredAudioLanguage = preferredAudioLanguage,
        )
        cacheResolvedPlayback(
            cacheKey = cacheKey,
            cleanId = cleanId,
            source = source,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            playback = adapted,
            now = now,
        )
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
