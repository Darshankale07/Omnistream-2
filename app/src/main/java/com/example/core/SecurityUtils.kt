package com.example.core

import androidx.annotation.StringRes
import com.example.R
import java.net.URI
import java.util.Locale
import kotlin.math.abs

object UrlSecurity {
    val BLOCKED_SCHEMES: Set<String> = setOf(
        "javascript",
        "file",
        "data",
        "intent",
        "vbscript",
        "blob",
        "about",
    )

    fun isBlockedScheme(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val colonIndex = trimmed.indexOf(':')
        if (colonIndex <= 0) return false
        val scheme = trimmed.substring(0, colonIndex).lowercase(Locale.US)
        return scheme in BLOCKED_SCHEMES
    }

    fun isSafeHttpsUrl(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val trimmed = raw.trim()
        if (trimmed.any { it == '\r' || it == '\n' || it.isISOControl() }) return false
        if (isBlockedScheme(trimmed)) return false
        return try {
            val uri = URI(trimmed)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun sanitizeHttpsUrlOrNull(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        return if (isSafeHttpsUrl(trimmed)) trimmed else null
    }

    /**
     * Allows only HTTPS network media URIs or Android Storage Access Framework content:// URIs
     * (for user-picked local .srt/.vtt subtitle files). Explicitly rejects http:, file:,
     * javascript:, data:, intent:, and malformed URIs.
     */
    fun isSafeMediaUriString(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val trimmed = raw.trim()
        if (trimmed.any { it == '\r' || it == '\n' || it.isISOControl() }) return false
        if (isBlockedScheme(trimmed)) return false
        val colonIndex = trimmed.indexOf(':')
        if (colonIndex <= 0) return false
        val scheme = trimmed.substring(0, colonIndex).lowercase(Locale.US)
        return when (scheme) {
            "https" -> isSafeHttpsUrl(trimmed)
            "content" -> trimmed.startsWith("content://", ignoreCase = true)
            else -> false
        }
    }

    /**
     * Strict HTTPS allow-list of official OTT streaming, rental, buy, and metadata hosts.
     * Prevents phishing/open-redirect deep links from untrusted domains or non-HTTPS schemes.
     */
    val ALLOWED_OTT_DOMAINS: Set<String> = setOf(
        "netflix.com",
        "primevideo.com",
        "amazon.in",
        "amazon.com",
        "amazon.co.uk",
        "hotstar.com",
        "disneyplus.com",
        "tv.apple.com",
        "apple.com",
        "sonyliv.com",
        "zee5.com",
        "jiocinema.com",
        "mxplayer.in",
        "aha.video",
        "sunnxt.com",
        "hoichoi.tv",
        "lionsgateplay.com",
        "erosnow.com",
        "mubi.com",
        "crunchyroll.com",
        "hulu.com",
        "max.com",
        "paramountplus.com",
        "peacocktv.com",
        "youtube.com",
        "youtu.be",
        "play.google.com",
        "justwatch.com",
        "themoviedb.org",
        "imdb.com",
        "letterboxd.com",
        "rottentomatoes.com",
        "metacritic.com",
        "click.justwatch.com",
    )

    fun isAllowedOttDeepLinkUrl(raw: String?): Boolean {
        val safe = sanitizeHttpsUrlOrNull(raw) ?: return false
        return try {
            val uri = URI(safe)
            if (!uri.userInfo.isNullOrEmpty()) return false
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
            ALLOWED_OTT_DOMAINS.any { allowed ->
                host == allowed || host.endsWith(".$allowed")
            }
        } catch (_: Exception) {
            false
        }
    }

    fun sanitizeOttDeepLinkOrNull(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        return if (isAllowedOttDeepLinkUrl(trimmed)) trimmed else null
    }

    /**
     * Strict HTTPS allow-list of official anime streaming hosts returned via AniList externalLinks.
     * Explicitly rejects non-HTTPS schemes (http, javascript, file, data, intent) and unknown domains.
     */
    val ALLOWED_ANIME_STREAMING_DOMAINS: Set<String> = ALLOWED_OTT_DOMAINS + setOf(
        "hidive.com",
        "funimation.com",
        "tubitv.com",
        "pluto.tv",
        "bilibili.tv",
        "bilibili.com",
        "vrv.co",
        "retrocrush.tv",
        "iq.com",
        "wetv.vip",
        "viu.com",
        "viki.com",
        "abema.tv",
        "nicovideo.jp",
        "amazon.co.jp",
        "dailymotion.com",
        "animationdigitalnetwork.fr",
        "animationdigitalnetwork.com",
        "wakanim.tv",
        "aniplus-asia.com",
        "muse.tw",
        "peacocktv.com",
        "adultswim.com",
        "starplus.com",
    )

    fun isAllowedAnimeStreamingUrl(raw: String?): Boolean {
        val safe = sanitizeHttpsUrlOrNull(raw) ?: return false
        return try {
            val uri = URI(safe)
            if (!uri.userInfo.isNullOrEmpty()) return false
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
            ALLOWED_ANIME_STREAMING_DOMAINS.any { allowed ->
                host == allowed || host.endsWith(".$allowed")
            }
        } catch (_: Exception) {
            false
        }
    }

    fun sanitizeAnimeStreamingUrlOrNull(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        return if (isAllowedAnimeStreamingUrl(trimmed)) trimmed else null
    }

    private val DAILYMOTION_ID_REGEX = Regex("^[A-Za-z0-9]{4,20}$")

    fun buildAnimeTrailerUrlOrNull(id: String?, site: String?): String? {
        val cleanId = id?.trim().orEmpty()
        if (cleanId.isEmpty()) return null
        return when (site?.trim()?.lowercase(Locale.US)) {
            null, "", "youtube" -> {
                val safeId = sanitizeYoutubeVideoIdOrNull(cleanId) ?: return null
                "https://www.youtube.com/watch?v=$safeId"
            }
            "dailymotion" -> {
                val safeId = cleanId.takeIf { DAILYMOTION_ID_REGEX.matches(it) } ?: return null
                "https://www.dailymotion.com/video/$safeId"
            }
            else -> null
        }
    }

    private val YOUTUBE_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,20}$")

    private val PLACEHOLDER_HOST_TOKENS = listOf(
        "placeholder",
        "your-",
        "your_",
        "your-active-http-addon-domain",
        "update-with-current-",
        "update-with-",
        "changeme",
        "replace-me",
        "replace_me",
        "unconfigured",
        "not-configured",
        "example.invalid",
    )

    private val PLACEHOLDER_EXACT_HOSTS = setOf(
        "localhost",
        "127.0.0.1",
        "0.0.0.0",
        "example.com",
        "www.example.com",
        "stream.example.com",
        "addon.example.com",
    )

    /**
     * Returns true when [raw] contains template/placeholder tokens (e.g. `YOUR-ACTIVE-HTTP-ADDON-DOMAIN`
     * or `UPDATE-WITH-CURRENT-HINDI-ANIME-DOMAIN.tld`) indicating the entry still needs a live domain.
     */
    fun isPlaceholderProviderUrl(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains('<') || lower.contains('>') || lower.contains('{') || lower.contains('}')) {
            return true
        }
        val host = runCatching { URI(trimmed).host?.lowercase(Locale.US)?.trimEnd('.') }.getOrNull().orEmpty()
        if (host in PLACEHOLDER_EXACT_HOSTS) return true
        return PLACEHOLDER_HOST_TOKENS.any { token -> host.contains(token) || lower.contains(token) }
    }

