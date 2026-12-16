package com.example.data.remote.provider

import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.VerifiedBackupStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

/**
 * Central resilient backend orchestration engine for Movies & TV Series streams.
 * - Resolves fresh CDN stream URLs on demand on every playback / download-resume request.
 * - Supports ordered failover across multiple HTTPS providers with 5-minute circuit breaking.
 * - Strictly enforces exact ID resolution (`imdbId` or `tmdbId` + season/episode).
 * - Automatically selects the best dubbed/subbed audio variant matching [AudioLanguagePreference].
 */
class StreamOrchestrator(
    private val providersSupplier: suspend () -> List<MediaStreamProvider>,
    val circuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker(),
    val mirrorHealthScorer: MirrorHealthScorer = MirrorHealthScorer(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val streamVerifier: StreamCandidateVerifier? = null,
    private val perProviderTimeoutMs: Long = DEFAULT_PER_PROVIDER_TIMEOUT_MS,
    private val maxVideoHeightCapProvider: suspend () -> Int? = { null },
    private val overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
) {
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
            return emptyList()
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
        title: String? = null,
        episodeId: String? = null,
        imdbId: String? = null,
        tmdbId: String? = null,
        anilistId: Int? = null,
        malId: Int? = null,
        kitsuId: Int? = null,
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        if (cleanId.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        val isEpisodic = source.isEpisodic
        if (source.isSeries && ((seasonNumber ?: 0) <= 0 || (episodeNumber ?: 0) <= 0)) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }
        if (source.isAnime && (episodeNumber ?: 0) <= 0) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }

        val now = clock()
        mirrorHealthScorer.hydrateIfNeeded()

        val configuredProviders = providersSupplier()
            .filter { it.isConfigured() && !StreamContentFilter.isBlockedAddonEndpoint(it.providerId, null) }
            .distinctBy { it.providerId }
        val serverIds = configuredProviders.map { it.providerId }

        val activeMaxHeightCap = runCatching { maxVideoHeightCapProvider() }.getOrNull()

        if (configuredProviders.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)
        }

        val query = buildEnrichedQuery(
            source = source,
            cleanId = cleanId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            preferredAudioLanguage = preferredAudioLanguage,
            title = title,
            episodeId = episodeId,
            imdbId = imdbId,
            tmdbId = tmdbId,
            anilistId = anilistId,
            malId = malId,
            kitsuId = kitsuId,
        )

        val orderedProviders = circuitBreaker.orderCandidates(
            candidates = configuredProviders,
            idSelector = { it.providerId },
            preferredProviderId = preferredProviderId,
            excludeProviderIds = excludeProviderIds,
        )

        val failureReasons = mutableListOf<PlaybackErrorReason>()

        val bounded = withTimeoutOrNull(overallTimeoutMs) {
            val remainingProviders = if (preferredProviderId != null) {
                val chosen = orderedProviders.firstOrNull { it.providerId == preferredProviderId }
                if (chosen != null) {
                    when (
                        val chosenOutcome = probeAndVerifyBatchConcurrently(
                            candidates = listOf(chosen),
                            query = query,
                            expectedDurationSeconds = expectedDurationSeconds,
                            nowMs = now,
                            maxHeightCap = activeMaxHeightCap,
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
                                now = now,
                                maxHeightCap = activeMaxHeightCap,
                            )
                            return@withTimeoutOrNull PlaybackResolutionResult.Success(adapted)
                        }

                        is ParallelProbeOutcome.AllFailed -> {
                            failureReasons += chosenOutcome.lastReason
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
                return@withTimeoutOrNull PlaybackResolutionResult.Failure(prioritizeFailureReason(failureReasons))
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
                        query = query,
                        expectedDurationSeconds = expectedDurationSeconds,
                        nowMs = now,
                        maxHeightCap = activeMaxHeightCap,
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
                            now = now,
                            maxHeightCap = activeMaxHeightCap,
                        )
                        return@withTimeoutOrNull PlaybackResolutionResult.Success(adapted)
                    }

                    is ParallelProbeOutcome.AllFailed -> {
                        failureReasons += outcome.lastReason
                    }
                }
            }

            PlaybackResolutionResult.Failure(prioritizeFailureReason(failureReasons))
        }

        bounded ?: run {
            AppLogger.w("StreamOrchestrator", "Hard ${overallTimeoutMs}ms resolver timeout hit for $cleanId")
            PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
        }
    }

    private fun buildEnrichedQuery(
        source: MediaSource,
        cleanId: String,
        seasonNumber: Int?,
        episodeNumber: Int?,
        preferredAudioLanguage: AudioLanguagePreference,
        title: String?,
        episodeId: String?,
        imdbId: String?,
        tmdbId: String?,
        anilistId: Int?,
        malId: Int?,
        kitsuId: Int?,
    ): StreamQuery {
        val parsedFromEpisodeId = if (source.isEpisodic && seasonNumber == null && !episodeId.isNullOrBlank()) {
            StreamQuery.parseSeasonAndEpisodeFromId(episodeId, fallbackEpisode = episodeNumber ?: 1)
        } else {
            null
        }
        val effectiveSeason = seasonNumber ?: parsedFromEpisodeId?.first
        val effectiveEpisode = if (source.isEpisodic) {
            episodeNumber ?: parsedFromEpisodeId?.second
        } else {
            null
        }
        val resolvedAnilistId = anilistId ?: if (source.isAnime) cleanId.toIntOrNull() else null
        val normalizedImdb = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?: cleanId.takeIf { it.startsWith("tt", ignoreCase = true) }
        val mapping = when {
            resolvedAnilistId != null && resolvedAnilistId > 0 ->
                AnimeIdMappingRepository.findByAnilistId(resolvedAnilistId)
            source.isAnime && normalizedImdb != null ->
                AnimeIdMappingRepository.findByImdbId(normalizedImdb)
            else -> null
        }
        val resolvedTmdbId = tmdbId?.trim()?.removePrefix("tmdb:")?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: mapping?.tmdbId?.toString()
            ?: cleanId.removePrefix("tmdb:").takeIf {
                !source.isAnime && it.isNotEmpty() && it.all(Char::isDigit)
            }

        return StreamQuery(
            exactId = cleanId,
            source = source,
            title = title?.trim()?.takeIf { it.isNotEmpty() } ?: mapping?.canonicalTitle.orEmpty(),
            imdbId = normalizedImdb ?: mapping?.imdbId,
            tmdbId = resolvedTmdbId,
            anilistId = resolvedAnilistId ?: mapping?.anilistId,
            malId = malId ?: mapping?.malId?.takeIf { it > 0 },
            kitsuId = kitsuId ?: mapping?.kitsuId,
            seasonNumber = effectiveSeason,
            episodeNumber = effectiveEpisode,
            preferredAudioLanguage = preferredAudioLanguage,
            episodeId = episodeId,
        )
    }

    private data class VerifiedProviderCandidate(
        val provider: MediaStreamProvider,
        val playback: ResolvedPlayback,
        val totalLatencyMs: Long,
        val ewmaScore: Double,
        val backupCandidates: List<VerifiedBackupStream> = emptyList(),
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
        query: StreamQuery,
        expectedDurationSeconds: Long?,
        nowMs: Long,
        maxHeightCap: Int? = null,
    ): ParallelProbeOutcome {
        if (candidates.isEmpty()) {
            return ParallelProbeOutcome.AllFailed(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val effectiveTimeoutMs = perProviderTimeoutMs.coerceAtLeast(3_000L)
        val graceMs = (effectiveTimeoutMs / 2L).coerceIn(150L, PROGRESSIVE_WIN_GRACE_MS)

        val outcomes = raceWithGraceWindow(
            items = candidates,
            perItemTimeoutMs = effectiveTimeoutMs + 100L,
            overallTimeoutMs = overallTimeoutMs.coerceAtLeast(effectiveTimeoutMs),
            graceWindowMs = graceMs,
            hasSuccess = { (_, outcome) -> outcome.first != null },
            shouldFinishImmediately = { (_, outcome) ->
                val winner = outcome.first
                winner != null && (
                    candidates.size == 1 ||
                        (query.source.isAnime &&
                            query.preferredAudioLanguage == AudioLanguagePreference.HINDI &&
                            matchesPreferredAudio(
                                playback = winner.playback,
                                providerId = winner.provider.providerId,
                                preferredAudioLanguage = query.preferredAudioLanguage,
                                source = query.source,
                            ) >= 2)
                    )
            },
            worker = { provider ->
                withTimeoutOrNull(effectiveTimeoutMs) {
                    invokeAndVerifyProvider(
                        provider = provider,
                        query = query,
                        expectedDurationSeconds = expectedDurationSeconds,
                        nowMs = nowMs,
                    )
                } ?: (
                    provider to Pair<VerifiedProviderCandidate?, PlaybackErrorReason>(
                        null,
                        PlaybackErrorReason.NETWORK_ERROR,
                    )
                    )
            },
        )

        val verified = mutableListOf<VerifiedProviderCandidate>()
        val failureReasons = mutableListOf<PlaybackErrorReason>()
        outcomes.forEach { (provider, outcome) ->
            val winner = outcome.first
            val failureReason = outcome.second
            if (winner != null) {
                circuitBreaker.recordSuccess(provider.providerId, winner.totalLatencyMs)
                verified += winner
            } else {
                recordProviderFailure(provider.providerId, failureReason)
                failureReasons += failureReason
            }
        }

        return if (verified.isEmpty()) {
            ParallelProbeOutcome.AllFailed(prioritizeFailureReason(failureReasons))
        } else {
            val ranked = rankVerifiedCandidates(
                candidates = verified,
                preferredAudioLanguage = query.preferredAudioLanguage,
                source = query.source,
                maxHeightCap = maxHeightCap,
            )
            ParallelProbeOutcome.VerifiedPool(ranked)
        }
    }

    private fun rankVerifiedCandidates(
        candidates: List<VerifiedProviderCandidate>,
        preferredAudioLanguage: AudioLanguagePreference,
        source: MediaSource,
        maxHeightCap: Int?,
    ): List<VerifiedProviderCandidate> = candidates.sortedWith(
        compareByDescending<VerifiedProviderCandidate> {
            matchesPreferredAudio(it.playback, it.provider.providerId, preferredAudioLanguage, source)
        }.thenByDescending {
            if (it.ewmaScore >= 0.45) 1 else 0
        }.thenByDescending {
            resolutionScoreForPlayback(it.playback, maxHeightCap)
        }.thenBy {
            val ewmaBonusMs = ((it.ewmaScore - 0.5) * 400.0).toLong()
            (it.totalLatencyMs - ewmaBonusMs).coerceAtLeast(1L)
        },
    )

    private fun matchesPreferredAudio(
        playback: ResolvedPlayback,
        providerId: String,
        preferredAudioLanguage: AudioLanguagePreference,
        source: MediaSource = playback.source,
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

        fun matchesTag(rawTag: String?): Boolean {
            val tag = rawTag?.trim()?.lowercase().orEmpty()
            if (tag.isEmpty()) return false
            if (preferredAudioLanguage.matchesLanguage(tag)) return true
            if (preferredAudioLanguage == AudioLanguagePreference.HINDI &&
                (tag == "hindi" || tag == "dual audio" || tag == "multi audio")
            ) {
                return true
            }
            if (source.isAnime) {
                if (preferredAudioLanguage == AudioLanguagePreference.JAPANESE &&
                    (tag == "sub" || tag == "subbed")
                ) {
                    return true
                }
                if (preferredAudioLanguage == AudioLanguagePreference.ENGLISH &&
                    (tag == "dub" || tag == "dubbed")
                ) {
                    return true
                }
            }
            return false
        }

        if (playback.audioLanguages.any(::matchesTag)) {
            return 2
        }
        if (matchesTag(playback.standaloneAudioLanguage)) {
            return 2
        }
        if (playback.availableAudioVariants.any { v ->
                matchesTag(v.languageCode) || matchesTag(v.label) || matchesTag(v.id)
            }
        ) {
            return 2
        }
        if (preferredAudioLanguage == AudioLanguagePreference.HINDI) {
            val lowerId = providerId.lowercase()
            if (lowerId.contains("hindi") || lowerId.contains("bolly") || lowerId.contains("desi") ||
                lowerId.contains("vega") || lowerId.contains("hdhub") || lowerId.contains("moviesdrive") ||
                lowerId.contains("multimovies") || lowerId.contains("india") ||
                lowerId.contains("animesalt") || lowerId.contains("toonstream")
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
        query: StreamQuery,
        expectedDurationSeconds: Long?,
        nowMs: Long,
    ): Pair<MediaStreamProvider, Pair<VerifiedProviderCandidate?, PlaybackErrorReason>> {
        val startNano = System.nanoTime()
        val rawResult = try {
            provider.resolveByQuery(query)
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
                isMovie = !query.source.isEpisodic,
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
            return when (query.preferredAudioLanguage) {
                AudioLanguagePreference.AUTO -> {
                    val dynamicLangs = StreamContentFilter.activePreferredAudioLanguages()
                    val idx = dynamicLangs.indexOfFirst { pref ->
                        allTags.any { tag -> tag == pref || tag.contains(pref) }
                    }
                    if (idx >= 0) (dynamicLangs.size - idx).coerceAtLeast(1) else 0
                }
                else -> {
                    val matched = allTags.any { tag ->
                        query.preferredAudioLanguage.matchesLanguage(tag) ||
                            (query.preferredAudioLanguage == AudioLanguagePreference.HINDI &&
                                (tag.contains("hindi") || tag.contains("dual audio") || tag.contains("multi audio"))) ||
                            (query.source.isAnime &&
                                query.preferredAudioLanguage == AudioLanguagePreference.JAPANESE &&
                                (tag == "sub" || tag == "subbed")) ||
                            (query.source.isAnime &&
                                query.preferredAudioLanguage == AudioLanguagePreference.ENGLISH &&
                                (tag == "dub" || tag == "dubbed"))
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

    private fun finalizeWinningPlayback(
        provider: MediaStreamProvider,
        playback: ResolvedPlayback,
        verifiedBackups: List<VerifiedBackupStream>,
        preferredAudioLanguage: AudioLanguagePreference,
        serverIds: List<String>,
        now: Long,
        maxHeightCap: Int? = null,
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
        return applyHeightCapToPlayback(
            playback = applyPreferredAudioVariant(
                playback = withBestMirror,
                preferredAudioLanguage = preferredAudioLanguage,
            ),
            maxHeightCap = maxHeightCap,
        ).copy(fromCache = false)
    }

    fun recordPlaybackFailure(providerId: String?, httpStatus: Int? = null) {
        if (providerId.isNullOrBlank()) return
        circuitBreaker.recordFailure(providerId, httpStatus ?: 503)
        mirrorHealthScorer.recordPlaybackFailure(providerId)
    }

    suspend fun clearInMemoryHealthState() = withContext(Dispatchers.IO) {
        circuitBreaker.clearAll()
        mirrorHealthScorer.clearAll()
    }

    companion object {
        private const val EWMA_TIER_GAP = 0.12
        const val DEFAULT_PER_PROVIDER_TIMEOUT_MS: Long = 12_000L
        const val DEFAULT_OVERALL_TIMEOUT_MS: Long = 12_000L
        const val MAX_VERIFIED_BACKUPS: Int = 5
        const val CANDIDATE_PROBE_BATCH_SIZE: Int = 6
        const val EARLY_STOP_VERIFIED_COUNT: Int = 3
        private const val PROGRESSIVE_WIN_GRACE_MS: Long = 350L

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
