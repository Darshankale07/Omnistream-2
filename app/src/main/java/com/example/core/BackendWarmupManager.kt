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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Eliminates Render/serverless cold-start delays by:
 * 1. Sending a silent non-blocking `GET /health` pre-warm immediately on app launch.
 * 2. Running a lightweight foreground keep-alive ping every [keepAliveIntervalMs] (default 4 min)
 *    via [Lifecycle.State.STARTED], automatically pausing when the app is backgrounded to save battery.
 */
class BackendWarmupManager(
    httpClient: OkHttpClient,
    private val baseUrlsProvider: suspend () -> List<String>,
    private val keepAliveIntervalMs: Long = DEFAULT_KEEP_ALIVE_INTERVAL_MS,
    private val minPingSpacingMs: Long = DEFAULT_MIN_PING_SPACING_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val warmupClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val lastPingAtMs = AtomicLong(0L)
    private val totalPingsCompleted = AtomicInteger(0)
    @Volatile
    private var launchJob: Job? = null

    val completedPingCount: Int
        get() = totalPingsCompleted.get()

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

        val targets = runCatching { baseUrlsProvider() }
            .getOrDefault(emptyList())
            .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it)?.trimEnd('/') }
            .distinct()

        if (targets.isEmpty()) return@withContext 0

        var succeeded = 0
        for (baseUrl in targets) {
            if (!isActive) break
            val healthUrl = "$baseUrl/health"
            try {
                val request = Request.Builder()
                    .url(healthUrl)
                    .header("Accept", "application/json, text/plain, */*")
                    .get()
                    .build()
                warmupClient.newCall(request).execute().use { response ->
                    // Any HTTP response (even 404 on a server without /health) still wakes the container!
                    succeeded++
                    totalPingsCompleted.incrementAndGet()
                    AppLogger.d("BackendWarmup", "Pre-warmed $healthUrl (HTTP ${response.code})")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AppLogger.d("BackendWarmup", "Silent pre-warm skipped for $healthUrl: ${e.message}")
            }
        }
        succeeded
    }

    companion object {
        const val DEFAULT_KEEP_ALIVE_INTERVAL_MS: Long = 4L * 60L * 1000L
        const val DEFAULT_MIN_PING_SPACING_MS: Long = 30L * 1000L
    }
}
