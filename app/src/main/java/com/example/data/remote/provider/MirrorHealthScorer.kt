package com.example.data.remote.provider

import com.example.data.local.dao.MirrorHealthDao
import com.example.data.local.entity.MirrorHealthEntity
import com.example.domain.model.StreamQualityOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.exp

/**
 * On-device Exponentially Weighted Moving Average (EWMA) mirror health scorer.
 *
 * Tracks three lightweight playback signals per server/addon host locally:
 * - Playback Failure Rate (PFR): stream errors, HTTP failures, or timeouts before first frame (weight 0.55)
 * - Rebuffering Rate: mid-playback STATE_BUFFERING stalls per session (weight 0.30)
 * - Startup Latency (RTT): time from play trigger to first rendered frame (weight 0.15)
 *
 * Applies EWMA smoothing (`alpha = 0.6`) and a 6-hour time decay back toward neutral (`0.5`)
 * so temporarily degraded servers automatically recover without manual intervention.
 */
class MirrorHealthScorer(
    private val mirrorHealthDao: MirrorHealthDao? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val persistenceScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val cache = ConcurrentHashMap<String, MirrorHealthEntity>()

    @Volatile
    private var hydratedFromDb: Boolean = false

    suspend fun hydrateIfNeeded() {
        val dao = mirrorHealthDao
        if (hydratedFromDb || dao == null) return
        val rows = runCatching { dao.getAll() }.getOrDefault(emptyList())
        rows.forEach { entity ->
            cache.putIfAbsent(entity.hostKey, entity)
        }
        hydratedFromDb = true
    }

    /**
     * Records a successful playback start (first rendered frame reached) along with startup RTT
     * and any rebuffering stalls observed during the session.
     */
    fun recordPlaybackSuccess(
        hostOrProvider: String,
        startupRttMs: Long,
        rebufferStalls: Int = 0,
    ): MirrorHealthEntity {
        val key = normalizeHostKey(hostOrProvider)
        val now = clock()
        val prev = decayedState(key, now)

        val pfrSample = 1.0
        val rebufferSample = computeRebufferSampleScore(rebufferStalls)
        val rttSample = computeRttSampleScore(startupRttMs)

        val nextPfr = ewma(prev.pfrScoreEwma, pfrSample)
        val nextRebuffer = ewma(prev.rebufferScoreEwma, rebufferSample)
        val nextRtt = ewma(prev.rttScoreEwma, rttSample)
        val nextHealth = computeWeightedHealthScore(nextPfr, nextRebuffer, nextRtt)

        val updated = MirrorHealthEntity(
            hostKey = key,
            pfrScoreEwma = nextPfr,
            rebufferScoreEwma = nextRebuffer,
            rttScoreEwma = nextRtt,
            healthScore = nextHealth,
            sampleCount = prev.sampleCount + 1,
            updatedAt = now,
        )
        cache[key] = updated
        persistAsync(updated)
        return updated
    }

    /**
     * Records a pre-first-frame failure (HTTP error, timeout, or playback exception).
     */
    fun recordPlaybackFailure(
        hostOrProvider: String,
        timeoutOrRttMs: Long? = null,
    ): MirrorHealthEntity {
        val key = normalizeHostKey(hostOrProvider)
        val now = clock()
        val prev = decayedState(key, now)

        val nextPfr = ewma(prev.pfrScoreEwma, 0.0)
        val nextRebuffer = prev.rebufferScoreEwma
        val nextRtt = if (timeoutOrRttMs != null && timeoutOrRttMs > 0L) {
            ewma(prev.rttScoreEwma, computeRttSampleScore(timeoutOrRttMs))
        } else {
            prev.rttScoreEwma
        }
        val nextHealth = computeWeightedHealthScore(nextPfr, nextRebuffer, nextRtt)

        val updated = MirrorHealthEntity(
            hostKey = key,
            pfrScoreEwma = nextPfr,
            rebufferScoreEwma = nextRebuffer,
            rttScoreEwma = nextRtt,
            healthScore = nextHealth,
            sampleCount = prev.sampleCount + 1,
            updatedAt = now,
        )
        cache[key] = updated
        persistAsync(updated)
        return updated
    }

    /**
     * Records a mid-playback rebuffering stall after first frame has already rendered.
     */
    fun recordRebufferStall(
        hostOrProvider: String,
        stallsInSession: Int,
    ): MirrorHealthEntity {
        val key = normalizeHostKey(hostOrProvider)
        val now = clock()
        val prev = decayedState(key, now)

        val nextRebuffer = ewma(prev.rebufferScoreEwma, computeRebufferSampleScore(stallsInSession))
        val nextHealth = computeWeightedHealthScore(prev.pfrScoreEwma, nextRebuffer, prev.rttScoreEwma)

        val updated = MirrorHealthEntity(
            hostKey = key,
            pfrScoreEwma = prev.pfrScoreEwma,
            rebufferScoreEwma = nextRebuffer,
            rttScoreEwma = prev.rttScoreEwma,
            healthScore = nextHealth,
            sampleCount = prev.sampleCount + 1,
            updatedAt = now,
        )
        cache[key] = updated
        persistAsync(updated)
        return updated
    }

    /**
     * Returns the time-decayed `[0.0, 1.0]` health score for [hostOrProvider].
     * Unseen hosts start at neutral `0.5`, and stale scores decay smoothly back toward `0.5`
     * with a 6-hour half-life so temporarily down servers recover automatically.
     */
    fun effectiveHealthScore(
        hostOrProvider: String,
        nowMs: Long = clock(),
    ): Double {
        val key = normalizeHostKey(hostOrProvider)
        val existing = cache[key] ?: return NEUTRAL_SCORE
        return decayTowardNeutral(existing.healthScore, nowMs - existing.updatedAt)
    }

    fun snapshot(hostOrProvider: String): MirrorHealthEntity? = cache[normalizeHostKey(hostOrProvider)]

    /**
     * Combines EWMA [healthScore] (primary driver) with a resolution preference bonus
     * (`4K/2160p > 1080p > 720p > 480p`) so reliable HD mirrors automatically beat flaky 4K mirrors,
     * while equally healthy mirrors prefer higher resolution.
     */
    fun compositeRankScore(
        hostOrProvider: String,
        resolutionHeight: Int?,
        nowMs: Long = clock(),
    ): Double = effectiveHealthScore(hostOrProvider, nowMs) + resolutionBonus(resolutionHeight)

    /**
     * Orders candidate quality/mirror streams by composite EWMA health + resolution.
     */
    fun orderQualityMirrors(
        options: List<StreamQualityOption>,
        fallbackProviderId: String? = null,
        nowMs: Long = clock(),
    ): List<StreamQualityOption> {
        if (options.size <= 1) return options
        return options.sortedWith(
            compareByDescending<StreamQualityOption> { option ->
                val key = extractHostKeyFromUrl(option.streamUrl) ?: fallbackProviderId.orEmpty()
                compositeRankScore(key, option.resolutionHeight, nowMs)
            }.thenByDescending { it.resolutionHeight ?: 0 },
        )
    }

    fun clearAll() {
        cache.clear()
        mirrorHealthDao?.let { dao ->
            persistenceScope.launch {
                runCatching { dao.clearAll() }
            }
        }
    }

    private fun decayedState(key: String, nowMs: Long): MirrorHealthEntity {
        val existing = cache[key] ?: return MirrorHealthEntity(hostKey = key, updatedAt = nowMs)
        val elapsed = (nowMs - existing.updatedAt).coerceAtLeast(0L)
        if (elapsed <= 0L) return existing
        val pfr = decayTowardNeutral(existing.pfrScoreEwma, elapsed)
        val rebuf = decayTowardNeutral(existing.rebufferScoreEwma, elapsed)
        val rtt = decayTowardNeutral(existing.rttScoreEwma, elapsed)
        return existing.copy(
            pfrScoreEwma = pfr,
            rebufferScoreEwma = rebuf,
            rttScoreEwma = rtt,
            healthScore = computeWeightedHealthScore(pfr, rebuf, rtt),
        )
    }

    private fun persistAsync(entity: MirrorHealthEntity) {
        val dao = mirrorHealthDao ?: return
        persistenceScope.launch {
            runCatching { dao.upsert(entity) }
        }
    }

    companion object {
        const val ALPHA: Double = 0.6
        const val NEUTRAL_SCORE: Double = 0.5
        const val WEIGHT_PFR: Double = 0.55
        const val WEIGHT_REBUFFER: Double = 0.30
        const val WEIGHT_RTT: Double = 0.15
        const val DECAY_HALF_LIFE_MS: Long = 6L * 3_600_000L // 6 hours
        private const val LN2: Double = 0.6931471805599453

        fun ewma(previous: Double, sample: Double, alpha: Double = ALPHA): Double =
            (alpha * sample + (1.0 - alpha) * previous).coerceIn(0.0, 1.0)

        fun computeWeightedHealthScore(
            pfrScore: Double,
            rebufferScore: Double,
            rttScore: Double,
        ): Double = (
            (WEIGHT_PFR * pfrScore.coerceIn(0.0, 1.0)) +
                (WEIGHT_REBUFFER * rebufferScore.coerceIn(0.0, 1.0)) +
                (WEIGHT_RTT * rttScore.coerceIn(0.0, 1.0))
            ).coerceIn(0.0, 1.0)

        fun computeRebufferSampleScore(rebufferStalls: Int): Double {
            val safeStalls = rebufferStalls.coerceAtLeast(0)
            return (1.0 / (1.0 + 0.5 * safeStalls.toDouble())).coerceIn(0.0, 1.0)
        }

        fun computeRttSampleScore(startupRttMs: Long): Double {
            val clamped = startupRttMs.coerceAtLeast(0L).toDouble()
            return (1.0 - ((clamped - 600.0) / 7_400.0)).coerceIn(0.0, 1.0)
        }

        fun decayTowardNeutral(score: Double, elapsedMs: Long): Double {
            if (elapsedMs <= 0L) return score.coerceIn(0.0, 1.0)
            val decayFactor = exp(-LN2 * (elapsedMs.toDouble() / DECAY_HALF_LIFE_MS.toDouble()))
            return (NEUTRAL_SCORE + (score - NEUTRAL_SCORE) * decayFactor).coerceIn(0.0, 1.0)
        }

        fun resolutionBonus(resolutionHeight: Int?): Double = when {
            resolutionHeight == null -> 0.05
            resolutionHeight >= 2160 -> 0.14
            resolutionHeight >= 1080 -> 0.11
            resolutionHeight >= 720 -> 0.07
            resolutionHeight >= 480 -> 0.03
            else -> 0.01
        }

        fun normalizeHostKey(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "unknown"
            return extractHostKeyFromUrl(trimmed)
                ?: trimmed.lowercase(Locale.US).take(96)
        }

        fun extractHostKeyFromUrl(rawUrl: String): String? {
            if (!rawUrl.startsWith("http://", ignoreCase = true) &&
                !rawUrl.startsWith("https://", ignoreCase = true)
            ) {
                return null
            }
            return runCatching {
                URI(rawUrl).host?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }

        /**
         * Formats consumer-clean Switch Server labels (`Server 1 • 1080p`, `Server 2 • 720p`, `Server 1 • Auto`)
         * without exposing EWMA scores, ping ms, or host URLs.
         */
        fun formatConsumerServerLabel(index: Int, resolutionHeight: Int? = null): String {
            val qualityTag = when {
                resolutionHeight == null -> if (index == 0) "Auto" else "HD"
                resolutionHeight >= 2160 -> "4K"
                resolutionHeight >= 1080 -> "1080p"
                resolutionHeight >= 720 -> "720p"
                resolutionHeight >= 480 -> "480p"
                else -> "${resolutionHeight}p"
            }
            return "Server ${index + 1} • $qualityTag"
        }
    }
}
