package com.example.core

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class WakeupPhase(
    val displayText: String,
    val isWaking: Boolean,
) {
    CONNECTING("Connecting to server…", true),
    WAKING("Waking up server…", true),
    FINDING_STREAM("Finding fastest stream…", false),
}

/**
 * Eliminates Render/serverless cold-start delays and prevents infinite "Waking up server..." hangs by:
 * 1. Sending a silent non-blocking `GET /health` pre-warm immediately on app launch.
 * 2. Running a lightweight foreground keep-alive ping every [keepAliveIntervalMs] (default 4 min)
 *    via [Lifecycle.State.STARTED], automatically pausing when the app is backgrounded to save battery.
 * 3. Providing an active [ensureServerAwake] polling loop (`GET /health` every 3s, hard 45s cap)
 *    for playback start that emits live progress and returns the instant HTTP 200 OK is received.
 */
class BackendWarmupManager(
    httpClient: OkHttpClient,
    private val baseUrlsProvider: suspend () -> List<String>,
    private val keepAliveIntervalMs: Long = DEFAULT_KEEP_ALIVE_INTERVAL_MS,
    private val minPingSpacingMs: Long = DEFAULT_MIN_PING_SPACING_MS,
    private val warmupValidWindowMs: Long = DEFAULT_WARM_WINDOW_MS,
    private val wakeupPollIntervalMs: Long = DEFAULT_WAKEUP_POLL_INTERVAL_MS,
    private val maxWakeupDeadlineMs: Long = DEFAULT_MAX_WAKEUP_DEADLINE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { ms -> delay(ms) },
) {
    private val warmupClient: OkHttpClient = httpClient.newBuilder()
        .apply {
            // Health checks must fail fast so the 3s polling loop controls timing cleanly
            interceptors().removeAll { it.javaClass.simpleName.contains("Retry", ignoreCase = true) }
        }
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val lastPingAtMs = AtomicLong(0L)
    private val lastWarmOkAtMs = AtomicLong(0L)
    private val totalPingsCompleted = AtomicInteger(0)

    @Volatile
    private var launchJob: Job? = null

    val completedPingCount: Int
        get() = totalPingsCompleted.get()

    fun isServerWarm(nowMs: Long = clock()): Boolean {
        val lastOk = lastWarmOkAtMs.get()
        return lastOk > 0L && (nowMs - lastOk) in 0L until warmupValidWindowMs
    }

    /**
     * Fires an immediate silent background pre-warm on app launch.
     */
    fun triggerLaunchPreWarm(scope: CoroutineScope): Job {
        launchJob?.takeIf { it.isActive }?.let { return it }
        return scope.launch(ioDispatcher) {
            pingAllIfDue(force = true)
        }.also { launchJob = it }
    }

    /**
     * Keeps the backend warm while [lifecycleOwner] is in the foreground (`STARTED`),
     * automatically cancelling pings when the app is backgrounded.
     */
    fun startForegroundKeepAlive(lifecycleOwner: LifecycleOwner): Job =
        lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    pingAllIfDue(force = false)
                    delay(keepAliveIntervalMs)
                }
            }
        }

    /**
     * Active wake-up loop for anime playback start:
     * - If the backend recently returned `200 OK` within [warmupValidWindowMs], returns `true` immediately.
     * - Otherwise actively polls `GET {baseUrl}/health` every [wakeupPollIntervalMs] (3s) up to
     *   [maxWakeupDeadlineMs] (45s), emitting live progress (`Connecting to server…` -> `Waking up server…`
     *   -> `Finding fastest stream…`).
     * - Returns `true` the instant any configured backend returns HTTP `200 OK`, or `false` if the
     *   hard 45-second deadline expires.
     */
    suspend fun ensureServerAwake(
        onStatusUpdate: (WakeupPhase) -> Unit = {},
    ): Boolean = withContext(ioDispatcher) {
        if (isServerWarm()) {
            onStatusUpdate(WakeupPhase.FINDING_STREAM)
            return@withContext true
        }

        val targets = resolveTargetBaseUrls()
        if (targets.isEmpty()) {
            onStatusUpdate(WakeupPhase.FINDING_STREAM)
            return@withContext true
        }

        val startedAt = clock()
        var attempt = 0
        while (isActive) {
            attempt++
            onStatusUpdate(if (attempt == 1) WakeupPhase.CONNECTING else WakeupPhase.WAKING)

            val anyOk = probeTargetsForHttp200(targets)
            if (anyOk) {
                lastWarmOkAtMs.set(clock())
                onStatusUpdate(WakeupPhase.FINDING_STREAM)
                return@withContext true
            }

            val elapsed = (clock() - startedAt).coerceAtLeast(0L)
            val remaining = maxWakeupDeadlineMs - elapsed
            if (remaining <= 0L) {
                AppLogger.w("BackendWarmup", "Hard wake-up deadline (${maxWakeupDeadlineMs}ms) reached without HTTP 200")
                return@withContext false
            }

            sleeper(wakeupPollIntervalMs.coerceAtMost(remaining))
        }
        false
    }

    /**
     * Sends silent `GET {baseUrl}/health` requests to all configured HTTPS backend URLs.
     * Never throws; returns the number of URLs successfully contacted.
     */
    suspend fun pingAllIfDue(force: Boolean = false): Int = withContext(ioDispatcher) {
        val now = clock()
        val previous = lastPingAtMs.get()
        if (!force && previous > 0L && (now - previous) < minPingSpacingMs) {
            return@withContext 0
        }
        lastPingAtMs.set(now)

        val targets = resolveTargetBaseUrls()
        if (targets.isEmpty()) return@withContext 0

        var succeeded = 0
        var received200 = false
        for (baseUrl in targets) {
            if (!isActive) break
            val code = executeHealthGet(baseUrl)
            if (code != null) {
                succeeded++
                if (code == 200) {
                    received200 = true
                }
            }
        }
        if (received200) {
            lastWarmOkAtMs.set(clock())
        }
        succeeded
    }

    private suspend fun resolveTargetBaseUrls(): List<String> =
        runCatching { baseUrlsProvider() }
            .getOrDefault(emptyList())
            .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it)?.trimEnd('/') }
            .distinct()

    private suspend fun probeTargetsForHttp200(targets: List<String>): Boolean = coroutineScope {
        val codes = targets.map { baseUrl ->
            async(ioDispatcher) { executeHealthGet(baseUrl) }
        }.awaitAll()
        codes.any { it == 200 }
    }

    private fun executeHealthGet(baseUrl: String): Int? {
        val healthUrl = "$baseUrl/health"
        return try {
            val request = Request.Builder()
                .url(healthUrl)
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()
            warmupClient.newCall(request).execute().use { response ->
                totalPingsCompleted.incrementAndGet()
                AppLogger.d("BackendWarmup", "Health probe $healthUrl -> HTTP ${response.code}")
                response.code
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLogger.d("BackendWarmup", "Health probe failed for $healthUrl: ${e.message}")
            null
        }
    }

    companion object {
        const val DEFAULT_KEEP_ALIVE_INTERVAL_MS: Long = 4L * 60L * 1000L
        const val DEFAULT_MIN_PING_SPACING_MS: Long = 30L * 1000L
        const val DEFAULT_WARM_WINDOW_MS: Long = 10L * 60L * 1000L
        const val DEFAULT_WAKEUP_POLL_INTERVAL_MS: Long = 3_000L
        const val DEFAULT_MAX_WAKEUP_DEADLINE_MS: Long = 45_000L
    }
}