    /**
     * Validates an HTTPS provider URL and silently rejects blank, malformed, loopback,
     * or template/placeholder URLs so unconfigured endpoints never surface setup errors.
     */
    fun sanitizeConfiguredProviderUrlOrNull(raw: String?): String? {
        val safe = sanitizeHttpsUrlOrNull(raw) ?: return null
        if (isPlaceholderProviderUrl(safe)) return null
        return try {
            val host = URI(safe).host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
            if (host.isBlank()) return null
            safe.trimEnd('/')
        } catch (_: Exception) {
            null
        }
    }

    fun sanitizeYoutubeVideoIdOrNull(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val extracted = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> {
                Regex("""(?:youtu\.be/|youtube(?:-nocookie)?\.com/(?:watch\?v=|embed/|shorts/))([A-Za-z0-9_-]{6,20})""")
                    .find(trimmed)
                    ?.groupValues
                    ?.getOrNull(1)
                    .orEmpty()
            }
            else -> trimmed
        }
        return extracted.takeIf { YOUTUBE_ID_REGEX.matches(it) }
    }

    fun buildYoutubeNoCookieEmbedUrl(youtubeId: String): String? {
        val safeId = sanitizeYoutubeVideoIdOrNull(youtubeId) ?: return null
        return "https://www.youtube-nocookie.com/embed/$safeId?autoplay=1&playsinline=1&rel=0&modestbranding=1"
    }

    private val ALLOWED_TRAILER_WEBVIEW_DOMAINS: Set<String> = setOf(
        "youtube-nocookie.com",
        "youtube.com",
        "youtu.be",
        "googlevideo.com",
        "ytimg.com",
        "gstatic.com",
        "google.com",
    )

    fun isAllowedTrailerWebViewUrl(raw: String?): Boolean {
        val safe = sanitizeHttpsUrlOrNull(raw) ?: return false
        return try {
            val uri = URI(safe)
            if (!uri.userInfo.isNullOrEmpty()) return false
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
            val appOriginHost = com.example.BuildConfig.APPLICATION_ID.lowercase(Locale.US)
            host == appOriginHost || ALLOWED_TRAILER_WEBVIEW_DOMAINS.any { allowed ->
                host == allowed || host.endsWith(".$allowed")
            }
        } catch (_: Exception) {
            false
        }
    }
}

