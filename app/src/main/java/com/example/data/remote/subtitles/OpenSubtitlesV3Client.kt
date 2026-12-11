package com.example.data.remote.subtitles

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.ExternalSubtitleTrack
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

data class OpenSubtitlesTrackDto(
    val id: String? = null,
    val url: String? = null,
    val lang: String? = null,
    val label: String? = null,
)

data class OpenSubtitlesResponseDto(
    val subtitles: List<OpenSubtitlesTrackDto>? = null,
)

/**
 * Keyless Stremio OpenSubtitles v3 subtitle fallback client.
 * Queries:
 * - Movies:  GET https://opensubtitles-v3.strem.io/subtitles/movie/{imdbId}.json
 * - Series:  GET https://opensubtitles-v3.strem.io/subtitles/series/{imdbId}:{season}:{episode}.json
 *
 * Strictly enforces HTTPS-only subtitle URLs and degrades gracefully to emptyList() on any error.
 */
class OpenSubtitlesV3Client(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    private val responseAdapter = moshi.adapter(OpenSubtitlesResponseDto::class.java)

    suspend fun fetchSubtitles(
        isSeries: Boolean,
        imdbId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
    ): List<ExternalSubtitleTrack> = withContext(Dispatchers.IO) {
        val cleanImdb = imdbId.trim()
        if (!cleanImdb.startsWith("tt", ignoreCase = true) || cleanImdb.length < 4) {
            return@withContext emptyList()
        }
        val safeBase = UrlSecurity.sanitizeHttpsUrlOrNull(baseUrl)?.trimEnd('/')
            ?: return@withContext emptyList()

        val type = if (isSeries) "series" else "movie"
        val rawResourceId = if (isSeries) {
            val s = (seasonNumber ?: 1).coerceAtLeast(1)
            val e = (episodeNumber ?: 1).coerceAtLeast(1)
            "$cleanImdb:$s:$e"
        } else {
            cleanImdb
        }
        val encodedId = URLEncoder.encode(rawResourceId, "UTF-8").replace("%3A", ":")
        val requestUrl = "$safeBase/subtitles/$type/$encodedId.json"
        val safeRequestUrl = UrlSecurity.sanitizeHttpsUrlOrNull(requestUrl)
            ?: return@withContext emptyList()

        val request = Request.Builder()
            .url(safeRequestUrl)
            .header("Accept", "application/json")
            .get()
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("OpenSubtitlesV3", "HTTP ${response.code} for $safeRequestUrl")
                    return@use emptyList()
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return@use emptyList()
                parseResponse(body)
            }
        } catch (e: Exception) {
            AppLogger.w("OpenSubtitlesV3", "Fallback subtitle fetch failed for $cleanImdb", e)
            emptyList()
        }
    }

    internal fun parseResponse(jsonBody: String): List<ExternalSubtitleTrack> {
        val dto = runCatching { responseAdapter.fromJson(jsonBody) }.getOrNull() ?: return emptyList()
        return parseSubtitleDtos(dto.subtitles.orEmpty())
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://opensubtitles-v3.strem.io"

        private data class LanguageMapping(
            val iso1: String,
            val displayName: String,
        )

        private val LANGUAGE_MAP = mapOf(
            "en" to LanguageMapping("en", "English"),
            "eng" to LanguageMapping("en", "English"),
            "hi" to LanguageMapping("hi", "Hindi"),
            "hin" to LanguageMapping("hi", "Hindi"),
            "ta" to LanguageMapping("ta", "Tamil"),
            "tam" to LanguageMapping("ta", "Tamil"),
            "te" to LanguageMapping("te", "Telugu"),
            "tel" to LanguageMapping("te", "Telugu"),
            "ml" to LanguageMapping("ml", "Malayalam"),
            "mal" to LanguageMapping("ml", "Malayalam"),
            "kn" to LanguageMapping("kn", "Kannada"),
            "kan" to LanguageMapping("kn", "Kannada"),
            "mr" to LanguageMapping("mr", "Marathi"),
            "mar" to LanguageMapping("mr", "Marathi"),
            "bn" to LanguageMapping("bn", "Bengali"),
            "ben" to LanguageMapping("bn", "Bengali"),
            "ja" to LanguageMapping("ja", "Japanese"),
            "jpn" to LanguageMapping("ja", "Japanese"),
            "ko" to LanguageMapping("ko", "Korean"),
            "kor" to LanguageMapping("ko", "Korean"),
            "es" to LanguageMapping("es", "Spanish"),
            "spa" to LanguageMapping("es", "Spanish"),
            "fr" to LanguageMapping("fr", "French"),
            "fre" to LanguageMapping("fr", "French"),
            "fra" to LanguageMapping("fr", "French"),
            "de" to LanguageMapping("de", "German"),
            "ger" to LanguageMapping("de", "German"),
            "deu" to LanguageMapping("de", "German"),
            "it" to LanguageMapping("it", "Italian"),
            "ita" to LanguageMapping("it", "Italian"),
            "pt" to LanguageMapping("pt", "Portuguese"),
            "por" to LanguageMapping("pt", "Portuguese"),
            "pob" to LanguageMapping("pt", "Portuguese (BR)"),
            "ar" to LanguageMapping("ar", "Arabic"),
            "ara" to LanguageMapping("ar", "Arabic"),
            "ru" to LanguageMapping("ru", "Russian"),
            "rus" to LanguageMapping("ru", "Russian"),
            "zh" to LanguageMapping("zh", "Chinese"),
            "zho" to LanguageMapping("zh", "Chinese"),
            "chi" to LanguageMapping("zh", "Chinese"),
            "tr" to LanguageMapping("tr", "Turkish"),
            "tur" to LanguageMapping("tr", "Turkish"),
            "id" to LanguageMapping("id", "Indonesian"),
            "ind" to LanguageMapping("id", "Indonesian"),
            "vi" to LanguageMapping("vi", "Vietnamese"),
            "vie" to LanguageMapping("vi", "Vietnamese"),
            "th" to LanguageMapping("th", "Thai"),
            "tha" to LanguageMapping("th", "Thai"),
        )

        fun normalizeLanguageCode(rawLang: String?): String? {
            val clean = rawLang?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val base = clean.substringBefore('-').substringBefore('_')
            return LANGUAGE_MAP[clean]?.iso1 ?: LANGUAGE_MAP[base]?.iso1 ?: base
        }

        fun formatLanguageLabel(rawLang: String?, rawLabel: String? = null, duplicateIndex: Int = 1): String {
            val cleanLabel = rawLabel?.trim()?.takeIf { it.isNotEmpty() }
            val cleanLang = rawLang?.trim()?.lowercase().orEmpty()
            val baseLang = cleanLang.substringBefore('-').substringBefore('_')
            val baseName = cleanLabel
                ?: LANGUAGE_MAP[cleanLang]?.displayName
                ?: LANGUAGE_MAP[baseLang]?.displayName
                ?: rawLang?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
                ?: "Subtitles"
            return if (duplicateIndex > 1) "$baseName ($duplicateIndex)" else baseName
        }

        fun detectSubtitleMimeType(url: String): String {
            val lower = url.lowercase()
            return if (lower.contains(".vtt")) "text/vtt" else "application/x-subrip"
        }

        fun parseSubtitleDtos(
            dtos: List<OpenSubtitlesTrackDto>,
            maxPerLanguage: Int = 3,
        ): List<ExternalSubtitleTrack> {
            val countByLang = mutableMapOf<String, Int>()
            return dtos.mapNotNull { item ->
                val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(item.url) ?: return@mapNotNull null
                val iso = normalizeLanguageCode(item.lang) ?: "und"
                val count = (countByLang[iso] ?: 0) + 1
                if (count > maxPerLanguage) return@mapNotNull null
                countByLang[iso] = count
                ExternalSubtitleTrack(
                    label = formatLanguageLabel(item.lang, item.label, duplicateIndex = count),
                    url = safeUrl,
                    mimeType = detectSubtitleMimeType(safeUrl),
                    language = iso.takeIf { it != "und" },
                )
            }.distinctBy { it.url }
        }
    }
}
