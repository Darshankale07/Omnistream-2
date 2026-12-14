package com.example.data.remote.subtitles

import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.local.dao.NetworkResponseCacheDao
import com.example.data.local.entity.NetworkResponseCacheEntity
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
    @Json(name = "startTime") val startTime: Double? = null,
    @Json(name = "endTime") val endTime: Double? = null,
)

data class AniSkipResultItemDto(
    @Json(name = "interval") val interval: AniSkipIntervalDto? = null,
    @Json(name = "skipType") val skipType: String? = null,
    @Json(name = "skipId") val skipId: String? = null,
    @Json(name = "episodeLength") val episodeLength: Double? = null,
)

data class AniSkipResponseDto(
    @Json(name = "found") val found: Boolean? = null,
    @Json(name = "results") val results: List<AniSkipResultItemDto>? = null,
)

data class IntroDbSegmentDto(
    @Json(name = "start_sec") val start_sec: Double? = null,
    @Json(name = "end_sec") val end_sec: Double? = null,
    @Json(name = "start_ms") val start_ms: Long? = null,
    @Json(name = "end_ms") val end_ms: Long? = null,
    @Json(name = "start") val start: Double? = null,
    @Json(name = "end") val end: Double? = null,
    @Json(name = "type") val type: String? = null,
)

data class IntroDbSegmentsResponseDto(
    @Json(name = "intro") val intro: IntroDbSegmentDto? = null,
    @Json(name = "recap") val recap: IntroDbSegmentDto? = null,
    @Json(name = "outro") val outro: IntroDbSegmentDto? = null,
    @Json(name = "segments") val segments: List<IntroDbSegmentDto>? = null,
    @Json(name = "start_sec") val start_sec: Double? = null,
    @Json(name = "end_sec") val end_sec: Double? = null,
    @Json(name = "start_ms") val start_ms: Long? = null,
    @Json(name = "end_ms") val end_ms: Long? = null,
)

data class CachedSkipSegmentDto(
    val type: String,
    val startMs: Long,
    val endMs: Long,
    val provider: String,
)

/**
 * Resolves crowdsourced intro, recap, and outro skip timestamps via OmniStream's DoH-enabled
 * `OkHttpClient` with two-tier caching (in-memory + Room `NetworkResponseCacheDao`):
 * - **AniSkip v2** (`https://api.aniskip.com/v2/skip-times/{malId}/{episode}?types=op&types=ed&types=recap&episodeLength={durationSec}`) for Anime
 * - **IntroDB** (`https://api.introdb.app/segments?imdb_id={imdbId}&season={season}&episode={episode}` and movie `imdb_id` lookup) for TV Series & Movies
 */