enum class FriendlyError(@StringRes val messageRes: Int) {
    NETWORK(R.string.error_network_friendly),
    TMDB_KEY_INVALID(R.string.error_tmdb_key_invalid),
    STREAM_UNVERIFIED(R.string.error_stream_unverified),
    DURATION_MISMATCH(R.string.error_stream_duration_mismatch),
    STREAM_NOT_HTTPS(R.string.error_stream_not_https),
    PLAYBACK_FAILED(R.string.error_stream_playback),
}

object DurationUtils {
    /**
     * Parses duration strings such as "5420.5", "01:30:12", "45:20", or "92 min" into seconds.
     */
    fun parseDurationSeconds(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()

        // Pure numeric seconds (e.g., Archive.org file length "5423.12")
        trimmed.toDoubleOrNull()?.let { seconds ->
            return if (seconds > 0.0) seconds.toLong() else null
        }

        // Colon-separated HH:MM:SS or MM:SS
        if (trimmed.contains(':')) {
            val parts = trimmed.split(':').mapNotNull { it.trim().toDoubleOrNull() }
            if (parts.size == 3) {
                val total = (parts[0] * 3600 + parts[1] * 60 + parts[2]).toLong()
                return if (total > 0L) total else null
            }
            if (parts.size == 2) {
                val total = (parts[0] * 60 + parts[1]).toLong()
                return if (total > 0L) total else null
            }
        }

        // Minutes notation like "96 min" or "96 minutes"
        val minMatch = Regex("""(\d+)\s*(min|mins|minutes)\b""", RegexOption.IGNORE_CASE)
            .find(trimmed)
        if (minMatch != null) {
            val mins = minMatch.groupValues[1].toLongOrNull() ?: return null
            return if (mins > 0L) mins * 60L else null
        }

        return null
    }

    /**
     * Verifies that an actual file duration roughly matches an expected runtime.
     * Prevents mistakenly playing short trailers, clips, or corrupted samples.
     */
    fun durationRoughlyMatches(expectedSeconds: Long?, actualSeconds: Long?): Boolean {
        if (expectedSeconds == null || expectedSeconds <= 0L) return true
        if (actualSeconds == null || actualSeconds <= 0L) return true
        val diff = abs(expectedSeconds - actualSeconds)
        val allowedDelta = maxOf((expectedSeconds * 0.35).toLong(), 120L)
        return diff <= allowedDelta
    }

    fun formatDurationMs(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatRuntimeMinutes(seconds: Long?): String? {
        if (seconds == null || seconds <= 0L) return null
        val totalMin = seconds / 60L
        if (totalMin <= 0L) return null
        val h = totalMin / 60L
        val m = totalMin % 60L
        return if (h > 0L) "${h}h ${m}m" else "${m}m"
    }
}
