package com.example.ui.clips

import com.example.core.UrlSecurity
import com.example.domain.model.MediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class ClipReviewItem(
    val id: String,
    val author: String,
    val rating: Int,
    val comment: String,
    val timestampLabel: String,
)

data class ShortClipItem(
    val id: String,
    val title: String,
    val caption: String,
    val videoUrl: String,
    val thumbnailUrl: String?,
    val category: String,
    val tags: String,
    val durationSec: Long,
    val likeCount: Int,
    val linkedSource: MediaSource? = null,
    val linkedExactId: String? = null,
    val linkedAnimeTitle: String? = null,
)

/**
 * Fetches real, direct HTTPS video clips & trailers from keyless public media endpoints:
 * - AnimeThemes (openings/endings in direct WebM/MP4)
 * - PeerTube SFW SepiaSearch (trailers & indie cinema shorts)
 * Validates every URL strictly via UrlSecurity before exposing to ExoPlayer.
 */
class ClipsRepository(
    private val httpClient: OkHttpClient,
) {
    suspend fun fetchClips(): List<ShortClipItem> = withContext(Dispatchers.IO) {
        coroutineScope {
            val animeDeferred = async { runCatching { fetchAnimeThemesClips() }.getOrDefault(emptyList()) }
            val trailersDeferred = async { runCatching { fetchPeerTubeTrailers() }.getOrDefault(emptyList()) }

            val animeClips = animeDeferred.await()
            val trailerClips = trailersDeferred.await()
            val merged = interleave(animeClips, trailerClips)
                .distinctBy { it.videoUrl }
            merged
        }
    }

    internal fun parseAnimeThemesJson(body: String): List<ShortClipItem> {
        val root = JSONObject(body)
        val videos = root.optJSONArray("videos") ?: return emptyList()
        val result = mutableListOf<ShortClipItem>()
        for (i in 0 until videos.length()) {
            val obj = videos.optJSONObject(i) ?: continue
            val rawLink = obj.optString("link").trim()
            val safeVideo = UrlSecurity.sanitizeHttpsUrlOrNull(rawLink) ?: continue
            val filename = obj.optString("filename", "Anime Clip")
            val entries = obj.optJSONArray("animethemeentries")
            val firstEntry = entries?.optJSONObject(0)
            val theme = firstEntry?.optJSONObject("animetheme")
            val anime = theme?.optJSONObject("anime")
            val animeName = anime?.optString("name")?.takeIf { it.isNotBlank() }
                ?: filename.substringBefore("-").replace(Regex("([a-z])([A-Z])"), "$1 $2")
            val slug = theme?.optString("slug").orEmpty().ifBlank { "OP" }
            val year = anime?.optInt("year", 0)?.takeIf { it > 1950 }
            val synopsis = anime?.optString("synopsis")
                ?.replace(Regex("<[^>]*>"), " ")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                .orEmpty()
                .ifBlank { "Featured opening preview for $animeName ($slug)." }

            result += ShortClipItem(
                id = "at_${obj.optInt("id", i)}",
                title = animeName,
                caption = buildString {
                    append(slug)
                    if (year != null) append(" • $year")
                    append(" — ")
                    append(synopsis)
                },
                videoUrl = safeVideo,
                thumbnailUrl = null,
                category = "Anime",
                tags = "anime animation $animeName",
                durationSec = 90L,
                likeCount = 1_200 + (i * 317),
                linkedSource = MediaSource.ANIME,
                linkedAnimeTitle = animeName,
            )
        }
        return result
    }

    internal fun parsePeerTubeJson(body: String): List<ShortClipItem> {
        val root = JSONObject(body)
        val data = root.optJSONArray("data") ?: return emptyList()
        val result = mutableListOf<ShortClipItem>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            if (obj.optBoolean("nsfw", false)) continue
            val name = obj.optString("name").trim()
            if (name.isBlank()) continue
            val duration = obj.optLong("duration", 0L)
            if (duration !in 15L..240L) continue

            val files = obj.optJSONArray("files")
            val streamPlaylists = obj.optJSONArray("streamingPlaylists")
            var chosenUrl: String? = null
            if (streamPlaylists != null && streamPlaylists.length() > 0) {
                chosenUrl = UrlSecurity.sanitizeHttpsUrlOrNull(
                    streamPlaylists.optJSONObject(0)?.optString("playlistUrl"),
                )
            }
            if (chosenUrl == null && files != null) {
                for (f in 0 until files.length()) {
                    val fUrl = UrlSecurity.sanitizeHttpsUrlOrNull(
                        files.optJSONObject(f)?.optString("fileUrl"),
                    )
                    if (fUrl != null) {
                        chosenUrl = fUrl
                        break
                    }
                }
            }
            if (chosenUrl == null) continue

            val thumb = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("thumbnailUrl"))
            val desc = obj.optString("description")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { "Watch the official preview clip for $name." }

            result += ShortClipItem(
                id = "pt_${obj.optString("uuid", i.toString())}",
                title = name,
                caption = desc,
                videoUrl = chosenUrl,
                thumbnailUrl = thumb,
                category = "Trailers",
                tags = "trailer cinema drama action $name",
                durationSec = duration,
                likeCount = (obj.optInt("likes", 0).coerceAtLeast(85) + (i * 41)),
            )
        }
        return result
    }

    private fun fetchAnimeThemesClips(): List<ShortClipItem> {
        val req = Request.Builder()
            .url(ANIMETHEMES_URL)
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return parseAnimeThemesJson(body)
        }
    }

    private fun fetchPeerTubeTrailers(): List<ShortClipItem> {
        val req = Request.Builder()
            .url(SEPIASEARCH_TRAILERS_URL)
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return parsePeerTubeJson(body)
        }
    }

    private fun <T> interleave(a: List<T>, b: List<T>): List<T> {
        val out = mutableListOf<T>()
        val max = maxOf(a.size, b.size)
        for (i in 0 until max) {
            if (i < a.size) out += a[i]
            if (i < b.size) out += b[i]
        }
        return out
    }

    companion object {
        private const val ANIMETHEMES_URL =
            "https://api.animethemes.moe/video?page%5Bsize%5D=12&include=animethemeentries.animetheme.anime"
        private const val SEPIASEARCH_TRAILERS_URL =
            "https://sepiasearch.org/api/v1/search/videos?search=official+movie+trailer&count=8&nsfw=false&hasHLSFiles=true"
    }
}