class SkipSegmentsRepository(
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val responseCacheDao: NetworkResponseCacheDao? = null,
    private val animeIdMapUrlProvider: (suspend () -> String?)? = null,
    private val aniSkipBaseUrl: String = DEFAULT_ANISKIP_BASE_URL,
    private val introDbBaseUrl: String = DEFAULT_INTRODB_BASE_URL,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val aniSkipAdapter = moshi.adapter(AniSkipResponseDto::class.java)
    private val introDbAdapter = moshi.adapter(IntroDbSegmentsResponseDto::class.java)
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
    )
    private val cachedListAdapter = moshi.adapter<List<CachedSkipSegmentDto>>(
        Types.newParameterizedType(List::class.java, CachedSkipSegmentDto::class.java),
    )

    private data class MemoryCacheEntry(
        val segments: List<SkipSegment>,
        val expiresAtMs: Long,
    )

    private val memoryCache = ConcurrentHashMap<String, MemoryCacheEntry>()

    suspend fun resolveMalIdForAnime(
        anilistId: Int,
        knownMalId: Int? = null,
    ): Int? {
        if (knownMalId != null && knownMalId > 0) return knownMalId
        if (anilistId <= 0) return null
        AnimeIdMappingRepository.resolveBundledMalIdForAnilist(anilistId)?.let { return it }
        val remoteUrl = runCatching { animeIdMapUrlProvider?.invoke() }.getOrNull()
        return AnimeIdMappingRepository.resolveMalIdForAnilist(
            anilistId = anilistId,
            httpClient = httpClient,
            remoteMapUrl = remoteUrl,
        )
    }

    suspend fun getAnimeSkipSegments(
        malId: Int,
        episodeNumber: Int,
        episodeLengthSec: Long = 0L,
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        if (malId <= 0 || episodeNumber <= 0) return@withContext emptyList()
        val safeLength = episodeLengthSec.coerceAtLeast(0L)
        val cacheKey = "skip:aniskip:$malId:$episodeNumber"
        readFromCaches(cacheKey)?.let { cached ->
            if (cached.isNotEmpty() || safeLength == 0L) {
                return@withContext cached
            }
        }

        val url = "${aniSkipBaseUrl.trimEnd('/')}/v2/skip-times/$malId/$episodeNumber" +
            "?types=op&types=ed&types=recap&episodeLength=$safeLength"
        val body = executeJsonGet(url)
        val parsed = if (body != null) parseAniSkipJson(body) else emptyList()
        if (parsed.isNotEmpty() || body != null) {
            writeToCaches(
                cacheKey = cacheKey,
                segments = parsed,
                ttlMs = if (parsed.isNotEmpty()) HIT_CACHE_TTL_MS else MISS_CACHE_TTL_MS,
            )
        }
        parsed
    }

    suspend fun getSeriesSkipSegments(
        imdbId: String,
        seasonNumber: Int,
        episodeNumber: Int,
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        val cleanImdb = imdbId.trim().lowercase(Locale.US)
        if (!cleanImdb.startsWith("tt") || seasonNumber <= 0 || episodeNumber <= 0) {
            return@withContext emptyList()
        }
        val cacheKey = "skip:introdb:tv:$cleanImdb:s$seasonNumber:e$episodeNumber"
        readFromCaches(cacheKey)?.let { return@withContext it }

        val encodedImdb = URLEncoder.encode(cleanImdb, "UTF-8")
        val base = introDbBaseUrl.trimEnd('/')
        var receivedHttpBody = false
        val segmentsBody = executeJsonGet(
            "$base/segments?imdb_id=$encodedImdb&season=$seasonNumber&episode=$episodeNumber",
        )
        if (!segmentsBody.isNullOrBlank()) {
            receivedHttpBody = true
            val parsed = parseIntroDbJson(segmentsBody)
            if (parsed.isNotEmpty()) {
                writeToCaches(cacheKey, parsed, HIT_CACHE_TTL_MS)
                return@withContext parsed
            }
        }

        val introBody = executeJsonGet(
            "$base/intro?imdb_id=$encodedImdb&season=$seasonNumber&episode=$episodeNumber",
        )
        val parsed = if (!introBody.isNullOrBlank()) {
            receivedHttpBody = true
            parseIntroDbJson(introBody)
        } else {
            emptyList()
        }
        if (parsed.isNotEmpty() || receivedHttpBody) {
            writeToCaches(
                cacheKey = cacheKey,
                segments = parsed,
                ttlMs = if (parsed.isNotEmpty()) HIT_CACHE_TTL_MS else MISS_CACHE_TTL_MS,
            )
        }
        parsed
    }

    suspend fun getMovieSkipSegments(
        imdbId: String,
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        val cleanImdb = imdbId.trim().lowercase(Locale.US)
        if (!cleanImdb.startsWith("tt")) return@withContext emptyList()
        val cacheKey = "skip:introdb:movie:$cleanImdb"
        readFromCaches(cacheKey)?.let { return@withContext it }

        val encodedImdb = URLEncoder.encode(cleanImdb, "UTF-8")
        val base = introDbBaseUrl.trimEnd('/')
        val segmentsBody = executeJsonGet("$base/segments?imdb_id=$encodedImdb")
        val parsed = if (!segmentsBody.isNullOrBlank()) {
            parseIntroDbJson(segmentsBody)
        } else {
            emptyList()
        }
        if (parsed.isNotEmpty() || segmentsBody != null) {
            writeToCaches(
                cacheKey = cacheKey,
                segments = parsed,
                ttlMs = if (parsed.isNotEmpty()) HIT_CACHE_TTL_MS else MISS_CACHE_TTL_MS,
            )
        }
        parsed
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        memoryCache.clear()
        runCatching { responseCacheDao?.deleteByCategory(CACHE_CATEGORY) }
    }

    private suspend fun readFromCaches(cacheKey: String): List<SkipSegment>? {
        val now = clock()
        memoryCache[cacheKey]?.let { entry ->
            if (entry.expiresAtMs > now) return entry.segments
            memoryCache.remove(cacheKey)
        }
        val dao = responseCacheDao ?: return null
        val entity = runCatching { dao.getByKey(cacheKey) }.getOrNull() ?: return null
        if (entity.expiresAt <= now) return null
        val decoded = decodeCachedSegments(entity.payloadJson) ?: return null
        memoryCache[cacheKey] = MemoryCacheEntry(segments = decoded, expiresAtMs = entity.expiresAt)
        return decoded
    }

    private suspend fun writeToCaches(
        cacheKey: String,
        segments: List<SkipSegment>,
        ttlMs: Long,
    ) {
        val now = clock()
        val expiresAt = now + ttlMs
        memoryCache[cacheKey] = MemoryCacheEntry(segments = segments, expiresAtMs = expiresAt)
        val dao = responseCacheDao ?: return
        val payload = runCatching {
            cachedListAdapter.toJson(
                segments.map {
                    CachedSkipSegmentDto(
                        type = it.type.name,
                        startMs = it.startMs,
                        endMs = it.endMs,
                        provider = it.provider,
                    )
                },
            )
        }.getOrNull() ?: return
        runCatching {
            dao.upsert(
                NetworkResponseCacheEntity(
                    cacheKey = cacheKey,
                    category = CACHE_CATEGORY,
                    payloadJson = payload,
                    cachedAt = now,
                    expiresAt = expiresAt,
                ),
            )
        }
    }

    private fun decodeCachedSegments(payloadJson: String): List<SkipSegment>? {
        val dtos = runCatching { cachedListAdapter.fromJson(payloadJson) }.getOrNull() ?: return null
        return dtos.mapNotNull { dto ->
            val type = runCatching { SkipSegmentType.valueOf(dto.type) }.getOrNull() ?: return@mapNotNull null
            if (dto.endMs <= dto.startMs + 1_000L) return@mapNotNull null
            SkipSegment(
                type = type,
                startMs = dto.startMs.coerceAtLeast(0L),
                endMs = dto.endMs,
                provider = dto.provider,
            )
        }.sortedBy { it.startMs }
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
        }
            .distinctBy { it.id }
            .sortedBy { it.startMs }
    }

    internal fun parseIntroDbJson(body: String): List<SkipSegment> {
        val segments = mutableListOf<SkipSegment>()

        fun extractFromDto(dto: IntroDbSegmentDto, defaultType: SkipSegmentType): SkipSegment? {
            val startMs = dto.start_ms
                ?: dto.start_sec?.times(1_000.0)?.toLong()
                ?: dto.start?.times(1_000.0)?.toLong()
                ?: return null
            val endMs = dto.end_ms
                ?: dto.end_sec?.times(1_000.0)?.toLong()
                ?: dto.end?.times(1_000.0)?.toLong()
                ?: return null
            if (endMs <= startMs + 1_000L) return null
            val type = mapIntroDbType(dto.type, defaultType)
            return SkipSegment(
                type = type,
                startMs = startMs.coerceAtLeast(0L),
                endMs = endMs,
                provider = "IntroDB",
            )
        }

        // Fast strongly-typed Moshi parse first
        val typed = runCatching { introDbAdapter.fromJson(body) }.getOrNull()
        if (typed != null) {
            typed.intro?.let { extractFromDto(it, SkipSegmentType.INTRO) }?.let { segments += it }
            typed.recap?.let { extractFromDto(it, SkipSegmentType.RECAP) }?.let { segments += it }
            typed.outro?.let { extractFromDto(it, SkipSegmentType.OUTRO) }?.let { segments += it }
            typed.segments.orEmpty().forEach { entry ->
                extractFromDto(entry, SkipSegmentType.INTRO)?.let { segments += it }
            }
            if (segments.isEmpty()) {
                val flat = IntroDbSegmentDto(
                    start_sec = typed.start_sec,
                    end_sec = typed.end_sec,
                    start_ms = typed.start_ms,
                    end_ms = typed.end_ms,
                )
                extractFromDto(flat, SkipSegmentType.INTRO)?.let { segments += it }
            }
        }

        // Dynamic fallback for alternate field names (e.g. startTime / endTime / camelCase)
        if (segments.isEmpty()) {
            val root = runCatching { mapAdapter.fromJson(body) }.getOrNull() ?: return emptyList()
            fun extractMap(obj: Map<*, *>, defaultType: SkipSegmentType): SkipSegment? {
                val startMs = (obj["start_ms"] as? Number)?.toLong()
                    ?: (obj["startMs"] as? Number)?.toLong()
                    ?: ((obj["start_sec"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: ((obj["startSec"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: ((obj["start"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: ((obj["startTime"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: return null
                val endMs = (obj["end_ms"] as? Number)?.toLong()
                    ?: (obj["endMs"] as? Number)?.toLong()
                    ?: ((obj["end_sec"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: ((obj["endSec"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: ((obj["end"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: ((obj["endTime"] as? Number)?.toDouble()?.times(1_000.0)?.toLong())
                    ?: return null
                if (endMs <= startMs + 1_000L) return null
                val typeRaw = (obj["type"] as? String) ?: (obj["segment_type"] as? String)
                return SkipSegment(
                    type = mapIntroDbType(typeRaw, defaultType),
                    startMs = startMs.coerceAtLeast(0L),
                    endMs = endMs,
                    provider = "IntroDB",
                )
            }
            (root["intro"] as? Map<*, *>)?.let { extractMap(it, SkipSegmentType.INTRO) }?.let { segments += it }
            (root["recap"] as? Map<*, *>)?.let { extractMap(it, SkipSegmentType.RECAP) }?.let { segments += it }
            (root["outro"] as? Map<*, *>)?.let { extractMap(it, SkipSegmentType.OUTRO) }?.let { segments += it }
            (root["segments"] as? List<*>)?.forEach { entry ->
                (entry as? Map<*, *>)?.let { extractMap(it, SkipSegmentType.INTRO) }?.let { segments += it }
            }
            if (segments.isEmpty()) {
                extractMap(root, SkipSegmentType.INTRO)?.let { segments += it }
            }
        }

        return segments
            .distinctBy { it.id }
            .sortedBy { it.startMs }
    }

    private fun mapIntroDbType(raw: String?, defaultType: SkipSegmentType): SkipSegmentType =
        when (raw?.trim()?.lowercase(Locale.US)) {
            "intro", "op", "opening" -> SkipSegmentType.INTRO
            "recap", "previously" -> SkipSegmentType.RECAP
            "outro", "ed", "ending", "credits" -> SkipSegmentType.OUTRO
            else -> defaultType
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
        const val CACHE_CATEGORY = "skip_segments"
        const val HIT_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1_000L
        const val MISS_CACHE_TTL_MS = 6L * 60L * 60L * 1_000L
    }
}
