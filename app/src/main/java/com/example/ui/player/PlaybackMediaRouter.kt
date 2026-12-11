package com.example.ui.player

import com.example.BuildConfig
import com.example.core.UrlSecurity
import java.util.Locale

enum class PlaybackMediaRoute {
    EXO_PLAYER,
    EMBED_WEBVIEW,
}

/**
 * Classifies resolved stream URLs & MIME types into either native Media3 ExoPlayer playback
 * (direct `.mp4`/`.m3u8`/`.mpd`/`.mkv`/`.webm` or video/HLS/DASH MIME types) or an HTML/iframe
 * WebView embed (e.g., official YouTube trailers or iframe embed players).
 */
object PlaybackMediaRouter {

    private val DIRECT_MEDIA_EXTENSIONS = listOf(
        ".mp4",
        ".m3u8",
        ".mpd",
        ".mkv",
        ".webm",
        ".ts",
        ".mov",
        ".m4v",
    )

    private val DIRECT_MEDIA_MIME_PREFIXES = listOf(
        "video/",
        "audio/",
    )

    private val DIRECT_MEDIA_EXACT_MIMES = setOf(
        "application/x-mpegurl",
        "application/vnd.apple.mpegurl",
        "application/dash+xml",
        "application/octet-stream",
    )

    fun route(streamUrl: String, mimeType: String? = null): PlaybackMediaRoute {
        val cleanUrl = streamUrl.trim()
        val lowerUrl = cleanUrl.lowercase(Locale.US)
        val pathOnly = lowerUrl.substringBefore('?').substringBefore('#')
        val lowerMime = mimeType?.trim()?.lowercase(Locale.US).orEmpty()

        // Explicit HTML/iframe embed hints always go to WebView
        if (lowerMime.startsWith("text/html") ||
            lowerUrl.contains("youtube.com/embed/") ||
            lowerUrl.contains("youtube-nocookie.com/embed/") ||
            pathOnly.endsWith(".html") ||
            pathOnly.endsWith(".htm") ||
            pathOnly.contains("/embed/")
        ) {
            return PlaybackMediaRoute.EMBED_WEBVIEW
        }

        // Direct media extensions or video/HLS/DASH MIME types go straight to Media3 ExoPlayer
        if (DIRECT_MEDIA_EXTENSIONS.any { pathOnly.endsWith(it) || lowerUrl.contains("$it?") } ||
            DIRECT_MEDIA_MIME_PREFIXES.any { lowerMime.startsWith(it) } ||
            lowerMime in DIRECT_MEDIA_EXACT_MIMES
        ) {
            return PlaybackMediaRoute.EXO_PLAYER
        }

        return PlaybackMediaRoute.EMBED_WEBVIEW
    }

    /**
     * Canonical base URL for WebView `loadDataWithBaseURL(...)` so YouTube IFrame embeds receive
     * a clean HTTPS Referer (`https://<applicationId>`) with `strict-origin-when-cross-origin`,
     * preventing YouTube Error 153 ("Video player configuration error").
     */
    fun embedOriginBaseUrl(): String = "https://${BuildConfig.APPLICATION_ID}"

    /**
     * Builds hardened full-bleed HTML for a YouTube no-cookie iframe trailer embed with
     * `origin=https://<applicationId>` and `referrerpolicy="strict-origin-when-cross-origin"`
     * to prevent YouTube Error 153.
     */
    fun buildYoutubeEmbedHtml(
        youtubeVideoId: String,
        originUrl: String = embedOriginBaseUrl(),
    ): String? {
        val safeId = UrlSecurity.sanitizeYoutubeVideoIdOrNull(youtubeVideoId) ?: return null
        val safeOrigin = UrlSecurity.sanitizeHttpsUrlOrNull(originUrl) ?: embedOriginBaseUrl()
        val encodedOrigin = java.net.URLEncoder.encode(safeOrigin, "UTF-8")
        val src = "https://www.youtube-nocookie.com/embed/$safeId?autoplay=1&playsinline=1&rel=0&modestbranding=1&enablejsapi=1&origin=$encodedOrigin"
        return buildIframeHtmlDocument(src)
    }

    /**
     * Builds hardened full-bleed HTML for an HTTPS iframe embed URL.
     */
    fun buildGenericEmbedHtml(embedUrl: String): String? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(embedUrl) ?: return null
        return buildIframeHtmlDocument(safeUrl)
    }

    private fun buildIframeHtmlDocument(safeHttpsSrc: String): String {
        val escapedSrc = safeHttpsSrc
            .replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        return """
            <!DOCTYPE html>
            <html>
              <head>
                <meta charset="utf-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <meta name="referrer" content="strict-origin-when-cross-origin" />
                <style>
                  html, body {
                    margin: 0;
                    padding: 0;
                    width: 100%;
                    height: 100%;
                    background-color: #000000;
                    overflow: hidden;
                  }
                  iframe {
                    position: fixed;
                    inset: 0;
                    width: 100%;
                    height: 100%;
                    border: 0;
                    background-color: #000000;
                  }
                </style>
              </head>
              <body>
                <iframe
                  src="$escapedSrc"
                  referrerpolicy="strict-origin-when-cross-origin"
                  allow="autoplay; encrypted-media; picture-in-picture; fullscreen"
                  allowfullscreen
                ></iframe>
              </body>
            </html>
        """.trimIndent()
    }
}
