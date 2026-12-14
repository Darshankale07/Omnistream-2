package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.data.local.OmniDatabase
import com.example.data.remote.subtitles.SkipSegment
import com.example.data.remote.subtitles.SkipSegmentType
import com.example.data.remote.subtitles.SkipSegmentsRepository
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.VerifiedBackupStream
import com.example.ui.player.FloatingSkipPillAction
import com.example.ui.player.NextEpisodePreloadCache
import com.example.ui.player.PlayerUiState
import com.example.ui.player.PlayerViewModel
import com.example.ui.player.resolveActiveFloatingSkipPill
import com.example.ui.player.shouldShowNextEpisodePill
import com.example.ui.player.shouldShowSkipIntroPill
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SkipSegmentsAndPreResolutionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun jsonResponse(request: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .header("Content-Type", "application/json")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun aniSkipApi_parsesOpEdRecap_passesEpisodeLength_resolvesRemoteMalId_andCachesInRoom() = runBlocking {
        AnimeIdMappingRepository.clearRemoteCacheForTest()
        val db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        var aniSkipCalls = 0
        var lastAniSkipUrl = ""
        val aniSkipJson = """
            {
              "found": true,
              "results": [
                {
                  "interval": { "startTime": 5.0, "endTime": 35.5 },
                  "skipType": "recap",
                  "skipId": "recap-1",
                  "episodeLength": 1440.0
                },
                {
                  "interval": { "startTime": 85.2, "endTime": 175.2 },
                  "skipType": "op",
                  "skipId": "op-1",
                  "episodeLength": 1440.0
                },
                {
                  "interval": { "startTime": 1310.0, "endTime": 1400.0 },
                  "skipType": "ed",
                  "skipId": "ed-1",
                  "episodeLength": 1440.0
                }
              ]
            }
        """.trimIndent()

        val fribbJson = """
            [
              { "anilist_id": 999888, "mal_id": 54321, "imdb_id": "tt9999999" }
            ]
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("anime-list-full.json") -> jsonResponse(chain.request(), 200, fribbJson)
                    url.contains("/v2/skip-times/54321/3") -> {
                        aniSkipCalls++
                        lastAniSkipUrl = url
                        jsonResponse(chain.request(), 200, aniSkipJson)
                    }
                    else -> jsonResponse(chain.request(), 404, """{"found":false}""")
                }
            }
            .build()

        val repo = SkipSegmentsRepository(
            httpClient = client,
            moshi = moshi,
            responseCacheDao = db.networkResponseCacheDao(),
            animeIdMapUrlProvider = { "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json" },
        )

        val resolvedMalId = repo.resolveMalIdForAnime(anilistId = 999888, knownMalId = null)
        assertEquals(54321, resolvedMalId)

        val firstFetch = repo.getAnimeSkipSegments(malId = 54321, episodeNumber = 3, episodeLengthSec = 1440L)
        assertEquals(1, aniSkipCalls)
        assertTrue("AniSkip request must include episodeLength", lastAniSkipUrl.contains("episodeLength=1440"))
        assertTrue(lastAniSkipUrl.contains("types=op&types=ed&types=recap"))
        assertEquals(3, firstFetch.size)
        assertEquals(SkipSegmentType.RECAP, firstFetch[0].type)
        assertEquals(5_000L, firstFetch[0].startMs)
        assertEquals(35_500L, firstFetch[0].endMs)
        assertEquals(SkipSegmentType.INTRO, firstFetch[1].type)
        assertEquals(85_200L, firstFetch[1].startMs)
        assertEquals(175_200L, firstFetch[1].endMs)
        assertEquals(SkipSegmentType.OUTRO, firstFetch[2].type)
        assertEquals(1_310_000L, firstFetch[2].startMs)

        // Second fetch from a fresh repository instance hits the Room cache (0 extra network calls)
        val freshRepo = SkipSegmentsRepository(
            httpClient = client,
            moshi = moshi,
            responseCacheDao = db.networkResponseCacheDao(),
        )
        val cachedFetch = freshRepo.getAnimeSkipSegments(malId = 54321, episodeNumber = 3, episodeLengthSec = 1440L)
        assertEquals(1, aniSkipCalls)
        assertEquals(firstFetch, cachedFetch)
        db.close()
    }

    @Test
    fun introDbApi_parsesSeriesAndMovieSegments_andCachesInRoom() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        var seriesCalls = 0
        var movieCalls = 0
        val seriesJson = """
            {
              "recap": { "start_sec": 0.0, "end_sec": 42.0 },
              "intro": { "start_sec": 45.0, "end_sec": 128.5 },
              "outro": { "start_ms": 2880000, "end_ms": 3000000 }
            }
        """.trimIndent()
        val movieJson = """
            {
              "segments": [
                { "type": "intro", "start_sec": 12.0, "end_sec": 92.0 },
                { "type": "credits", "start_sec": 6900.0, "end_sec": 7200.0 }
              ]
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("imdb_id=tt0944947&season=1&episode=2") -> {
                        seriesCalls++
                        jsonResponse(chain.request(), 200, seriesJson)
                    }
                    url.contains("imdb_id=tt15354916") -> {
                        movieCalls++
                        jsonResponse(chain.request(), 200, movieJson)
                    }
                    else -> jsonResponse(chain.request(), 404, """{}""")
                }
            }
            .build()

        val repo = SkipSegmentsRepository(
            httpClient = client,
            moshi = moshi,
            responseCacheDao = db.networkResponseCacheDao(),
        )

        val seriesSegments = repo.getSeriesSkipSegments("tt0944947", seasonNumber = 1, episodeNumber = 2)
        assertEquals(1, seriesCalls)
        assertEquals(3, seriesSegments.size)
        assertEquals(SkipSegmentType.RECAP, seriesSegments[0].type)
        assertEquals(42_000L, seriesSegments[0].endMs)
        assertEquals(SkipSegmentType.INTRO, seriesSegments[1].type)
        assertEquals(45_000L, seriesSegments[1].startMs)
        assertEquals(128_500L, seriesSegments[1].endMs)
        assertEquals(SkipSegmentType.OUTRO, seriesSegments[2].type)
        assertEquals(2_880_000L, seriesSegments[2].startMs)

        // Repeat call hits memory cache
        val repeatSeries = repo.getSeriesSkipSegments("tt0944947", seasonNumber = 1, episodeNumber = 2)
        assertEquals(1, seriesCalls)
        assertEquals(seriesSegments, repeatSeries)

        val movieSegments = repo.getMovieSkipSegments("tt15354916")
        assertEquals(1, movieCalls)
        assertEquals(2, movieSegments.size)
        assertEquals(SkipSegmentType.INTRO, movieSegments[0].type)
        assertEquals(SkipSegmentType.OUTRO, movieSegments[1].type)
        assertEquals(6_900_000L, movieSegments[1].startMs)
        db.close()
    }

    @Test
    fun floatingSkipPills_fallbackTo85sWithinFirstThreeMinutes_andGateExactSegments() {
        // 1. Empty segments (API offline / no timestamps) -> +85s fallback during first 3 minutes (0..180s)
        val emptyStateBase = PlayerUiState(
            title = "Breaking Bad",
            isSeries = true,
            seasonNumber = 1,
            episodeNumber = 1,
            hasNextEpisode = true,
            durationMs = 2_800_000L,
            skipSegments = emptyList(),
            skipIntroButtonEnabled = true,
        )

        assertEquals(
            FloatingSkipPillAction.SkipIntroFallback,
            resolveActiveFloatingSkipPill(emptyStateBase.copy(currentPositionMs = 2_000L)),
        )
        assertTrue(shouldShowSkipIntroPill(emptyStateBase.copy(currentPositionMs = 179_000L)))
        assertNull(resolveActiveFloatingSkipPill(emptyStateBase.copy(currentPositionMs = 185_000L)))
        assertFalse(shouldShowSkipIntroPill(emptyStateBase.copy(currentPositionMs = 185_000L)))

        // 2. Exact Recap, Intro, and Outro timestamps gate pills precisely
        val recapSeg = SkipSegment(SkipSegmentType.RECAP, 5_000L, 40_000L, "IntroDB")
        val introSeg = SkipSegment(SkipSegmentType.INTRO, 45_000L, 125_000L, "IntroDB")
        val outroSeg = SkipSegment(SkipSegmentType.OUTRO, 2_700_000L, 2_800_000L, "IntroDB")
        val richState = emptyStateBase.copy(skipSegments = listOf(recapSeg, introSeg, outroSeg))

        assertEquals(
            FloatingSkipPillAction.SkipRecap(recapSeg),
            resolveActiveFloatingSkipPill(richState.copy(currentPositionMs = 20_000L)),
        )
        assertNull(resolveActiveFloatingSkipPill(richState.copy(currentPositionMs = 42_000L)))
        assertEquals(
            FloatingSkipPillAction.SkipIntro(introSeg),
            resolveActiveFloatingSkipPill(richState.copy(currentPositionMs = 80_000L)),
        )
        assertEquals(
            FloatingSkipPillAction.NextEpisode(outroSeg),
            resolveActiveFloatingSkipPill(richState.copy(currentPositionMs = 2_720_000L)),
        )
        assertTrue(shouldShowNextEpisodePill(richState.copy(currentPositionMs = 2_720_000L)))

        // Movie or finale (no next episode) inside Outro shows Skip Credits
        val finaleState = richState.copy(hasNextEpisode = false, currentPositionMs = 2_720_000L)
        assertEquals(
            FloatingSkipPillAction.SkipCredits(outroSeg),
            resolveActiveFloatingSkipPill(finaleState),
        )
    }

    @Test
    fun autoSkipLogic_defaultsOff_autoSkipsIntroAndRecapWhenEnabled_supportsUndo_andNeverAutoSkipsOutro() {
        val offlineClient = OkHttpClient.Builder()
            .addInterceptor { chain -> jsonResponse(chain.request(), 503, """{}""") }
            .build()

        val vm = PlayerViewModel(
            appContext = context,
            mediaHttpClient = offlineClient,
            playbackResolver = null,
            catalogRepository = null,
            libraryRepository = null,
            request = PlaybackRequest(
                source = MediaSource.CINEMETA_SERIES,
                exactId = "tt0944947",
                title = "Game of Thrones",
                seasonNumber = 1,
                episodeNumber = 1,
                streamUrl = "https://cdn.example.org/ep1.m3u8",
            ),
            exoPlayerCreator = { null },
            isNetworkAvailableProvider = { false },
        )

        val recap = SkipSegment(SkipSegmentType.RECAP, 5_000L, 35_000L, "IntroDB")
        val intro = SkipSegment(SkipSegmentType.INTRO, 40_000L, 120_000L, "IntroDB")
        val outro = SkipSegment(SkipSegmentType.OUTRO, 3_000_000L, 3_120_000L, "IntroDB")
        vm.setSkipSegmentsForTest(listOf(recap, intro, outro))

        // Default is Off -> must NOT auto-skip
        assertFalse(vm.uiState.value.autoSkipIntrosAndRecaps)
        assertFalse(vm.evaluateAutoSkipAtPosition(50_000L))
        assertNull(vm.uiState.value.autoSkipUndoToast)

        // Enable Auto-Skip Intros & Recaps -> auto-skips Recap to endMs and shows Undo toast
        vm.setAutoSkipIntrosAndRecapsForTest(true)
        assertTrue(vm.evaluateAutoSkipAtPosition(10_000L))
        assertEquals(35_000L, vm.uiState.value.currentPositionMs)
        assertEquals("Recap", vm.uiState.value.autoSkipUndoToast?.segmentLabel)

        // Undo returns to previous position and prevents re-skipping the same segment
        vm.undoLastAutoSkip()
        assertEquals(10_000L, vm.uiState.value.currentPositionMs)
        assertNull(vm.uiState.value.autoSkipUndoToast)
        assertFalse("Undone segment must not auto-skip a second time", vm.evaluateAutoSkipAtPosition(12_000L))

        // Auto-skips Intro cleanly
        assertTrue(vm.evaluateAutoSkipAtPosition(45_000L))
        assertEquals(120_000L, vm.uiState.value.currentPositionMs)
        assertEquals("Intro", vm.uiState.value.autoSkipUndoToast?.segmentLabel)

        // Never auto-skips Outro (user controls Skip Credits / Next Episode)
        assertFalse(vm.evaluateAutoSkipAtPosition(3_010_000L))
    }

    @Test
    fun nextEpisodePreResolution_triggersAt80PercentOr3MinRemaining_hits10MinCache_andExpiresCleanly() {
        // 1. Trigger thresholds: >= 80% OR <= 3 minutes remaining
        val duration24m = 24L * 60L * 1_000L // 1,440,000 ms
        assertFalse(
            NextEpisodePreloadCache.shouldTriggerPreResolution(
                positionMs = 15L * 60L * 1_000L, // 62.5%, 9m remaining
                durationMs = duration24m,
                hasNextEpisode = true,
                isLive = false,
                isEpisodic = true,
            ),
        )
        assertTrue(
            "Should trigger at 80% completion",
            NextEpisodePreloadCache.shouldTriggerPreResolution(
                positionMs = (duration24m * 0.80).toLong(),
                durationMs = duration24m,
                hasNextEpisode = true,
                isLive = false,
                isEpisodic = true,
            ),
        )
        val duration60m = 60L * 60L * 1_000L
        assertTrue(
            "Should trigger when <= 3 minutes remaining even if < 80% on very long episodes",
            NextEpisodePreloadCache.shouldTriggerPreResolution(
                positionMs = duration60m - 170_000L,
                durationMs = duration60m,
                hasNextEpisode = true,
                isLive = false,
                isEpisodic = true,
            ),
        )
        assertFalse(
            "Never trigger for movies or live streams",
            NextEpisodePreloadCache.shouldTriggerPreResolution(
                positionMs = duration24m - 60_000L,
                durationMs = duration24m,
                hasNextEpisode = true,
                isLive = false,
                isEpisodic = false,
            ),
        )

        // 2. Cache hit preserves primary stream + backup queue within 10-minute TTL and expires after 10 minutes
        var nowMs = 1_000_000L
        val cache = NextEpisodePreloadCache(
            ttlMs = NextEpisodePreloadCache.DEFAULT_TTL_MS,
            clock = { nowMs },
        )
        val ep2Key = NextEpisodePreloadCache.buildEpisodeKey(
            source = MediaSource.ANIME,
            exactId = "113415",
            seasonNumber = null,
            episodeNumber = 2,
            animeAudioTrack = AnimeAudioTrack.DUB,
        )
        val ep2Playback = ResolvedPlayback(
            exactId = "113415",
            source = MediaSource.ANIME,
            title = "Jujutsu Kaisen",
            streamUrl = "https://cdn.example.org/jjk_ep2.m3u8",
            mimeType = "application/x-mpegURL",
            durationSeconds = 1_440L,
            isLive = false,
            providerId = "desiflix",
            episodeNumber = 2,
            verifiedBackups = listOf(
                VerifiedBackupStream(
                    streamUrl = "https://backup.example.org/jjk_ep2.m3u8",
                    mimeType = "application/x-mpegURL",
                    providerId = "backup_mirror",
                    label = "1080p",
                    latencyMs = 180L,
                ),
            ),
        )
        cache.put(ep2Key, ep2Playback, isOffline = false)

        // 9 minutes later -> valid hit with full backup queue
        nowMs += 9L * 60L * 1_000L
        val peeked = cache.peekIfValid(ep2Key)
        assertNotNull(peeked)
        assertEquals("https://cdn.example.org/jjk_ep2.m3u8", peeked?.playback?.streamUrl)
        assertEquals(1, peeked?.playback?.verifiedBackups?.size)

        // 10 minutes + 1s -> expired (returns null so player falls back to normal resolution)
        nowMs += 61_000L
        assertNull("Expired pre-resolved URL must not be used", cache.consumeIfValid(ep2Key))

        // Offline download entry never expires on clock drift
        val offlineKey = NextEpisodePreloadCache.buildEpisodeKey(
            source = MediaSource.CINEMETA_SERIES,
            exactId = "tt0944947",
            seasonNumber = 1,
            episodeNumber = 3,
        )
        cache.put(
            cacheKey = offlineKey,
            playback = ep2Playback.copy(
                exactId = "tt0944947",
                source = MediaSource.CINEMETA_SERIES,
                streamUrl = "https://cdn.example.org/offline_cached.m3u8",
                providerId = "offline_cache",
                isOfflinePlayback = true,
            ),
            isOffline = true,
        )
        nowMs += 60L * 60L * 1_000L
        val offlineHit = cache.consumeIfValid(offlineKey)
        assertNotNull("Offline download pre-resolution must stay valid", offlineHit)
        assertTrue(offlineHit!!.isOffline)
    }
}
