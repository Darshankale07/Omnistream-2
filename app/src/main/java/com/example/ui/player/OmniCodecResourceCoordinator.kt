package com.example.ui.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.example.core.AppLogger
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * Priority tiers for MediaCodec decoder allocation:
 * Main Player > Shorts / Live TV > Inline Previews.
 */
enum class CodecSessionPriority(val rank: Int) {
    INLINE_PREVIEW(1),
    SHORTS_OR_LIVE_TV(2),
    MAIN_PLAYER(3),
}

enum class OmniPlaybackLoadProfile {
    PREVIEW,
    LIVE_TV,
    VOD,
}

/**
 * Coordinates hardware & software MediaCodec lifecycle across the app to prevent
 * `E/MediaCodec: Released by resource manager` crashes when switching from inline previews
 * or Live TV to the main fullscreen player.
 *
 * - Enforces priority: MAIN_PLAYER > SHORTS_OR_LIVE_TV > INLINE_PREVIEW.
 * - Detaches video surfaces and tears down lower-priority players with a 160ms handoff delay
 *   so Android MediaCodecServer finishes releasing hardware decoder slots before a new session binds.
 * - Provides a software-first [MediaCodecSelector] (`c2.android.*` / `OMX.google.*`) for previews.
 */
@OptIn(UnstableApi::class)
object OmniCodecResourceCoordinator {
    const val TEARDOWN_HANDOFF_MS: Long = 160L

    private data class ActiveSession(
        val sessionId: String,
        val priority: CodecSessionPriority,
        val playerRef: WeakReference<ExoPlayer>,
        val onPreempted: () -> Unit,
    )

    private val mutex = Mutex()
    private val sessions = ConcurrentHashMap<String, ActiveSession>()

    /**
     * Software-first MediaCodecSelector for inline previews so hardware video decoder slots
     * stay reserved for the fullscreen Main Player.
     */
    val softwareFirstPreviewCodecSelector: MediaCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        prioritizeSoftwareDecoders(all)
    }

    internal fun prioritizeSoftwareDecoders(decoders: List<MediaCodecInfo>): List<MediaCodecInfo> {
        if (decoders.size <= 1) return decoders
        val software = decoders.filter { isSoftwareCodecName(it.name) }
        val hardware = decoders.filterNot { isSoftwareCodecName(it.name) }
        return software + hardware
    }

    internal fun isSoftwareCodecName(codecName: String): Boolean {
        val lower = codecName.lowercase()
        return lower.startsWith("c2.android.") ||
            lower.startsWith("omx.google.") ||
            lower.contains(".sw.") ||
            lower.contains("software")
    }

    fun buildRenderersFactory(
        context: Context,
        priority: CodecSessionPriority,
    ): DefaultRenderersFactory = DefaultRenderersFactory(context.applicationContext).apply {
        setEnableDecoderFallback(true)
        if (priority == CodecSessionPriority.INLINE_PREVIEW) {
            setMediaCodecSelector(softwareFirstPreviewCodecSelector)
        }
    }

    /**
     * Preempts any lower-priority or superseded sessions, detaches their video surfaces,
     * releases their ExoPlayer instances, and waits [TEARDOWN_HANDOFF_MS] (160ms) when any
     * decoder was released so the MediaCodec resource manager cleanly reclaims hardware slots.
     */
    suspend fun acquireSession(
        sessionId: String,
        priority: CodecSessionPriority,
        handoffDelayMs: Long = TEARDOWN_HANDOFF_MS,
    ): Boolean = mutex.withLock {
        val toPreempt = sessions.values.filter { existing ->
            existing.sessionId != sessionId && existing.priority.rank <= priority.rank
        }

        if (toPreempt.isEmpty()) {
            return@withLock false
        }

        var releasedAny = false
        toPreempt.forEach { existing ->
            sessions.remove(existing.sessionId)
            runCatching {
                existing.playerRef.get()?.let { player ->
                    player.clearVideoSurface()
                    player.stop()
                    player.release()
                    releasedAny = true
                }
            }.onFailure { err ->
                AppLogger.w("OmniCodecCoordinator", "Error detaching preempted player ${existing.sessionId}", err)
            }
            runCatching { existing.onPreempted() }
        }

        if (releasedAny && handoffDelayMs > 0L) {
            delay(handoffDelayMs)
        }
        releasedAny
    }

    fun registerPlayer(
        sessionId: String,
        priority: CodecSessionPriority,
        player: ExoPlayer,
        onPreempted: () -> Unit = {},
    ) {
        sessions[sessionId] = ActiveSession(
            sessionId = sessionId,
            priority = priority,
            playerRef = WeakReference(player),
            onPreempted = onPreempted,
        )
    }

    fun releaseSession(sessionId: String, player: ExoPlayer? = null) {
        val removed = sessions.remove(sessionId)
        val target = player ?: removed?.playerRef?.get()
        if (target != null) {
            runCatching {
                target.clearVideoSurface()
                target.stop()
                target.release()
            }
        }
    }

    internal fun activeSessionCount(): Int = sessions.size

    internal fun clearForTesting() {
        sessions.clear()
    }
}

