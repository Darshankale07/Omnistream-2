package com.example.ui.player

import java.util.Locale

/**
 * Pure Kotlin cue timestamp shifter for WebVTT (.vtt) and SubRip (.srt) subtitles.
 * Supports shifting cue timings between -5.0s and +5.0s in 0.5s increments while
 * preserving cue styling/positioning suffixes and clamping shifted timestamps to >= 0ms.
 */
object SubtitleTimestampShifter {

    const val MIN_OFFSET_MS: Long = -5_000L
    const val MAX_OFFSET_MS: Long = 5_000L
    const val STEP_MS: Long = 500L

    private val CUE_LINE_REGEX = Regex(
        pattern = """^(\s*)(\d{1,2}:)?(\d{2}):(\d{2})([.,])(\d{3})(\s*-->\s*)(\d{1,2}:)?(\d{2}):(\d{2})([.,])(\d{3})(.*)$""",
    )

    fun clampOffsetMs(offsetMs: Long): Long {
        val snapped = (offsetMs / STEP_MS) * STEP_MS
        return snapped.coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
    }

    fun formatOffsetLabel(offsetMs: Long): String {
        val seconds = offsetMs / 1000.0
        return when {
            offsetMs > 0L -> String.format(Locale.US, "+%.1fs", seconds)
            offsetMs < 0L -> String.format(Locale.US, "%.1fs", seconds)
            else -> "0.0s"
        }
    }

    fun shiftSubtitleText(raw: String, offsetMs: Long): String {
        if (offsetMs == 0L || raw.isEmpty()) return raw
        val normalized = raw.replace("\r\n", "\n")
        val lines = normalized.split('\n')
        val out = StringBuilder(raw.length + 32)
        lines.forEachIndexed { index, line ->
            val match = CUE_LINE_REGEX.matchEntire(line)
            if (match != null) {
                val leading = match.groupValues[1]
                val startHoursStr = match.groupValues[2]
                val startMin = match.groupValues[3].toLong()
                val startSec = match.groupValues[4].toLong()
                val startSep = match.groupValues[5]
                val startMs = match.groupValues[6].toLong()
                val arrow = match.groupValues[7]
                val endHoursStr = match.groupValues[8]
                val endMin = match.groupValues[9].toLong()
                val endSec = match.groupValues[10].toLong()
                val endSep = match.groupValues[11]
                val endMs = match.groupValues[12].toLong()
                val trailing = match.groupValues[13]

                val startTotal = toTotalMs(startHoursStr, startMin, startSec, startMs)
                val endTotal = toTotalMs(endHoursStr, endMin, endSec, endMs)
                val shiftedStart = (startTotal + offsetMs).coerceAtLeast(0L)
                val shiftedEnd = (endTotal + offsetMs).coerceAtLeast(shiftedStart + 50L)

                out.append(leading)
                out.append(formatTimestamp(shiftedStart, startSep, includeHours = startHoursStr.isNotEmpty() || shiftedStart >= 3_600_000L))
                out.append(arrow)
                out.append(formatTimestamp(shiftedEnd, endSep, includeHours = endHoursStr.isNotEmpty() || shiftedEnd >= 3_600_000L))
                out.append(trailing)
            } else {
                out.append(line)
            }
            if (index < lines.lastIndex) {
                out.append('\n')
            }
        }
        return out.toString()
    }

    private fun toTotalMs(hoursWithColon: String, minutes: Long, seconds: Long, millis: Long): Long {
        val hours = hoursWithColon.removeSuffix(":").toLongOrNull() ?: 0L
        return ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L + millis
    }

    private fun formatTimestamp(totalMs: Long, separator: String, includeHours: Boolean): String {
        val safe = totalMs.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return if (includeHours || hours > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d%s%03d", hours, minutes, seconds, separator, millis)
        } else {
            String.format(Locale.US, "%02d:%02d%s%03d", minutes, seconds, separator, millis)
        }
    }
}
