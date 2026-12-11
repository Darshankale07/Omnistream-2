package com.example.data.remote.subtitles

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.api.ArchiveApi
import com.example.domain.model.ExternalSubtitleTrack
import com.example.ui.player.ParsedSubtitleCue
import com.example.ui.player.SrtVttCueParser
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.Locale

data class OpenSubtitlesV1SearchResponseDto(
    val data: List<OpenSubtitlesV1ItemDto>? = null,
)

data class OpenSubtitlesV1ItemDto(
    val id: String? = null,
    val attributes: OpenSubtitlesV1AttributesDto? = null,
)

data class OpenSubtitlesV1AttributesDto(
    val language: String? = null,
    val release: String? = null,
    @Json(name = "download_count") val downloadCount: Int? = null,
    val files: List<OpenSubtitlesV1FileDto>? = null,
)

data class OpenSubtitlesV1FileDto(
    @Json(name = "file_id") val fileId: Long? = null,
    @Json(name = "file_name") val fileName: String? = null,
)

data class OpenSubtitlesV1DownloadResponseDto(
    val link: String? = null,
)

/**
 * Live online subtitle search & zero-restart cue fetcher.
 *
 * Resolution order:
 * 1. OpenSubtitles REST v1 (`https://api.opensubtitles.com/api/v1/subtitles`) when user has
 *    configured an optional OpenSubtitles API key in encrypted settings.
 * 2. Keyless Stremio OpenSubtitles v3 (`https://opensubtitles-v3.strem.io/subtitles/...`).
 * 3. Archive.org `/metadata/{id}` `.srt` / `.vtt` tracks when playing an Archive.org item.
 */
