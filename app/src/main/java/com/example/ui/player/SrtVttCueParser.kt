package com.example.ui.player

/**
 * A single parsed subtitle cue in milliseconds.
 */
data class ParsedSubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * Fast, pure-Kotlin SRT and WebVTT parser and cue lookup engine enabling:
 * - Zero-restart live subtitle binding (no ExoPlayer prepare/seek interruption)
 * - Bilingual dual-subtitle rendering (primary + secondary tracks simultaneously)
 * - Instant +/- 100ms sync offset adjustment
 */
object SrtVttCueParser {

    private val TIMING_LINE_REGEX = Regex(
        """(\d{1,2}:)?(\d{2}):(\d{2})[.,](\d{1,3})\s*-->\s*(\d{1,2}:)?(\d{2}):(\d{2})[.,](\d{1,3})""",
    )
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val ASS_TAG_REGEX = Regex("""\{\\[^}]*\}""")

    fun parse(rawContent: String): List<ParsedSubtitleCue> {
        if (rawContent.isBlank()) return emptyList()
        val normalized = rawContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        val lines = normalized.lines()
        val cues = ArrayList<ParsedSubtitleCue>(128)
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val match = TIMING_LINE_REGEX.find(line)
            if (match != null) {
                val startMs = parseTimestampMs(
                    hoursStr = match.groupValues[1],
                    minutesStr = match.groupValues[2],
                    secondsStr = match.groupValues[3],
                    millisStr = match.groupValues[4],
                )
                val endMs = parseTimestampMs(
                    hoursStr = match.groupValues[5],
                    minutesStr = match.groupValues[6],
                    secondsStr = match.groupValues[7],
                    millisStr = match.groupValues[8],
                )
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank()) {
                    val cleaned = sanitizeCueLine(lines[i])
                    if (cleaned.isNotEmpty()) {
                        textLines.add(cleaned)
                    }
                    i++
                }
                if (endMs > startMs && textLines.isNotEmpty()) {
                    cues.add(
                        ParsedSubtitleCue(
                            startMs = startMs,
                            endMs = endMs,
                            text = textLines.joinToString("\n"),
                        ),
                    )
                }
            } else {
                i++
            }
        }
        return cues.sortedBy { it.startMs }
    }

    /**
     * Looks up the active cue text at [positionMs] shifted by [offsetMs].
     * Positive [offsetMs] delays subtitles (shows earlier cue at current video time);
     * negative [offsetMs] advances subtitles.
     */
    fun activeCueTextAt(
        cues: List<ParsedSubtitleCue>,
        positionMs: Long,
        offsetMs: Long = 0L,
    ): String? {
        if (cues.isEmpty()) return null
        val effectivePos = (positionMs - offsetMs).coerceAtLeast(0L)
        // Binary search for the rightmost cue with startMs <= effectivePos
        var lo = 0
        var hi = cues.lastIndex
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= effectivePos) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (candidate < 0) return null

        // Collect overlapping active cues around candidate
        val active = mutableListOf<String>()
        var idx = candidate
        while (idx >= 0 && cues[idx].endMs >= effectivePos && candidate - idx <= 4) {
            val cue = cues[idx]
            if (effectivePos in cue.startMs..cue.endMs) {
                active.add(0, cue.text)
            }
            idx--
        }
        return active.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun parseTimestampMs(
        hoursStr: String,
        minutesStr: String,
        secondsStr: String,
        millisStr: String,
    ): Long {
        val hours = hoursStr.removeSuffix(":").toLongOrNull() ?: 0L
        val minutes = minutesStr.toLongOrNull() ?: 0L
        val seconds = secondsStr.toLongOrNull() ?: 0L
        val millis = when (millisStr.length) {
            1 -> (millisStr.toLongOrNull() ?: 0L) * 100L
            2 -> (millisStr.toLongOrNull() ?: 0L) * 10L
            else -> millisStr.take(3).toLongOrNull() ?: 0L
        }
        return ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L + millis
    }

    private fun sanitizeCueLine(raw: String): String {
        return raw
            .replace(HTML_TAG_REGEX, "")
            .replace(ASS_TAG_REGEX, "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .trim()
    }
}
