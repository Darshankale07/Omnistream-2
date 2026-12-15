package com.example.anime.data.remote.anilist

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight offline + remote-hydratable AniList <-> MAL <-> Kitsu <-> IMDb mapping entry
 * (Fribb anime-lists schema) enabling instant cross-provider resolution for Stremio addons,
 * AniSkip MAL ID lookups, Hindi anime extractors, and reliable long-running episode counts.
 */
data class AnimeCrossIdMapping(
    val anilistId: Int,
    val malId: Int,
    val kitsuId: Int? = null,
    val imdbId: String? = null,
    val canonicalTitle: String,
    val knownEpisodeCount: Int? = null,
    val hasHindiDub: Boolean = false,
    val tmdbId: Int? = null,
)

object AnimeIdMappingRepository {

    private val BUNDLED_MAPPINGS: List<AnimeCrossIdMapping> = listOf(
        AnimeCrossIdMapping(21, 21, 12, "tt0388629", "One Piece", 1122, hasHindiDub = true, tmdbId = 37854),
        AnimeCrossIdMapping(20, 20, 11, "tt0409591", "Naruto", 220, hasHindiDub = true, tmdbId = 46260),
        AnimeCrossIdMapping(1735, 1735, 1555, "tt0988824", "Naruto Shippuden", 500, hasHindiDub = true, tmdbId = 31910),
        AnimeCrossIdMapping(269, 269, 244, "tt0434665", "Bleach", 366, hasHindiDub = true, tmdbId = 30984),
        AnimeCrossIdMapping(116674, 41467, 43086, "tt14986406", "Bleach: Thousand-Year Blood War", 39, hasHindiDub = true, tmdbId = 30984),
        AnimeCrossIdMapping(101922, 38000, 41370, "tt9335498", "Demon Slayer: Kimetsu no Yaiba", 26, hasHindiDub = true, tmdbId = 85937),
        AnimeCrossIdMapping(113415, 40748, 42765, "tt12343534", "Jujutsu Kaisen", 24, hasHindiDub = true, tmdbId = 95479),
        AnimeCrossIdMapping(145064, 51009, 45857, "tt12343534", "Jujutsu Kaisen Season 2", 23, hasHindiDub = true, tmdbId = 95479),
        AnimeCrossIdMapping(16498, 16498, 7442, "tt2560140", "Attack on Titan", 25, hasHindiDub = true, tmdbId = 1429),
        AnimeCrossIdMapping(151807, 52299, 46231, "tt21209876", "Solo Leveling", 12, hasHindiDub = true, tmdbId = 127532),
        AnimeCrossIdMapping(176496, 58567, 48715, "tt21209876", "Solo Leveling Season 2", 13, hasHindiDub = true, tmdbId = 127532),
        AnimeCrossIdMapping(813, 813, 720, "tt0214341", "Dragon Ball Z", 291, hasHindiDub = true, tmdbId = 12971),
        AnimeCrossIdMapping(21175, 30694, 10879, "tt4644488", "Dragon Ball Super", 131, hasHindiDub = true, tmdbId = 62715),
        AnimeCrossIdMapping(1535, 1535, 1376, "tt0877057", "Death Note", 37, hasHindiDub = true, tmdbId = 13916),
        AnimeCrossIdMapping(5114, 5114, 3936, "tt1355642", "Fullmetal Alchemist: Brotherhood", 64, hasHindiDub = true, tmdbId = 31911),
        AnimeCrossIdMapping(11061, 11061, 6448, "tt2098220", "Hunter x Hunter", 148, hasHindiDub = true, tmdbId = 46298),
        AnimeCrossIdMapping(21459, 31964, 11469, "tt5626028", "My Hero Academia", 13, hasHindiDub = true, tmdbId = 65930),
        AnimeCrossIdMapping(127230, 44511, 43806, "tt13616990", "Chainsaw Man", 12, hasHindiDub = true, tmdbId = 114410),
        AnimeCrossIdMapping(140960, 50265, 45398, "tt13706018", "Spy x Family", 12, hasHindiDub = true, tmdbId = 120089),
        AnimeCrossIdMapping(171018, 57334, 48248, "tt30217403", "DAN DA DAN", 12, hasHindiDub = true, tmdbId = 240411),
        AnimeCrossIdMapping(137822, 49596, 44973, "tt15222080", "Blue Lock", 24, hasHindiDub = true, tmdbId = 135157),
        AnimeCrossIdMapping(153288, 52588, 46300, "tt21975436", "Kaiju No. 8", 12, hasHindiDub = true, tmdbId = 207468),
        AnimeCrossIdMapping(154587, 52991, 46474, "tt22248376", "Frieren: Beyond Journey's End", 28, hasHindiDub = true, tmdbId = 209867),
        AnimeCrossIdMapping(101348, 37521, 41084, "tt10233448", "Vinland Saga", 24, hasHindiDub = true, tmdbId = 88803),
        AnimeCrossIdMapping(97940, 34572, 13209, "tt7441658", "Black Clover", 170, hasHindiDub = true, tmdbId = 73223),
        AnimeCrossIdMapping(120120, 42249, 43321, "tt13196080", "Tokyo Revengers", 24, hasHindiDub = true, tmdbId = 105009),
        AnimeCrossIdMapping(105333, 38691, 42080, "tt9679542", "Dr. Stone", 24, hasHindiDub = true, tmdbId = 86031),
        AnimeCrossIdMapping(20464, 20583, 8133, "tt3398540", "Haikyu!!", 25, hasHindiDub = true, tmdbId = 60863),
        AnimeCrossIdMapping(21087, 30276, 10740, "tt4508902", "One Punch Man", 12, hasHindiDub = true, tmdbId = 63926),
        AnimeCrossIdMapping(235, 235, 210, "tt0131179", "Detective Conan", 1150, hasHindiDub = true, tmdbId = 30983),
        AnimeCrossIdMapping(527, 527, 486, "tt0168366", "Pokemon", 276, hasHindiDub = true, tmdbId = 60572),
        AnimeCrossIdMapping(101280, 37430, 41024, "tt9054364", "That Time I Got Reincarnated as a Slime", 24, hasHindiDub = true, tmdbId = 82684),
        AnimeCrossIdMapping(99147, 35790, 13537, "tt8788458", "The Rising of the Shield Hero", 25, hasHindiDub = true, tmdbId = 83095),
        AnimeCrossIdMapping(11757, 11757, 6589, "tt2250192", "Sword Art Online", 25, hasHindiDub = true, tmdbId = 45782),
        AnimeCrossIdMapping(108632, 39535, 42322, "tt13293588", "Mushoku Tensei: Jobless Reincarnation", 11, hasHindiDub = true, tmdbId = 94664),
    )