class OnlineSubtitleSearchRepository(
    private val httpClient: OkHttpClient,
    private val openSubtitlesV3Client: OpenSubtitlesV3Client,
    private val archiveApi: ArchiveApi? = null,
    private val openSubtitlesApiKeyProvider: suspend () -> String? = { null },
    moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build(),
    private val openSubtitlesV1BaseUrl: String = OPENSUBTITLES_V1_BASE_URL,
) {
    private val v1SearchAdapter = moshi.adapter(OpenSubtitlesV1SearchResponseDto::class.java)
    private val v1DownloadAdapter = moshi.adapter(OpenSubtitlesV1DownloadResponseDto::class.java)

    suspend fun searchSubtitles(
        query: String,
        imdbId: String? = null,
        isSeries: Boolean = false,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        languageCode: String? = null,
        archiveItemId: String? = null,
    ): List<ExternalSubtitleTrack> = withContext(Dispatchers.IO) {
        val combined = mutableListOf<ExternalSubtitleTrack>()
        val cleanQuery = query.trim()
        val cleanLang = languageCode?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() && it != "all" }

        // 1) OpenSubtitles REST v1 when API key is configured
        val apiKey = runCatching { openSubtitlesApiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() } }
            .getOrNull()
        if (apiKey != null && (cleanQuery.isNotEmpty() || !imdbId.isNullOrBlank())) {
            combined.addAll(
                searchOpenSubtitlesV1(
                    apiKey = apiKey,
                    query = cleanQuery,
                    imdbId = imdbId,
                    isSeries = isSeries,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    languageCode = cleanLang,
                ),
            )
        }

        // 2) Keyless Stremio OpenSubtitles v3 fallback
        if (!imdbId.isNullOrBlank()) {
            val v3Tracks = runCatching {
                openSubtitlesV3Client.fetchSubtitles(
                    isSeries = isSeries,
                    imdbId = imdbId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                )
            }.getOrDefault(emptyList())
            combined.addAll(v3Tracks)
        }

        // 3) Archive.org direct .srt/.vtt tracks
        if (!archiveItemId.isNullOrBlank() && archiveApi != null) {
            combined.addAll(fetchArchiveSubtitles(archiveItemId))
        }

        val deduped = combined.distinctBy { it.url }
        val filtered = if (cleanLang != null) {
            val langMatches = deduped.filter { track ->
                track.language.equals(cleanLang, ignoreCase = true) ||
                    track.label.contains(cleanLang, ignoreCase = true)
            }
            if (langMatches.isNotEmpty()) langMatches else deduped
        } else {
            deduped
        }

        if (cleanQuery.isNotEmpty() && filtered.size > 12) {
            val tokens = cleanQuery.lowercase(Locale.US).split(Regex("\\s+")).filter { it.length >= 2 }
            filtered.sortedByDescending { track ->
                val hay = "${track.label} ${track.language.orEmpty()}".lowercase(Locale.US)
                tokens.count { hay.contains(it) }
            }.take(24)
        } else {
            filtered.take(24)
        }
    }

    /**
     * Downloads a validated HTTPS subtitle file (or OpenSubtitles v1 `osv1://file/{fileId}` marker)
     * and parses it into sorted [ParsedSubtitleCue] items for zero-restart live cue binding.
     */
    suspend fun fetchAndParseCues(
        track: ExternalSubtitleTrack,
        headers: Map<String, String> = emptyMap(),
    ): List<ParsedSubtitleCue> = withContext(Dispatchers.IO) {
        val resolvedUrl = if (track.url.startsWith(OSV1_FILE_SCHEME)) {
            val fileId = track.url.removePrefix(OSV1_FILE_SCHEME).toLongOrNull() ?: return@withContext emptyList()
            val apiKey = runCatching { openSubtitlesApiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() } }
                .getOrNull() ?: return@withContext emptyList()
            resolveOpenSubtitlesV1DownloadLink(apiKey, fileId) ?: return@withContext emptyList()
        } else {
            UrlSecurity.sanitizeHttpsUrlOrNull(track.url) ?: return@withContext emptyList()
        }

        val reqBuilder = Request.Builder()
            .url(resolvedUrl)
            .header("Accept", "text/vtt, text/plain, application/x-subrip, */*")
            .get()
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() && !k.equals("Api-Key", ignoreCase = true)) {
                reqBuilder.header(k, v)
            }
        }

        return@withContext try {
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                val raw = response.body?.string().orEmpty()
                if (raw.isBlank() || raw.length > MAX_SUBTITLE_CHARS) return@use emptyList()
                SrtVttCueParser.parse(raw)
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed downloading subtitle cues", e)
            emptyList()
        }
    }

    internal suspend fun searchOpenSubtitlesV1(
        apiKey: String,
        query: String,
        imdbId: String?,
        isSeries: Boolean,
        seasonNumber: Int?,
        episodeNumber: Int?,
        languageCode: String?,
    ): List<ExternalSubtitleTrack> {
        val safeBase = UrlSecurity.sanitizeHttpsUrlOrNull(openSubtitlesV1BaseUrl)?.trimEnd('/')
            ?: return emptyList()
        val params = mutableListOf<String>()
        if (query.isNotBlank()) {
            params.add("query=${URLEncoder.encode(query, "UTF-8")}")
        }
        val cleanImdb = imdbId?.trim()?.removePrefix("tt")?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
        if (cleanImdb != null) {
            params.add("imdb_id=$cleanImdb")
        }
        if (isSeries) {
            seasonNumber?.takeIf { it > 0 }?.let { params.add("season_number=$it") }
            episodeNumber?.takeIf { it > 0 }?.let { params.add("episode_number=$it") }
        }
        if (!languageCode.isNullOrBlank()) {
            params.add("languages=${URLEncoder.encode(languageCode, "UTF-8")}")
        }
        if (params.isEmpty()) return emptyList()

        val url = "$safeBase/subtitles?${params.joinToString("&")}"
        val req = Request.Builder()
            .url(url)
            .header("Api-Key", apiKey)
            .header("User-Agent", "OmniStream v1.0")
            .header("Accept", "application/json")
            .get()
            .build()

        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w(TAG, "OpenSubtitles v1 search HTTP ${resp.code}")
                    return@use emptyList()
                }
                val body = resp.body?.string().orEmpty()
                parseOpenSubtitlesV1Response(body)
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "OpenSubtitles v1 search failed", e)
            emptyList()
        }
    }

    internal fun parseOpenSubtitlesV1Response(jsonBody: String): List<ExternalSubtitleTrack> {
        val dto = runCatching { v1SearchAdapter.fromJson(jsonBody) }.getOrNull() ?: return emptyList()
        val counts = mutableMapOf<String, Int>()
        return dto.data.orEmpty()
            .sortedByDescending { it.attributes?.downloadCount ?: 0 }
            .mapNotNull { item ->
                val attrs = item.attributes ?: return@mapNotNull null
                val file = attrs.files.orEmpty().firstOrNull { (it.fileId ?: 0L) > 0L } ?: return@mapNotNull null
                val fileId = file.fileId ?: return@mapNotNull null
                val iso = OpenSubtitlesV3Client.normalizeLanguageCode(attrs.language) ?: "und"
                val count = (counts[iso] ?: 0) + 1
                if (count > 4) return@mapNotNull null
                counts[iso] = count
                val baseLabel = OpenSubtitlesV3Client.formatLanguageLabel(attrs.language, null, count)
                val suffix = attrs.release?.trim()?.take(24)?.takeIf { it.isNotEmpty() }
                val label = if (suffix != null) "$baseLabel • $suffix" else "$baseLabel (OS v1)"
                ExternalSubtitleTrack(
                    label = label,
                    url = "$OSV1_FILE_SCHEME$fileId",
                    mimeType = OpenSubtitlesV3Client.detectSubtitleMimeType(file.fileName.orEmpty()),
                    language = iso.takeIf { it != "und" },
                )
            }
    }

    private fun resolveOpenSubtitlesV1DownloadLink(apiKey: String, fileId: Long): String? {
        val safeBase = UrlSecurity.sanitizeHttpsUrlOrNull(openSubtitlesV1BaseUrl)?.trimEnd('/')
            ?: return null
        val payload = "{\"file_id\":$fileId}".toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("$safeBase/download")
            .header("Api-Key", apiKey)
            .header("User-Agent", "OmniStream v1.0")
            .header("Accept", "application/json")
            .post(payload)
            .build()

        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val dto = v1DownloadAdapter.fromJson(body)
                UrlSecurity.sanitizeHttpsUrlOrNull(dto?.link)
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "OpenSubtitles v1 download link resolution failed", e)
            null
        }
    }

    private suspend fun fetchArchiveSubtitles(identifier: String): List<ExternalSubtitleTrack> {
        val api = archiveApi ?: return emptyList()
        return runCatching {
            val meta = api.getMetadata(identifier)
            val encodedId = URLEncoder.encode(identifier, "UTF-8")
            meta.files.mapNotNull { file ->
                val name = file.name?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val lower = name.lowercase(Locale.US)
                if (!lower.endsWith(".srt") && !lower.endsWith(".vtt")) return@mapNotNull null
                val encodedFile = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
                val url = UrlSecurity.sanitizeHttpsUrlOrNull("https://archive.org/download/$encodedId/$encodedFile")
                    ?: return@mapNotNull null
                val mime = if (lower.endsWith(".vtt")) "text/vtt" else "application/x-subrip"
                ExternalSubtitleTrack(
                    label = name.substringBeforeLast('.').take(36),
                    url = url,
                    mimeType = mime,
                    language = "en",
                )
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val TAG = "OnlineSubtitleSearch"
        const val OPENSUBTITLES_V1_BASE_URL = "https://api.opensubtitles.com/api/v1"
        const val OSV1_FILE_SCHEME = "osv1://file/"
        private const val MAX_SUBTITLE_CHARS = 2_000_000
    }
}
