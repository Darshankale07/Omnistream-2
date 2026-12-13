package com.example.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.DurationUtils
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

enum class GestureHudType {
    BRIGHTNESS,
    VOLUME,
    SCRUB,
}

data class GestureHudState(
    val type: GestureHudType,
    val fraction: Float,
    val displayPercent: Int = (fraction * 100f).roundToInt().coerceIn(0, 200),
    val scrubPreviewText: String? = null,
)

private enum class LockedDragAxis {
    NONE,
    VERTICAL_LEFT,
    VERTICAL_RIGHT,
    HORIZONTAL_SCRUB,
    SWIPE_DOWN_MINIMIZE,
}

/**
 * Full-screen & Portrait OTT gesture layer providing YouTube / JioHotstar-grade touch ergonomics:
 * - Single tap: toggle controls overlay (or unlock pill when locked)
 * - 3-zone double-tap:
 *   - Left third: cumulative -10s / -20s / -30s seek
 *   - Center third: instant play/pause toggle
 *   - Right third: cumulative +10s / +20s / +30s seek
 * - Long-press anywhere: temporary 2x playback speed while held, restoring on release
 * - Axis-locked drags:
 *   - Left vertical drag (fullscreen): Window screen brightness (5-100%)
 *   - Right vertical drag (fullscreen): Hardware volume (0-100%) + LoudnessEnhancer DSP boost (101-200%)
 *   - Horizontal drag (fullscreen): precision timeline scrub with live timestamp preview HUD
 *   - Vertical swipe down (portrait): smoothly minimizes Watch Screen into Floating Mini-Player
 */
