package com.example.ui.player

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import com.example.core.AppLogger
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.Locale

/**
 * Transient network-drop recovery policy with capped exponential backoff:
 * 3 attempts at 1.5s, 3.0s, and 6.0s before surfacing "Stream unavailable" + Retry.
 */
object NetworkReconnectPolicy {
    val BACKOFF_DELAYS_MS: LongArray = longArrayOf(1_500L, 3_000L, 6_000L)
    val MAX_ATTEMPTS: Int = BACKOFF_DELAYS_MS.size

    fun delayForAttempt(attemptIndexZeroBased: Int): Long? =
        BACKOFF_DELAYS_MS.getOrNull(attemptIndexZeroBased)

    fun isTransientNetworkError(error: PlaybackException): Boolean {
        val code = error.errorCode
        if (code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            code == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            code == PlaybackException.ERROR_CODE_TIMEOUT
        ) {
            return true
        }
        var cause: Throwable? = error.cause
        var depth = 0
        while (cause != null && depth < 6) {
            if (cause is HttpDataSource.HttpDataSourceException || cause is IOException) {
                return true
            }
            cause = cause.cause
            depth++
        }
        return false
    }
}

sealed interface ReconnectDecision {
    data class ScheduleRetry(
        val attemptNumber: Int,
        val delayMs: Long,
        val waitForConnectivity: Boolean,
    ) : ReconnectDecision

    data object Exhausted : ReconnectDecision
}

/**
 * Pure, deterministic state machine governing transient network-drop recovery
 * so backoff attempts and ConnectivityManager wake-ups are cleanly unit-testable.
 */
class NetworkReconnectController(
    private val backoffDelaysMs: LongArray = NetworkReconnectPolicy.BACKOFF_DELAYS_MS,
) {
    var attemptCount: Int = 0
        private set

    var isReconnecting: Boolean = false
        private set

    var waitingForNetwork: Boolean = false
        private set

    var pendingResumePositionMs: Long = 0L
        private set

    fun onTransientError(
        currentPositionMs: Long,
        isCurrentlyOnline: Boolean,
    ): ReconnectDecision {
        val delayMs = backoffDelaysMs.getOrNull(attemptCount)
        if (delayMs == null) {
            isReconnecting = false
            waitingForNetwork = false
            return ReconnectDecision.Exhausted
        }
        attemptCount += 1
        isReconnecting = true
        pendingResumePositionMs = currentPositionMs.coerceAtLeast(0L)
        waitingForNetwork = !isCurrentlyOnline
        return ReconnectDecision.ScheduleRetry(
            attemptNumber = attemptCount,
            delayMs = delayMs,
            waitForConnectivity = waitingForNetwork,
        )
    }

    /**
     * Returns true if a deferred reconnect retry should fire immediately now that network is back.
     */
    fun onNetworkAvailable(): Boolean {
        if (isReconnecting && waitingForNetwork) {
            waitingForNetwork = false
            return true
        }
        return false
    }

    fun onPlaybackRecovered() {
        attemptCount = 0
        isReconnecting = false
        waitingForNetwork = false
        pendingResumePositionMs = 0L
    }

    fun reset() {
        onPlaybackRecovered()
    }
}

/**
 * Audio Sync offset helper for Bluetooth earbud latency compensation (-500ms to +500ms in 50ms steps).
 */
object AudioSyncOffsetHelper {
    const val MIN_OFFSET_MS: Long = -500L
    const val MAX_OFFSET_MS: Long = 500L
    const val STEP_MS: Long = 50L

    fun clampOffsetMs(rawMs: Long): Long {
        val snapped = (rawMs / STEP_MS) * STEP_MS
        return snapped.coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
    }

    fun formatOffsetLabel(offsetMs: Long): String = when {
        offsetMs == 0L -> "0 ms"
        offsetMs > 0L -> String.format(Locale.US, "+%d ms", offsetMs)
        else -> String.format(Locale.US, "%d ms", offsetMs)
    }
}

/**
 * Snapshot of hardened ExoPlayer audio focus, noisy-disconnect, and memory-safe LoadControl settings.
 */
data class ExoPlayerHardeningSnapshot(
    val handleAudioFocus: Boolean,
    val handleAudioBecomingNoisy: Boolean,
    val audioUsage: Int,
    val audioContentType: Int,
    val isLowRamDevice: Boolean,
    val targetBufferBytes: Int,
    val minBufferMs: Int,
    val maxBufferMs: Int,
)

/**
 * Configures ExoPlayer with automatic audio focus, Bluetooth/wired headphone disconnect pause,
 * and memory-safe DefaultLoadControl caps on low-RAM Android devices.
 */
