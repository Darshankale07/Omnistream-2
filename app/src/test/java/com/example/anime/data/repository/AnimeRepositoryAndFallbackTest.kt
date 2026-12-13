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
import com.example.anime.data.remote.provider.AnimeStreamProvider
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.remote.provider.ProviderResult
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.data.local.OmniDatabase
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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

    private class FakeProvider(
        override val providerId: String,
        private val configured: Boolean = true,
        private val episodesResult: ProviderResult<List<AnimeEpisode>>,
        private val streamResult: ProviderResult<AnimeResolvedStream>,
    ) : AnimeStreamProvider {
        var episodeCalls = 0
            private set
        var streamCalls = 0
            private set

        override suspend fun isConfigured(): Boolean = configured

        override suspend fun getEpisodes(
            anilistId: Int,
            audioTrack: AnimeAudioTrack,
        ): ProviderResult<List<AnimeEpisode>> {
            episodeCalls++
            return episodesResult
        }

        override suspend fun getEpisodeStream(
            anilistId: Int,
            episodeNumber: Int,
            episodeId: String,
            audioTrack: AnimeAudioTrack,
        ): ProviderResult<AnimeResolvedStream> {
            streamCalls++
            return streamResult
        }

        override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult =
            ProviderHealthResult(
                providerId = providerId,
                isHealthy = configured,
                latencyMs = 42L,
                statusReason = if (configured) ProviderHealthStatus.CONNECTED else ProviderHealthStatus.NOT_CONFIGURED,
            )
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
    fun `stream coordinator falls back from Anivexa to Miruro and honors short TTL Room cache`() = runTest {
        var currentTimeMs = 1_000_000L

        val primaryDown = FakeProvider(
            providerId = "anivexa",
            episodesResult = ProviderResult.Failure("anivexa", AnimeErrorReason.NETWORK_ERROR),
            streamResult = ProviderResult.Failure("anivexa", AnimeErrorReason.NETWORK_ERROR),
        )
        val fallbackStream = AnimeResolvedStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "zoro-1",
            audioTrack = AnimeAudioTrack.SUB,
            providerId = "miruro",
            primaryUrl = "https://cdn.example.com/hls/ep1/master.m3u8",
            sources = listOf(
                AnimeStreamQualitySource("https://cdn.example.com/hls/ep1/master.m3u8", "1080p", true),
            ),
            headers = AnimeStreamHeaders(referer = "https://stream.example.com/"),
        )
        val fallbackUp = FakeProvider(
            providerId = "miruro",
            episodesResult = ProviderResult.Success(
                listOf(AnimeEpisode(episodeId = "zoro-1", number = 1, title = "I'm Luffy!")),
            ),
            streamResult = ProviderResult.Success(fallbackStream),
        )

        val coordinator = FallbackAnimeStreamCoordinator(
            providers = listOf(primaryDown, fallbackUp),
            streamCacheDao = db.animeStreamCacheDao(),
            moshi = moshi,
            streamTtlMs = 15L * 60L * 1000L,
            clock = { currentTimeMs },
        )

        // 1. Episode list fails on primary and transparently falls back to Miruro
        val episodesRes = coordinator.getEpisodes(anilistId = 21)
        assertTrue(episodesRes is AnimeServiceResult.Success)
        assertEquals(1, (episodesRes as AnimeServiceResult.Success).data.size)
        assertEquals(1, primaryDown.episodeCalls)
        assertEquals(1, fallbackUp.episodeCalls)

        // 2. First stream fetch resolves via Miruro fallback and stores in Room cache
        val firstStream = coordinator.getEpisodeStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "zoro-1",
        )
        assertTrue(firstStream is AnimeServiceResult.Success)
        assertFalse((firstStream as AnimeServiceResult.Success).fromCache)
        assertEquals("miruro", firstStream.data.providerId)
        assertEquals(1, fallbackUp.streamCalls)

        // 3. Second stream fetch 5 minutes later returns cached HLS stream without hitting providers
        currentTimeMs += 5L * 60L * 1000L
        val cachedStream = coordinator.getEpisodeStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "zoro-1",
        )
        assertTrue(cachedStream is AnimeServiceResult.Success)
        assertTrue((cachedStream as AnimeServiceResult.Success).fromCache)
        assertEquals("https://stream.example.com/", cachedStream.data.headers.referer)
        assertEquals(1, fallbackUp.streamCalls)

        // 4. After 15-minute TTL expires, coordinator fetches fresh stream from providers
        currentTimeMs += 11L * 60L * 1000L
        val refreshedStream = coordinator.getEpisodeStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "zoro-1",
        )
        assertTrue(refreshedStream is AnimeServiceResult.Success)
        assertFalse((refreshedStream as AnimeServiceResult.Success).fromCache)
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

        val coordinator = FallbackAnimeStreamCoordinator(
            providers = emptyList(),
            streamCacheDao = db.animeStreamCacheDao(),
            moshi = moshi,
            clock = { currentTimeMs },
        )
        val repo = AnimeRepository(
            aniListService = AniListService(fakeAniListApi),
            streamCoordinator = coordinator,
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