data class LoadControlSpec(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val targetBufferBytes: Int,
)

/**
 * Computes network-aware LoadControl budgets:
 * - PREVIEW: lightweight 6 MB cap, short buffers.
 * - LIVE_TV: low-latency buffers (2s..10s, 12 MB cap).
 * - VOD on Wi-Fi / unmetered: generous 64 MB cap (15s..50s).
 * - VOD on metered cellular: conservative 24 MB cap (8s..24s) to save mobile data.
 */
fun resolveOmniLoadControlSpec(
    profile: OmniPlaybackLoadProfile,
    isMeteredNetwork: Boolean,
): LoadControlSpec = when (profile) {
    OmniPlaybackLoadProfile.PREVIEW -> LoadControlSpec(
        minBufferMs = 2_000,
        maxBufferMs = 6_000,
        bufferForPlaybackMs = 500,
        bufferForPlaybackAfterRebufferMs = 1_000,
        targetBufferBytes = 6 * 1024 * 1024, // 6 MB cap
    )

    OmniPlaybackLoadProfile.LIVE_TV -> LoadControlSpec(
        minBufferMs = 2_500,
        maxBufferMs = 10_000,
        bufferForPlaybackMs = 800,
        bufferForPlaybackAfterRebufferMs = 1_500,
        targetBufferBytes = 12 * 1024 * 1024, // 12 MB low-latency live cap
    )

    OmniPlaybackLoadProfile.VOD -> if (isMeteredNetwork) {
        LoadControlSpec(
            minBufferMs = 8_000,
            maxBufferMs = 24_000,
            bufferForPlaybackMs = 1_500,
            bufferForPlaybackAfterRebufferMs = 3_000,
            targetBufferBytes = 24 * 1024 * 1024, // 24 MB cellular cap
        )
    } else {
        LoadControlSpec(
            minBufferMs = 15_000,
            maxBufferMs = 50_000,
            bufferForPlaybackMs = 2_000,
            bufferForPlaybackAfterRebufferMs = 4_000,
            targetBufferBytes = 64 * 1024 * 1024, // 64 MB Wi-Fi cap
        )
    }
}

@OptIn(UnstableApi::class)
fun buildOmniLoadControl(
    context: Context,
    profile: OmniPlaybackLoadProfile,
    isMeteredOverride: Boolean? = null,
): DefaultLoadControl {
    val isMetered = isMeteredOverride ?: isActiveNetworkMetered(context)
    val spec = resolveOmniLoadControlSpec(profile, isMetered)
    return DefaultLoadControl.Builder()
        .setAllocator(DefaultAllocator(true, 64 * 1024))
        .setBufferDurationsMs(
            spec.minBufferMs,
            spec.maxBufferMs,
            spec.bufferForPlaybackMs,
            spec.bufferForPlaybackAfterRebufferMs,
        )
        .setTargetBufferBytes(spec.targetBufferBytes)
        .setPrioritizeTimeOverSizeThresholds(profile != OmniPlaybackLoadProfile.PREVIEW)
        .build()
}

@OptIn(UnstableApi::class)
fun buildOmniBandwidthMeter(context: Context): DefaultBandwidthMeter =
    DefaultBandwidthMeter.Builder(context.applicationContext)
        .setResetOnNetworkTypeChange(true)
        .build()

internal fun isActiveNetworkMetered(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return@runCatching false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    } else {
        cm.isActiveNetworkMetered
    }
}.getOrDefault(false)
