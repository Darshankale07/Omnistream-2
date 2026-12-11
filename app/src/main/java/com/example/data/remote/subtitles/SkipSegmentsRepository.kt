package com.example.data.remote.subtitles

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale

enum class SkipSegmentType(val label: String) {
    INTRO("Intro"),
    RECAP("Recap"),
    OUTRO("Outro"),
}

data class SkipSegment(
    val type: SkipSegmentType,
    val startMs: Long,
    val endMs: Long,
    val provider: String,
) {
    val id: String
        get() = "${type.name}_${startMs}_${endMs}"

    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(0L)
}

data class AniSkipIntervalDto(
    val startTime: Double? = null,
    val endTime: Double? = null,
)

data class AniSkipResultItemDto(
    val interval: AniSkipIntervalDto? = null,
    val skipType: String? = null,
    val skipId: String? = null,
)

data class AniSkipResponseDto(
    val found: Boolean? = null,
    val results: List<AniSkipResultItemDto>? = null,
)

data class IntroDbSegmentDto(
    val start_sec: Double? = null,
    val end_sec: Double? = null,
    val start_ms: Long? = null,
    val end_ms: Long? = null,
    val type: String? = null,
)

/**
 * Resolves intro, recap, and outro skip timestamps from:
 * - **AniSkip v2** (`https://api.aniskip.com/v2/skip-times/{malId}/{episode}`) for Anime
 * - **IntroDB** (`https://api.introdb.app/segments?imdb_id={imdbId}&season={season}&episode={episode}`
 *   with `/intro` fallback) for TV Series
 */
class SkipSegmentsRepository(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val aniSkipBaseUrl: String = DEFAULT_ANISKIP_BASE_URL,
    private val introDbBaseUrl: String = DEFAULT_INTRODB_BASE_URL,
) {
    private val aniSkipAdapter = moshi.adapter(AniSkipResponseDto::class.java)
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
    )

    suspend fun getAnimeSkipSegments(
        malId: Int,
        episodeNumber: Int,
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        if (malId <= 0 || episodeNumber <= 0) return@withContext emptyList()
        val url = "${aniSkipBaseUrl.trimEnd('/')}/v2/skip-times/$malId/$episodeNumber" +
            "?types=op&types=ed&types=recap&types=mixed-op&types=mixed-ed&episodeLength=0"
        val body = executeJsonGet(url) ?: return@withContext emptyList()
        parseAniSkipJson(body)
    }

    suspend fun getSeriesSkipSegments(
        imdbId: String,
        seasonNumber: Int,
        episodeNumber: Int,
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        val cleanImdb = imdbId.trim()
        if (!cleanImdb.startsWith("tt", ignoreCase = true) || seasonNumber <= 0 || episodeNumber <= 0) {
            return@withContext emptyList()
        }
        val encodedImdb = URLEncoder.encode(cleanImdb, "UTF-8")
        val base = introDbBaseUrl.trimEnd('/')
        val segmentsBody = executeJsonGet(
            "$base/segments?imdb_id=$encodedImdb&season=$seasonNumber&episode=$episodeNumber",
        )
        if (!segmentsBody.isNullOrBlank()) {
            val parsed = parseIntroDbJson(segmentsBody)
            if (parsed.isNotEmpty()) return@withContext parsed
        }

        val introBody = executeJsonGet(
            "$base/intro?imdb_id=$encodedImdb&season=$seasonNumber&episode=$episodeNumber",
        ) ?: return@withContext emptyList()
        parseIntroDbJson(introBody)
    }

    internal fun parseAniSkipJson(body: String): List<SkipSegment> {
        val dto = runCatching { aniSkipAdapter.fromJson(body) }.getOrNull() ?: return emptyList()
        if (dto.found == false) return emptyList()
        return dto.results.orEmpty().mapNotNull { entry ->
            val startSec = entry.interval?.startTime ?: return@mapNotNull null
            val endSec = entry.interval.endTime ?: return@mapNotNull null
            val startMs = (startSec * 1_000.0).toLong().coerceAtLeast(0L)
            val endMs = (endSec * 1_000.0).toLong()
            if (endMs <= startMs + 1_000L) return@mapNotNull null
            val type = when (entry.skipType?.trim()?.lowercase(Locale.US)) {
                "op", "mixed-op" -> SkipSegmentType.INTRO
                "ed", "mixed-ed" -> SkipSegmentType.OUTRO
                "recap" -> SkipSegmentType.RECAP
                else -> return@mapNotNull null
            }
            SkipSegment(
                type = type,
                startMs = startMs,
                endMs = endMs,
                provider = "AniSkip",
            )
        }.sortedBy { it.startMs }
    }

    internal fun parseIntroDbJson(body: String): List<SkipSegment> {
        val root = runCatching { mapAdapter.fromJson(body) }.getOrNull() ?: return emptyList()
        val segments = mutableListOf<SkipSegment>()

        fun extractSegment(obj: Map<*, *>, defaultType: SkipSegmentType): SkipSegment? {
            val startMs = (obj["start_ms"] as? Number)?.toLong()
                ?: ((obj["start_sec"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                ?: ((obj["start"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                ?: return null
            val endMs = (obj["end_ms"] as? Number)?.toLong()
                ?: ((obj["end_sec"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                ?: ((obj["end"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                ?: return null
            if (endMs <= startMs + 1_000L) return null
            val typeRaw = (obj["type"] as? String)?.trim()?.lowercase(Locale.US)
            val type = when (typeRaw) {
                "intro", "op" -> SkipSegmentType.INTRO
                "recap" -> SkipSegmentType.RECAP
                "outro", "ed", "credits" -> SkipSegmentType.OUTRO
                else -> defaultType
            }
            return SkipSegment(
                type = type,
                startMs = startMs.coerceAtLeast(0L),
                endMs = endMs,
                provider = "IntroDB",
            )
        }

        // Format A: { "intro": {...}, "recap": {...}, "outro": {...} }
        (root["intro"] as? Map<*, *>)?.let { extractSegment(it, SkipSegmentType.INTRO) }?.let { segments += it }
        (root["recap"] as? Map<*, *>)?.let { extractSegment(it, SkipSegmentType.RECAP) }?.let { segments += it }
        (root["outro"] as? Map<*, *>)?.let { extractSegment(it, SkipSegmentType.OUTRO) }?.let { segments += it }

        // Format B: { "segments": [ ... ] }
        (root["segments"] as? List<*>)?.forEach { entry ->
            (entry as? Map<*, *>)?.let { extractSegment(it, SkipSegmentType.INTRO) }?.let { segments += it }
        }

        // Format C: flat single intro object { "start_sec": 45.0, "end_sec": 135.0 }
        if (segments.isEmpty()) {
            extractSegment(root, SkipSegmentType.INTRO)?.let { segments += it }
        }

        return segments
            .distinctBy { it.id }
            .sortedBy { it.startMs }
    }

    private fun executeJsonGet(rawUrl: String): String? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return null
        val request = Request.Builder()
            .url(safeUrl)
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        }.onFailure { err ->
            AppLogger.w("SkipSegmentsRepository", "Skip lookup skipped for $safeUrl", err)
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_ANISKIP_BASE_URL = "https://api.aniskip.com"
        const val DEFAULT_INTRODB_BASE_URL = "https://api.introdb.app"
    }
}
