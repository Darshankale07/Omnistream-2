package com.example.core

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * API-24-compatible time & calendar helper pinned to IST (Asia/Kolkata) for the
 * 7-day rolling Airing Schedule calendar and TV Series upcoming episode countdowns.
 */
object ScheduleTimeFormatter {
    const val IST_ZONE_ID: String = "Asia/Kolkata"
    val DAY_LABELS: List<String> = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    /**
     * Returns 0 = Mon, 1 = Tue, ..., 6 = Sun in IST (Asia/Kolkata).
     */
    fun istDayOfWeekIndex(epochMillis: Long): Int {
        val cal = Calendar.getInstance(TimeZone.getTimeZone(IST_ZONE_ID)).apply {
            timeInMillis = epochMillis
        }
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> 0
            Calendar.TUESDAY -> 1
            Calendar.WEDNESDAY -> 2
            Calendar.THURSDAY -> 3
            Calendar.FRIDAY -> 4
            Calendar.SATURDAY -> 5
            Calendar.SUNDAY -> 6
            else -> 0
        }
    }

    /**
     * Formats an epoch timestamp (seconds) into local IST time, e.g. "09:30 PM IST".
     */
    fun formatIstAirTime(epochSeconds: Long): String {
        val formatter = SimpleDateFormat("hh:mm a", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(IST_ZONE_ID)
        }
        return "${formatter.format(Date(epochSeconds * 1000L))} IST"
    }

    /**
     * Formats an epoch timestamp (seconds) into short IST date, e.g. "Tue, 14 Oct".
     */
    fun formatIstShortDate(epochSeconds: Long): String {
        val formatter = SimpleDateFormat("EEE, dd MMM", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(IST_ZONE_ID)
        }
        return formatter.format(Date(epochSeconds * 1000L))
    }

    /**
     * Formats a concise relative countdown label for upcoming episodes.
     */
    fun formatCountdown(
        targetEpochSeconds: Long?,
        fallbackAirDate: String?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): String {
        if (targetEpochSeconds == null) {
            return fallbackAirDate?.takeIf { it.isNotBlank() }?.let { "Airs $it" } ?: "Upcoming"
        }
        val diffSeconds = targetEpochSeconds - (nowEpochMillis / 1000L)
        if (diffSeconds <= 0L) {
            return "Airing today • ${formatIstAirTime(targetEpochSeconds)}"
        }
        val totalMinutes = diffSeconds / 60L
        val days = totalMinutes / (60L * 24L)
        val hours = (totalMinutes % (60L * 24L)) / 60L
        val minutes = totalMinutes % 60L
        return when {
            days >= 1L -> "In ${days}d ${hours}h • ${formatIstShortDate(targetEpochSeconds)}"
            hours >= 1L -> "In ${hours}h ${minutes}m • ${formatIstAirTime(targetEpochSeconds)}"
            else -> "In ${minutes.coerceAtLeast(1L)}m • ${formatIstAirTime(targetEpochSeconds)}"
        }
    }

    /**
     * Returns 0 = Mon, 1 = Tue, ..., 6 = Sun in the specified (default: device local) timezone.
     */
    fun localDayOfWeekIndex(
        epochMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Int {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMillis
        }
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> 0
            Calendar.TUESDAY -> 1
            Calendar.WEDNESDAY -> 2
            Calendar.THURSDAY -> 3
            Calendar.FRIDAY -> 4
            Calendar.SATURDAY -> 5
            Calendar.SUNDAY -> 6
            else -> 0
        }
    }

    /**
     * Formats an epoch timestamp (seconds) into device-local air time, e.g. "09:30 PM".
     */
    fun formatLocalAirTime(
        epochSeconds: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val formatter = SimpleDateFormat("hh:mm a", locale).apply {
            this.timeZone = timeZone
        }
        return formatter.format(Date(epochSeconds * 1000L))
    }

    /**
     * Formats an epoch timestamp (seconds) into short device-local date, e.g. "Tue, 14 Oct".
     */
    fun formatLocalShortDate(
        epochSeconds: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val formatter = SimpleDateFormat("EEE, dd MMM", locale).apply {
            this.timeZone = timeZone
        }
        return formatter.format(Date(epochSeconds * 1000L))
    }

    /**
     * Returns epoch seconds for midnight (00:00:00) of today in the specified timezone.
     */
    fun localStartOfTodayEpochSeconds(
        nowEpochMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowEpochMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis / 1000L
    }
}
