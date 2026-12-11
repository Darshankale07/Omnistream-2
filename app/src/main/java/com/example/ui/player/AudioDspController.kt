package com.example.ui.player

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import com.example.core.AppLogger
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 5-band parametric presets targeting 60Hz, 230Hz, 910Hz, 3.6kHz, and 14kHz in millibels (mB).
 */
enum class AudioDspPreset(
    val displayName: String,
    val bandLevelsMb: List<Int>,
    val defaultBassStrength: Int,
) {
    FLAT("Flat", listOf(0, 0, 0, 0, 0), 0),
    CINEMA("Cinema", listOf(350, 150, 50, 250, 300), 350),
    BASS_BOOST("Bass Boost", listOf(600, 350, 0, 50, 150), 750),
    VOICE_CLARITY("Voice Clarity", listOf(-250, -50, 350, 500, 150), 0),
    NIGHT("Night", listOf(-350, -100, 200, 300, -150), 0),
}

data class AudioDspState(
    val enabled: Boolean = false,
    val preset: AudioDspPreset = AudioDspPreset.FLAT,
    val bandLevelsMb: List<Int> = AudioDspPreset.FLAT.bandLevelsMb,
    val bassBoostStrength: Int = 0, // 0..1000
    val volumeBoostPercent: Int = 100, // 100..200 (101..200 maps to LoudnessEnhancer 0..+1500mB)
) {
    val loudnessGainMb: Int
        get() = AudioDspController.computeLoudnessGainMb(volumeBoostPercent)
}

/**
 * Hardware Audio DSP controller wrapping Android Equalizer (5-band), BassBoost, and
 * LoudnessEnhancer (101-200% boost up to +1500mB).
 *
 * Gracefully degrades on emulators or devices where AudioEffect creation is unsupported,
 * and guarantees clean native resource release via [release].
 */
class AudioDspController {

    private var boundSessionId: Int = 0
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var lastAppliedState: AudioDspState = AudioDspState()

    @Synchronized
    fun attachToSession(audioSessionId: Int, state: AudioDspState = lastAppliedState) {
        if (audioSessionId <= 0) return
        if (boundSessionId == audioSessionId && (equalizer != null || loudnessEnhancer != null)) {
            applyState(state)
            return
        }
        release()
        boundSessionId = audioSessionId
        lastAppliedState = state

        equalizer = runCatching { Equalizer(0, audioSessionId) }
            .onFailure { AppLogger.w(TAG, "Equalizer unavailable for session $audioSessionId", it) }
            .getOrNull()

        bassBoost = runCatching { BassBoost(0, audioSessionId) }
            .onFailure { AppLogger.w(TAG, "BassBoost unavailable for session $audioSessionId", it) }
            .getOrNull()

        loudnessEnhancer = runCatching { LoudnessEnhancer(audioSessionId) }
            .onFailure { AppLogger.w(TAG, "LoudnessEnhancer unavailable for session $audioSessionId", it) }
            .getOrNull()

        applyState(state)
    }

    @Synchronized
    fun applyState(state: AudioDspState) {
        lastAppliedState = state
        applyEqualizer(state)
        applyBassBoost(state)
        applyLoudnessEnhancer(state.volumeBoostPercent)
    }

    private fun applyEqualizer(state: AudioDspState) {
        val eq = equalizer ?: return
        runCatching {
            eq.enabled = state.enabled
            if (!state.enabled) return@runCatching
            val numBands = eq.numberOfBands.toInt().coerceAtLeast(0)
            if (numBands == 0) return@runCatching
            val range = eq.bandLevelRange
            val minMb = range.getOrNull(0)?.toInt() ?: MIN_BAND_MB
            val maxMb = range.getOrNull(1)?.toInt() ?: MAX_BAND_MB

            for (bandIdx in 0 until numBands) {
                val centerHz = eq.getCenterFreq(bandIdx.toShort()) / 1000
                val targetSlot = nearestCanonicalBandIndex(centerHz)
                val targetMb = state.bandLevelsMb.getOrElse(targetSlot) { 0 }
                    .coerceIn(minMb, maxMb)
                eq.setBandLevel(bandIdx.toShort(), targetMb.toShort())
            }
        }.onFailure {
            AppLogger.w(TAG, "Failed applying Equalizer state", it)
        }
    }

    private fun applyBassBoost(state: AudioDspState) {
        val bass = bassBoost ?: return
        runCatching {
            val strength = state.bassBoostStrength.coerceIn(0, MAX_BASS_STRENGTH)
            val shouldEnable = state.enabled && strength > 0
            bass.enabled = shouldEnable
            if (shouldEnable && bass.strengthSupported) {
                bass.setStrength(strength.toShort())
            }
        }.onFailure {
            AppLogger.w(TAG, "Failed applying BassBoost state", it)
        }
    }

    private fun applyLoudnessEnhancer(volumeBoostPercent: Int) {
        val enhancer = loudnessEnhancer ?: return
        runCatching {
            val gainMb = computeLoudnessGainMb(volumeBoostPercent)
            val shouldEnable = gainMb > 0
            enhancer.setTargetGain(gainMb)
            enhancer.enabled = shouldEnable
        }.onFailure {
            AppLogger.w(TAG, "Failed applying LoudnessEnhancer gain", it)
        }
    }

    @Synchronized
    fun release() {
        runCatching { equalizer?.enabled = false }
        runCatching { equalizer?.release() }
        equalizer = null

        runCatching { bassBoost?.enabled = false }
        runCatching { bassBoost?.release() }
        bassBoost = null

        runCatching { loudnessEnhancer?.enabled = false }
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null

        boundSessionId = 0
    }

    companion object {
        private const val TAG = "AudioDspController"
        const val MIN_BAND_MB = -1200
        const val MAX_BAND_MB = 1200
        const val MAX_BASS_STRENGTH = 1000
        const val MAX_LOUDNESS_GAIN_MB = 1500
        val BAND_LABELS: List<String> = listOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")
        val CANONICAL_BAND_FREQS_HZ: List<Int> = listOf(60, 230, 910, 3600, 14000)

        /**
         * Maps 100% -> 0mB and 101..200% linearly to 15..1500mB for LoudnessEnhancer.
         */
        fun computeLoudnessGainMb(volumeBoostPercent: Int): Int {
            val clamped = volumeBoostPercent.coerceIn(100, 200)
            if (clamped <= 100) return 0
            val fraction = (clamped - 100) / 100f
            return (fraction * MAX_LOUDNESS_GAIN_MB).roundToInt().coerceIn(0, MAX_LOUDNESS_GAIN_MB)
        }

        internal fun nearestCanonicalBandIndex(centerFreqHz: Int): Int {
            var bestIndex = 0
            var bestDist = Int.MAX_VALUE
            CANONICAL_BAND_FREQS_HZ.forEachIndexed { idx, freq ->
                val dist = abs(freq - centerFreqHz)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIndex = idx
                }
            }
            return bestIndex
        }
    }
}