    private val byAnilistId: Map<Int, AnimeCrossIdMapping> = BUNDLED_MAPPINGS.associateBy { it.anilistId }
    private val byMalId: Map<Int, AnimeCrossIdMapping> = BUNDLED_MAPPINGS.associateBy { it.malId }
    private val byImdbId: Map<String, AnimeCrossIdMapping> = BUNDLED_MAPPINGS
        .filter { !it.imdbId.isNullOrBlank() }
        .associateBy { it.imdbId!!.lowercase() }

    private val remoteByAnilistId = ConcurrentHashMap<Int, AnimeCrossIdMapping>()
    private val remoteByImdbId = ConcurrentHashMap<String, AnimeCrossIdMapping>()
    private val remoteLoadMutex = Mutex()

    @Volatile
    private var remoteLoadedUrl: String? = null

    fun findByAnilistId(anilistId: Int): AnimeCrossIdMapping? =
        byAnilistId[anilistId] ?: remoteByAnilistId[anilistId]

    fun findByMalId(malId: Int): AnimeCrossIdMapping? =
        byMalId[malId] ?: remoteByAnilistId.values.firstOrNull { it.malId == malId }

    fun findByImdbId(imdbId: String?): AnimeCrossIdMapping? {
        val key = imdbId?.trim()?.lowercase() ?: return null
        return byImdbId[key] ?: remoteByImdbId[key]
    }

    fun resolveImdbIdForAnilist(anilistId: Int): String? = findByAnilistId(anilistId)?.imdbId

    fun resolveKitsuIdForAnilist(anilistId: Int): Int? = findByAnilistId(anilistId)?.kitsuId

    fun resolveBundledMalIdForAnilist(anilistId: Int): Int? =
        findByAnilistId(anilistId)?.malId?.takeIf { it > 0 }

    /**
     * Resolves full AniList <-> MAL <-> Kitsu <-> IMDb cross-IDs using bundled mappings first,
     * then hydrating once from the configured remote Fribb `anime-list-full.json`.
     */
    suspend fun resolveCrossIdsForAnilist(
        anilistId: Int,
        httpClient: OkHttpClient? = null,
        remoteMapUrl: String? = null,
    ): AnimeCrossIdMapping? {
        if (anilistId <= 0) return null
        byAnilistId[anilistId]?.let { return it }
        remoteByAnilistId[anilistId]?.let { return it }

        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(remoteMapUrl) ?: return null
        val client = httpClient ?: return null
        hydrateRemoteIndexIfNeeded(client, safeUrl)
        return remoteByAnilistId[anilistId]
    }

