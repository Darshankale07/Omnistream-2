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
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.provider.ProviderCircuitBreaker
import com.example.data.remote.provider.ServerStatusItem
import com.example.data.remote.provider.classifyCleanServerHealth
import com.example.data.remote.provider.defaultCleanServerMirrors
import com.example.data.remote.provider.formatCleanServerLabel
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Orchestrates ordered fallback across registered AnimeStreamProviders (e.g., Anivexa -> Miruro)
 * with a shared 5-minute ProviderCircuitBreaker, persists per-stream HTTP headers and external
 * subtitles in short-TTL Room cache, supports manual Switch Server selection, and handles smart
 * HTTP 403/404/410 cache invalidation + single fresh retry before fallback.
 */
class FallbackAnimeStreamCoordinator(
    private val providers: List<AnimeStreamProvider>,
    private val streamCacheDao: AnimeStreamCacheDao,
    moshi: Moshi,
    private val streamTtlMs: Long = DEFAULT_STREAM_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    val circuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker(clock = clock),
) {
    private val streamAdapter = moshi.adapter(AnimeResolvedStream::class.java)
    private val subtitlesListType = Types.newParameterizedType(List::class.java, AnimeSubtitleTrack::class.java)
    private val subtitlesAdapter = moshi.adapter<List<AnimeSubtitleTrack>>(subtitlesListType)

    fun resetServerCircuit(providerId: String) {
        circuitBreaker.reset(providerId)
    }

    suspend fun getServerStatuses(activeProviderId: String? = null): List<ServerStatusItem> {
        val now = clock()
        val configured = providers.filter { it.isConfigured() }.distinctBy { it.providerId }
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
        val configured = providers.filter { it.isConfigured() }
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
        val configured = providers.filter { it.isConfigured() }
        val serverIds = configured.map { it.providerId }.distinct()

        if (!forceRefresh && preferredProviderId == null && excludeProviderIds.isEmpty()) {
            val cached = streamCacheDao.getValidStream(cacheKey, nowMs = now)
            if (cached != null && !circuitBreaker.isCircuitOpen(cached.providerId)) {
                val restored = restoreFromEntity(cached)?.copy(availableServers = serverIds)
                if (restored != null) {
                    return@withContext AnimeServiceResult.Success(restored, fromCache = true)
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

        val configured = providers.filter { it.isConfigured() }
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
        val provider = providers.firstOrNull { it.providerId == providerId }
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
        var lastError = AnimeErrorReason.NO_PLAYABLE_STREAM

        val remaining = if (preferredProviderId != null) {
            val chosen = orderedProviders.firstOrNull { it.providerId == preferredProviderId }
            if (chosen != null) {
                val (res, elapsed) = invokeAnimeProviderSafely(
                    provider = chosen,
                    anilistId = anilistId,
                    episodeNumber = episodeNumber,
                    episodeId = episodeId,
                    audioTrack = audioTrack,
                )
                when (res) {
                    is ProviderResult.Success -> {
                        circuitBreaker.recordSuccess(chosen.providerId, elapsed)
                        return persistAndReturnSuccess(res.data, allServerIds, cacheKey, now)
                    }

                    is ProviderResult.Failure -> {
                        recordAnimeFailure(res)
                        lastError = res.reason
                    }
                }
                orderedProviders.filterNot { it.providerId == chosen.providerId }
            } else {
                orderedProviders
            }
        } else {
            orderedProviders
        }

        if (remaining.isEmpty()) return AnimeServiceResult.Failure(lastError)

        val healthy = remaining.filterNot { circuitBreaker.isCircuitOpen(it.providerId) }
        val tripped = remaining.filter { circuitBreaker.isCircuitOpen(it.providerId) }
        val batches = buildList {
            if (healthy.isNotEmpty()) add(healthy)
            if (tripped.isNotEmpty()) add(tripped)
        }

        for (batch in batches) {
            if (batch.size == 1) {
                val provider = batch.first()
                val (res, elapsed) = invokeAnimeProviderSafely(
                    provider = provider,
                    anilistId = anilistId,
                    episodeNumber = episodeNumber,
                    episodeId = episodeId,
                    audioTrack = audioTrack,
                )
                when (res) {
                    is ProviderResult.Success -> {
                        circuitBreaker.recordSuccess(provider.providerId, elapsed)
                        return persistAndReturnSuccess(res.data, allServerIds, cacheKey, now)
                    }

                    is ProviderResult.Failure -> {
                        recordAnimeFailure(res)
                        lastError = res.reason
                    }
                }
            } else {
                val winner = coroutineScope {
                    val channel = Channel<Triple<AnimeStreamProvider, ProviderResult<AnimeResolvedStream>, Long>>(
                        capacity = batch.size,
                    )
                    val jobs = batch.map { provider ->
                        launch(Dispatchers.IO) {
                            val (res, elapsed) = invokeAnimeProviderSafely(
                                provider = provider,
                                anilistId = anilistId,
                                episodeNumber = episodeNumber,
                                episodeId = episodeId,
                                audioTrack = audioTrack,
                            )
                            channel.trySend(Triple(provider, res, elapsed))
                        }
                    }

                    var winningStream: AnimeResolvedStream? = null
                    try {
                        for (attempt in 0 until batch.size) {
                            val (provider, res, elapsed) = channel.receive()
                            when (res) {
                                is ProviderResult.Success -> {
                                    circuitBreaker.recordSuccess(provider.providerId, elapsed)
                                    winningStream = res.data
                                    jobs.forEach { it.cancel() }
                                    break
                                }

                                is ProviderResult.Failure -> {
                                    recordAnimeFailure(res)
                                    lastError = res.reason
                                }
                            }
                        }
                    } finally {
                        jobs.forEach { it.cancel() }
                        channel.close()
                    }
                    winningStream
                }

                if (winner != null) {
                    return persistAndReturnSuccess(winner, allServerIds, cacheKey, now)
                }
            }
        }
        return AnimeServiceResult.Failure(lastError)
    }

    private suspend fun invokeAnimeProviderSafely(
        provider: AnimeStreamProvider,
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
    ): Pair<ProviderResult<AnimeResolvedStream>, Long> {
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
        val elapsed = (clock() - start).coerceAtLeast(1L)
        val verified = when (raw) {
            is ProviderResult.Success -> {
                val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(raw.data.primaryUrl)
                if (safeUrl != null) {
                    ProviderResult.Success(raw.data.copy(primaryUrl = safeUrl))
                } else {
                    ProviderResult.Failure(provider.providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
                }
            }

            is ProviderResult.Failure -> raw
        }
        return verified to elapsed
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
    ): AnimeServiceResult.Success<AnimeResolvedStream> {
        val sanitizedHeaders = resolved.headers.sanitized()
        val normalized = resolved.copy(
            headers = sanitizedHeaders,
            availableServers = allServerIds,
        )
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
    }
}