@Composable
fun OttPlayerGestureLayer(
    activity: Activity?,
    isLocked: Boolean,
    isLive: Boolean,
    isInPipMode: Boolean,
    isPortraitMode: Boolean = false,
    currentPositionMs: Long = 0L,
    durationMs: Long = 0L,
    currentVolumeBoostPercent: Int = 100,
    onSingleTap: () -> Unit,
    onDoubleTapSeek: (deltaMs: Long, label: String) -> Unit,
    onCenterDoubleTap: () -> Unit = {},
    onHorizontalScrubCommit: (targetPositionMs: Long) -> Unit = {},
    onVolumeBoostPercentChanged: (percent: Int) -> Unit = {},
    onBoostSpeedChanged: (active: Boolean) -> Unit,
    onSwipeDownMinimize: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var hudState by remember { mutableStateOf<GestureHudState?>(null) }
    var isBoosting2x by remember { mutableStateOf(false) }
    var currentBrightness by remember(activity) {
        val initial = activity?.window?.attributes?.screenBrightness
            ?.takeIf { it in 0.05f..1f } ?: 0.5f
        mutableFloatStateOf(initial)
    }
    // 0.0..2.0 where 0.0..1.0 = hardware AudioManager volume and 1.01..2.0 = LoudnessEnhancer DSP boost
    var combinedVolumeLevel by remember { mutableFloatStateOf(0.5f) }
    var lastDoubleTapSide by remember { mutableIntStateOf(0) } // -1 left, +1 right
    var cumulativeSeekSeconds by remember { mutableIntStateOf(0) }
    var lastDoubleTapAtMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(hudState) {
        if (hudState != null && hudState?.type != GestureHudType.SCRUB) {
            delay(950L)
            hudState = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(isLocked, isLive, isInPipMode) {
                if (isInPipMode) return@pointerInput
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = { offset ->
                        if (isLocked) return@detectTapGestures
                        val third = size.width / 3f
                        when {
                            offset.x < third -> {
                                if (isLive) return@detectTapGestures
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val now = System.currentTimeMillis()
                                val nextSec = if (lastDoubleTapSide == -1 && now - lastDoubleTapAtMs < 1_100L) {
                                    cumulativeSeekSeconds + 10
                                } else {
                                    10
                                }
                                lastDoubleTapSide = -1
                                cumulativeSeekSeconds = nextSec
                                lastDoubleTapAtMs = now
                                onDoubleTapSeek(-10_000L, "-${nextSec}s")
                            }
                            offset.x > third * 2f -> {
                                if (isLive) return@detectTapGestures
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val now = System.currentTimeMillis()
                                val nextSec = if (lastDoubleTapSide == 1 && now - lastDoubleTapAtMs < 1_100L) {
                                    cumulativeSeekSeconds + 10
                                } else {
                                    10
                                }
                                lastDoubleTapSide = 1
                                cumulativeSeekSeconds = nextSec
                                lastDoubleTapAtMs = now
                                onDoubleTapSeek(10_000L, "+${nextSec}s")
                            }
                            else -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onCenterDoubleTap()
                            }
                        }
                    },
                    onLongPress = {
                        if (isLocked || isLive) return@detectTapGestures
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        isBoosting2x = true
                        onBoostSpeedChanged(true)
                    },
                    onPress = {
                        try {
                            tryAwaitRelease()
                        } finally {
                            if (isBoosting2x) {
                                isBoosting2x = false
                                onBoostSpeedChanged(false)
                            }
                        }
                    },
                )
            }
            .pointerInput(
                isLocked,
                isInPipMode,
                isPortraitMode,
                isLive,
                currentPositionMs,
                durationMs,
                currentVolumeBoostPercent,
                activity,
            ) {
                if (isLocked || isInPipMode) return@pointerInput
                var lockedAxis = LockedDragAxis.NONE
                var startX = 0f
                var accumX = 0f
                var accumY = 0f
                var scrubStartPosMs = 0L
                var scrubTargetPosMs = 0L

                detectDragGestures(
                    onDragStart = { startOffset ->
                        lockedAxis = LockedDragAxis.NONE
                        startX = startOffset.x
                        accumX = 0f
                        accumY = 0f
                        scrubStartPosMs = currentPositionMs
                        scrubTargetPosMs = currentPositionMs
                        if (audioManager != null) {
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                            val hwFrac = curVol.toFloat() / maxVol.toFloat()
                            combinedVolumeLevel = if (hwFrac >= 0.99f && currentVolumeBoostPercent > 100) {
                                currentVolumeBoostPercent / 100f
                            } else {
                                hwFrac
                            }
                        }
                        if (activity != null) {
                            val attrVal = activity.window.attributes.screenBrightness
                            if (attrVal in 0.05f..1f) {
                                currentBrightness = attrVal
                            }
                        }
                    },
                    onDragEnd = {
                        if (lockedAxis == LockedDragAxis.HORIZONTAL_SCRUB && !isLive && durationMs > 0L) {
                            onHorizontalScrubCommit(scrubTargetPosMs)
                            hudState = null
                        } else if (lockedAxis == LockedDragAxis.SWIPE_DOWN_MINIMIZE && accumY > 72f) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSwipeDownMinimize()
                        }
                        lockedAxis = LockedDragAxis.NONE
                    },
                    onDragCancel = {
                        if (lockedAxis == LockedDragAxis.HORIZONTAL_SCRUB) {
                            hudState = null
                        }
                        lockedAxis = LockedDragAxis.NONE
                    },
                    onDrag = { change, dragAmount ->
                        accumX += dragAmount.x
                        accumY += dragAmount.y

                        // Axis lock once user passes touch slop (14px)
                        if (lockedAxis == LockedDragAxis.NONE) {
                            val absX = abs(accumX)
                            val absY = abs(accumY)
                            if (absX < 14f && absY < 14f) return@detectDragGestures
                            lockedAxis = when {
                                isPortraitMode && absY > absX && accumY > 0f -> LockedDragAxis.SWIPE_DOWN_MINIMIZE
                                !isPortraitMode && absX > absY && !isLive && durationMs > 0L -> LockedDragAxis.HORIZONTAL_SCRUB
                                !isPortraitMode && absY >= absX && startX < size.width / 2f -> LockedDragAxis.VERTICAL_LEFT
                                !isPortraitMode && absY >= absX -> LockedDragAxis.VERTICAL_RIGHT
                                else -> LockedDragAxis.NONE
                            }
                        }

                        when (lockedAxis) {
                            LockedDragAxis.SWIPE_DOWN_MINIMIZE -> {
                                change.consume()
                            }
                            LockedDragAxis.VERTICAL_LEFT -> {
                                change.consume()
                                val heightPx = size.height.coerceAtLeast(300).toFloat()
                                val deltaFraction = -dragAmount.y / (heightPx * 0.65f)
                                val next = (currentBrightness + deltaFraction).coerceIn(0.05f, 1.0f)
                                currentBrightness = next
                                activity?.window?.let { window ->
                                    val attrs = window.attributes
                                    attrs.screenBrightness = next
                                    window.attributes = attrs
                                }
                                hudState = GestureHudState(
                                    type = GestureHudType.BRIGHTNESS,
                                    fraction = next,
                                    displayPercent = (next * 100f).roundToInt().coerceIn(5, 100),
                                )
                            }
                            LockedDragAxis.VERTICAL_RIGHT -> {
                                change.consume()
                                if (audioManager != null) {
                                    val heightPx = size.height.coerceAtLeast(300).toFloat()
                                    val deltaFraction = -dragAmount.y / (heightPx * 0.55f)
                                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                    combinedVolumeLevel = (combinedVolumeLevel + deltaFraction).coerceIn(0f, 2.0f)
                                    val hwFraction = combinedVolumeLevel.coerceIn(0f, 1.0f)
                                    val targetVol = (hwFraction * maxVol).roundToInt().coerceIn(0, maxVol)
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                    val boostPct = if (combinedVolumeLevel > 1.0f) {
                                        (combinedVolumeLevel * 100f).roundToInt().coerceIn(101, 200)
                                    } else {
                                        100
                                    }
                                    onVolumeBoostPercentChanged(boostPct)
                                    val displayPct = (combinedVolumeLevel * 100f).roundToInt().coerceIn(0, 200)
                                    hudState = GestureHudState(
                                        type = GestureHudType.VOLUME,
                                        fraction = (combinedVolumeLevel / 2.0f).coerceIn(0f, 1f),
                                        displayPercent = displayPct,
                                    )
                                }
                            }
                            LockedDragAxis.HORIZONTAL_SCRUB -> {
                                change.consume()
                                val widthPx = size.width.coerceAtLeast(400).toFloat()
                                // Full width drag covers 90 seconds of precision scrubbing
                                val deltaMs = ((accumX / widthPx) * 90_000L).toLong()
                                scrubTargetPosMs = (scrubStartPosMs + deltaMs).coerceIn(0L, durationMs)
                                val deltaSec = ((scrubTargetPosMs - scrubStartPosMs) / 1000L)
                                val sign = if (deltaSec >= 0L) "+" else ""
                                val preview = "${DurationUtils.formatDurationMs(scrubTargetPosMs)} (${sign}${deltaSec}s)"
                                hudState = GestureHudState(
                                    type = GestureHudType.SCRUB,
                                    fraction = (scrubTargetPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f),
                                    scrubPreviewText = preview,
                                )
                            }
                            LockedDragAxis.NONE -> Unit
                        }
                    },
                )
            }
            .testTag("ott_player_gesture_layer"),
    ) {
        // Temporary 2x Speed Boost Pill
        AnimatedVisibility(
            visible = isBoosting2x && !isInPipMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 24.dp),
        ) {
            Surface(
                color = Color(0xCC090B10),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("player_2x_boost_badge"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "⏩ ${stringResource(R.string.player_speed_2x_boost)}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // Slim Minimal Vertical HUD Bars (Brightness left / Volume right) & Horizontal Scrub Pill
        AnimatedVisibility(
            visible = hudState != null && !isInPipMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(
                    when (hudState?.type) {
                        GestureHudType.BRIGHTNESS -> Alignment.CenterStart
                        GestureHudType.VOLUME -> Alignment.CenterEnd
                        else -> Alignment.Center
                    },
                )
                .padding(horizontal = 24.dp),
        ) {
            hudState?.let { hud ->
                val barColor = if (hud.type == GestureHudType.VOLUME && hud.displayPercent > 100) {
                    Color(0xFFE11D48)
                } else {
                    Color(0xFF6C5CE7)
                }
                if (hud.type == GestureHudType.SCRUB) {
                    Surface(
                        color = Color(0xDC0E0E1A),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.testTag("player_gesture_hud_scrub"),
                    ) {
                        Column(
                            modifier = Modifier
                                .width(180.dp)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = hud.scrubPreviewText.orEmpty(),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            LinearProgressIndicator(
                                progress = { hud.fraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .width(144.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                color = barColor,
                                trackColor = Color.White.copy(alpha = 0.22f),
                            )
                        }
                    }
                } else {
                    val iconGlyph = if (hud.type == GestureHudType.BRIGHTNESS) "☀" else "🔊"
                    Surface(
                        color = Color(0xCC0E0E1A),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("player_gesture_hud_${hud.type.name.lowercase()}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = iconGlyph,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                            Box(
                                modifier = Modifier
                                    .width(5.dp)
                                    .height(96.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                                    drawRect(color = Color.White.copy(alpha = 0.22f), size = size)
                                    val filledH = size.height * hud.fraction.coerceIn(0f, 1f)
                                    drawRect(
                                        color = barColor,
                                        topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - filledH),
                                        size = androidx.compose.ui.geometry.Size(size.width, filledH),
                                    )
                                }
                            }
                            Text(
                                text = "${hud.displayPercent}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}