    /**
     * Resolves cross-IDs for an IMDb ID (`tt...`) so Stremio addons supporting `kitsu:` or `mal:`
     * can also be queried when an anime is opened via IMDb/Cinemeta ID.
     */
    suspend fun resolveCrossIdsForImdb(
        imdbId: String,
        httpClient: OkHttpClient? = null,
        remoteMapUrl: String? = null,
    ): AnimeCrossIdMapping? {
        val clean = imdbId.trim().lowercase()
        if (!clean.startsWith("tt")) return null
        byImdbId[clean]?.let { return it }
        remoteByImdbId[clean]?.let { return it }

        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(remoteMapUrl) ?: return null
        val client = httpClient ?: return null
        hydrateRemoteIndexIfNeeded(client, safeUrl)
        return remoteByImdbId[clean]
    }

    /**
     * Resolves a MyAnimeList ID for an AniList ID using the bundled mapping first, then
     * hydrating once from the configured remote Fribb `anime-list-full.json` via the app's
     * DoH-enabled `OkHttpClient`.
     */
    suspend fun resolveMalIdForAnilist(
        anilistId: Int,
        httpClient: OkHttpClient? = null,
        remoteMapUrl: String? = null,
    ): Int? = resolveCrossIdsForAnilist(
        anilistId = anilistId,
        httpClient = httpClient,
        remoteMapUrl = remoteMapUrl,
    )?.malId?.takeIf { it > 0 }

    internal fun parseFribbAnimeListJson(rawJson: String): Map<Int, Int> {
        val parsed = HashMap<Int, Int>()
        parseFribbCrossIdEntries(rawJson).forEach { entry ->
            if (entry.anilistId > 0 && entry.malId > 0) {
                parsed[entry.anilistId] = entry.malId
            }
        }
        return parsed
    }

    internal fun parseFribbCrossIdEntries(rawJson: String): List<AnimeCrossIdMapping> {
        val parsed = ArrayList<AnimeCrossIdMapping>()
        runCatching {
            val array = JSONArray(rawJson)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val anilist = obj.optInt("anilist_id", -1)
                val mal = obj.optInt("mal_id", -1)
                val kitsu = obj.optInt("kitsu_id", -1).takeIf { it > 0 }
                val imdb = obj.optString("imdb_id", "").trim().takeIf { it.startsWith("tt", ignoreCase = true) }
                val tmdb = obj.optInt("themoviedb_id", -1).takeIf { it > 0 }
                if (anilist > 0 && (mal > 0 || kitsu != null || imdb != null || tmdb != null)) {
                    parsed += AnimeCrossIdMapping(
                        anilistId = anilist,
                        malId = mal.coerceAtLeast(0),
                        kitsuId = kitsu,
                        imdbId = imdb,
                        canonicalTitle = "",
                        tmdbId = tmdb,
                    )
                }
            }
        }
        return parsed
    }

    internal fun clearRemoteCacheForTest() {
        remoteByAnilistId.clear()
        remoteByImdbId.clear()
        remoteLoadedUrl = null
    }

    private suspend fun hydrateRemoteIndexIfNeeded(client: OkHttpClient, safeUrl: String) {
        if (remoteLoadedUrl == safeUrl && remoteByAnilistId.isNotEmpty()) return
        remoteLoadMutex.withLock {
            if (remoteLoadedUrl == safeUrl && remoteByAnilistId.isNotEmpty()) return
            withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder()
                        .url(safeUrl)
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    client.newCall(request).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val body = resp.body?.string().orEmpty()
                        if (body.isBlank()) return@use
                        val entries = parseFribbCrossIdEntries(body)
                        if (entries.isNotEmpty()) {
                            entries.forEach { entry ->
                                remoteByAnilistId[entry.anilistId] = entry
                                entry.imdbId?.lowercase()?.let { imdbKey ->
                                    remoteByImdbId.putIfAbsent(imdbKey, entry)
                                }
                            }
                            remoteLoadedUrl = safeUrl
                        }
                    }
                }.onFailure { err ->
                    AppLogger.w("AnimeIdMappingRepo", "Remote Fribb anime ID map load skipped", err)
                }
            }
        }
    }

    fun hasKnownHindiDub(anilistId: Int): Boolean = byAnilistId[anilistId]?.hasHindiDub == true

    fun allKnownHindiAnilistIds(): Set<Int> = BUNDLED_MAPPINGS.filter { it.hasHindiDub }.map { it.anilistId }.toSet()
}