@OptIn(UnstableApi::class)
object ExoPlayerHardeningConfig {
    const val HANDLE_AUDIO_FOCUS: Boolean = true
    const val HANDLE_AUDIO_BECOMING_NOISY: Boolean = true
    const val LOW_RAM_TARGET_BUFFER_BYTES: Int = 16 * 1024 * 1024 // 16 MB
    const val STANDARD_TARGET_BUFFER_BYTES: Int = 64 * 1024 * 1024 // 64 MB
    const val LOW_RAM_MIN_BUFFER_MS: Int = 15_000
    const val LOW_RAM_MAX_BUFFER_MS: Int = 30_000
    const val STANDARD_MIN_BUFFER_MS: Int = 20_000
    const val STANDARD_MAX_BUFFER_MS: Int = 50_000

    fun buildAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    fun isLowRamDevice(context: Context): Boolean = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.isLowRamDevice == true
    }.getOrDefault(false)

    fun snapshotForDevice(isLowRamDevice: Boolean): ExoPlayerHardeningSnapshot =
        ExoPlayerHardeningSnapshot(
            handleAudioFocus = HANDLE_AUDIO_FOCUS,
            handleAudioBecomingNoisy = HANDLE_AUDIO_BECOMING_NOISY,
            audioUsage = C.USAGE_MEDIA,
            audioContentType = C.AUDIO_CONTENT_TYPE_MOVIE,
            isLowRamDevice = isLowRamDevice,
            targetBufferBytes = if (isLowRamDevice) LOW_RAM_TARGET_BUFFER_BYTES else STANDARD_TARGET_BUFFER_BYTES,
            minBufferMs = if (isLowRamDevice) LOW_RAM_MIN_BUFFER_MS else STANDARD_MIN_BUFFER_MS,
            maxBufferMs = if (isLowRamDevice) LOW_RAM_MAX_BUFFER_MS else STANDARD_MAX_BUFFER_MS,
        )

    fun buildMemorySafeLoadControl(isLowRamDevice: Boolean): DefaultLoadControl {
        val snap = snapshotForDevice(isLowRamDevice)
        val bufferForPlaybackMs = if (isLowRamDevice) 1_500 else 2_000
        val bufferForPlaybackAfterRebufferMs = if (isLowRamDevice) 3_000 else 4_000
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                snap.minBufferMs,
                snap.maxBufferMs,
                bufferForPlaybackMs,
                bufferForPlaybackAfterRebufferMs,
            )
            .setTargetBufferBytes(snap.targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    fun buildNextRenderersFactory(context: Context): NextRenderersFactory =
        NextRenderersFactory(context.applicationContext).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            setEnableDecoderFallback(true)
        }

    fun buildHardenedExoPlayer(
        context: Context,
        mediaSourceFactory: MediaSource.Factory,
    ): ExoPlayer {
        val lowRam = isLowRamDevice(context)
        val renderersFactory = buildNextRenderersFactory(context)
        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(buildMemorySafeLoadControl(lowRam))
            .setAudioAttributes(buildAudioAttributes(), HANDLE_AUDIO_FOCUS)
            .setHandleAudioBecomingNoisy(HANDLE_AUDIO_BECOMING_NOISY)
            .build()
    }
}

/**
 * Lifecycle-safe wrapper over [ConnectivityManager.NetworkCallback] exposing reactive online state
 * and an optional immediate reconnect callback.
 */
class DeviceConnectivityMonitor(
    context: Context,
    private val onNetworkBecameAvailable: (() -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _isOnline = MutableStateFlow(PlayerViewModel.isDeviceOnline(appContext))
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private var registered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val wasOffline = !_isOnline.value
            _isOnline.value = true
            if (wasOffline) {
                onNetworkBecameAvailable?.invoke()
            } else {
                // Even if state already flipped, notify reconnect listener if waiting
                onNetworkBecameAvailable?.invoke()
            }
        }

        override fun onLost(network: Network) {
            _isOnline.value = PlayerViewModel.isDeviceOnline(appContext)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val wasOffline = !_isOnline.value
            _isOnline.value = hasInternet
            if (hasInternet && wasOffline) {
                onNetworkBecameAvailable?.invoke()
            }
        }
    }

    fun start() {
        if (registered) return
        val cm = connectivityManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(networkCallback)
                registered = true
            }
        }.onFailure { err ->
            AppLogger.w("ConnectivityMonitor", "Unable to register default network callback", err)
        }
    }

    fun stop() {
        if (!registered) return
        val cm = connectivityManager ?: return
        runCatching {
            cm.unregisterNetworkCallback(networkCallback)
        }
        registered = false
    }
}
