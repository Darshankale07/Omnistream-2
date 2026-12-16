package com.example.anime.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AniListDetailDataDto
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListMediaDto
import com.example.anime.data.remote.anilist.AniListPageDataDto
import com.example.anime.data.remote.anilist.AniListPageDto
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.anilist.AniListTitleDto
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.data.local.OmniDatabase
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.data.repository.DeepMetadataHydrator
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamQualityOption
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnimeRepositoryAndFallbackTest {

    private lateinit var db: OmniDatabase
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    private class FakeAnimeMediaProvider(
        override val providerId: String,
        private val configured: Boolean = true,
        private val streamResult: PlaybackResolutionResult,
    ) : MediaStreamProvider {
        var streamCalls = 0
            private set

        override suspend fun isConfigured(): Boolean = configured

        override suspend fun resolveMovieStream(tmdbId: Long) =
            PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

        override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
            PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

        override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
            PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

        override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
            streamCalls++
            return streamResult
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `stream orchestrator falls back across providers and honors fresh resolution plus DeepMetadataHydrator episodes`() = runTest {
        var currentTimeMs = 1_000_000L

        val primaryDown = FakeAnimeMediaProvider(
            providerId = "anivexa",
            streamResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR),
        )
        val fallbackStream = ResolvedPlayback(
            exactId = "21",
            source = MediaSource.ANIME,
            title = "One Piece",
            streamUrl = "https://cdn.example.com/hls/ep1/master.m3u8",
            mimeType = "application/x-mpegURL",
            durationSeconds = null,
            isLive = false,
            providerId = "miruro",
            episodeNumber = 1,
            headers = AnimeStreamHeaders(referer = "https://stream.example.com/"),
            availableQualities = listOf(
                StreamQualityOption("1080p", 1080, "https://cdn.example.com/hls/ep1/master.m3u8"),
            ),
        )
        val fallbackUp = FakeAnimeMediaProvider(
            providerId = "miruro",
            streamResult = PlaybackResolutionResult.Success(fallbackStream),
        )

        val passVerifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = StreamProbeResult.Verified(
                resolvedUrl = streamUrl,
                detectedMimeType = "application/x-mpegURL",
                latencyMs = 20L,
            )
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(primaryDown, fallbackUp) },
            streamVerifier = passVerifier,
            clock = { currentTimeMs },
        )

        val offlineHydrator = DeepMetadataHydrator(
            httpClient = OkHttpClient(),
            moshi = moshi,
        )
        val emptyAniListApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest) = AniListPageGraphQlResponse()
            override suspend fun queryDetail(request: AniListGraphQlRequest) = AniListDetailGraphQlResponse()
            override suspend fun queryAiringSchedule(
                request: AniListGraphQlRequest,
            ) = com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse()
        }
        val repo = AnimeRepository(
            aniListService = AniListService(emptyAniListApi),
            streamOrchestrator = orchestrator,
            metadataCacheDao = db.animeMetadataCacheDao(),
            collectionDao = db.animeCollectionDao(),
            deepMetadataHydrator = offlineHydrator,
            clock = { currentTimeMs },
        )

        // 1. Episode list hydrates cleanly via DeepMetadataHydrator + knownEpisodeCount mapping for One Piece
        val episodesRes = repo.getEpisodes(anilistId = 21)
        assertTrue(episodesRes is AnimeServiceResult.Success)
        assertTrue((episodesRes as AnimeServiceResult.Success).data.isNotEmpty())

        // 2. First stream fetch falls back from primaryDown -> fallbackUp cleanly
        val firstStream = repo.getEpisodeStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "zoro-1",
        )
        assertTrue(firstStream is AnimeServiceResult.Success)
        assertFalse((firstStream as AnimeServiceResult.Success).fromCache)
        assertEquals("miruro", firstStream.data.providerId)
        assertEquals(1, primaryDown.streamCalls)
        assertEquals(1, fallbackUp.streamCalls)

        // 3. Subsequent stream fetch 5 minutes later resolves fresh on demand (never serves stale cached URL)
        currentTimeMs += 5L * 60L * 1000L
        val freshStream = repo.getEpisodeStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "zoro-1",
        )
        assertTrue(freshStream is AnimeServiceResult.Success)
        assertFalse((freshStream as AnimeServiceResult.Success).fromCache)
        assertEquals("https://stream.example.com/", freshStream.data.headers.referer)
        assertEquals(2, fallbackUp.streamCalls)
    }

    @Test
    fun `anime repository caches AniList metadata with long TTL and tracks User Collection statuses`() = runTest {
        var currentTimeMs = 5_000_000L
        var networkCalls = 0
        var shouldFailNetwork = false

        val fakeAniListApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse {
                networkCalls++
                if (shouldFailNetwork) throw java.io.IOException("Offline")
                return AniListPageGraphQlResponse(
                    data = AniListPageDataDto(
                        page = AniListPageDto(
                            media = listOf(
                                AniListMediaDto(
                                    id = 16498,
                                    title = AniListTitleDto(english = "Attack on Titan"),
                                    episodes = 25,
                                    averageScore = 85,
                                ),
                            ),
                        ),
                    ),
                )
            }

            override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse {
                return AniListDetailGraphQlResponse(data = AniListDetailDataDto(null))
            }

            override suspend fun queryAiringSchedule(
                request: AniListGraphQlRequest,
            ): com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse {
                return com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse()
            }
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { emptyList() },
            clock = { currentTimeMs },
        )
        val repo = AnimeRepository(
            aniListService = AniListService(fakeAniListApi),
            streamOrchestrator = orchestrator,
            metadataCacheDao = db.animeMetadataCacheDao(),
            collectionDao = db.animeCollectionDao(),
            playbackHistoryDao = db.playbackHistoryDao(),
            episodeProgressDao = db.episodeProgressDao(),
            metadataTtlMs = 6L * 60L * 60L * 1000L,
            clock = { currentTimeMs },
        )

        // 1. Initial load fetches from AniList and populates Room cache
        val firstLoad = repo.loadFeed(AnimeFeedSection.TRENDING)
        assertTrue(firstLoad is AnimeServiceResult.Success)
        assertFalse((firstLoad as AnimeServiceResult.Success).fromCache)
        assertEquals(1, networkCalls)

        // 2. Load 1 hour later hits Room cache without calling AniList
        currentTimeMs += 60L * 60L * 1000L
        val cachedLoad = repo.loadFeed(AnimeFeedSection.TRENDING)
        assertTrue(cachedLoad is AnimeServiceResult.Success)
        assertTrue((cachedLoad as AnimeServiceResult.Success).fromCache)
        assertEquals(1, networkCalls)

        // 3. After 6h TTL expires while offline, falls back gracefully to stale Room cache
        currentTimeMs += 6L * 60L * 60L * 1000L
        shouldFailNetwork = true
        val offlineFallback = repo.loadFeed(AnimeFeedSection.TRENDING)
        assertTrue(offlineFallback is AnimeServiceResult.Success)
        assertTrue((offlineFallback as AnimeServiceResult.Success).fromCache)
        assertEquals(16498, offlineFallback.data.first().anilistId)

        // 4. User Anime Collection categories & episode progress tracking (auto WATCHING -> auto COMPLETED >= 90%)
        val aot = AnimeItem(anilistId = 16498, title = "Attack on Titan", episodeCount = 25)
        repo.saveToCollection(aot, AnimeCollectionStatus.PLAN_TO_WATCH)
        assertEquals(1, repo.observeCollectionByStatus(AnimeCollectionStatus.PLAN_TO_WATCH).first().size)

        // Playing Ep 7 records progress in episode_progress & playback_history WITHOUT mutating anime_collection
        repo.recordEpisodeProgress(
            item = aot,
            episodeNumber = 7,
            episodeId = "hianime-7",
            positionMs = 420_000L,
            durationMs = 1_440_000L,
        )
        val entry = repo.observeCollectionEntry(16498).first()!!
        assertEquals(AnimeCollectionStatus.PLAN_TO_WATCH, entry.status)
        val ep7 = repo.observeEpisodeProgress(16498).first()[7]
        assertNotNull(ep7)
        assertEquals(420_000L, ep7!!.positionMs)
        assertFalse(ep7.watched)

        // Watching >= 85% of final episode (Ep 25) marks Ep 25 watched automatically while leaving My List untouched
        repo.recordEpisodeProgress(
            item = aot,
            episodeNumber = 25,
            episodeId = "hianime-25",
            positionMs = 1_320_000L,
            durationMs = 1_440_000L,
        )
        val ep25 = repo.observeEpisodeProgress(16498).first()[25]
        assertNotNull(ep25)
        assertTrue(ep25!!.watched)
        val stillPlanToWatch = repo.observeCollectionEntry(16498).first()!!
        assertEquals(AnimeCollectionStatus.PLAN_TO_WATCH, stillPlanToWatch.status)
    }
}
