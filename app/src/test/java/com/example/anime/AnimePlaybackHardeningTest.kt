package com.example.anime

import android.content.Context
import androidx.media3.common.C
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.local.entity.AnimeStreamCacheEntity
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
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.data.local.OmniDatabase
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackRequest
import com.example.ui.player.PlayerViewModel
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnimePlaybackHardeningTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `anime data source builder propagates headers prioritizes English default subtitles and rejects CRLF injection`() {
        val stream = AnimeResolvedStream(
            anilistId = 1535,
            episodeNumber = 1,
            episodeId = "ep-1",
            audioTrack = AnimeAudioTrack.SUB,
            providerId = "cb_providers_animesalt",
            primaryUrl = "https://hls.example.com/ep1/master.m3u8",
            sources = listOf(AnimeStreamQualitySource("https://hls.example.com/ep1/master.m3u8", "1080p", true)),
            headers = AnimeStreamHeaders(
                referer = "https://cdn-origin.example.com/embed/",
                origin = "https://cdn-origin.example.com",
                userAgent = "CustomAnimePlayer/2.0",
            ),
            subtitles = listOf(
                AnimeSubtitleTrack(url = "https://subs.example.com/es.vtt", lang = "es", label = "Spanish"),
                AnimeSubtitleTrack(url = "https://subs.example.com/en.vtt", lang = "en", label = "English"),
            ),
        )

        val requestProps = AnimeHttpDataSourceBuilder.buildRequestHeaders(stream.headers)
        assertEquals("https://cdn-origin.example.com/embed/", requestProps["Referer"])
        assertEquals("https://cdn-origin.example.com", requestProps["Origin"])
        assertEquals("CustomAnimePlayer/2.0", requestProps["User-Agent"])

        val subtitleConfigs = AnimeHttpDataSourceBuilder.buildSubtitleConfigurations(stream.subtitles)
        assertEquals(2, subtitleConfigs.size)
        assertEquals(0, subtitleConfigs[0].selectionFlags)
        assertEquals(C.SELECTION_FLAG_DEFAULT, subtitleConfigs[1].selectionFlags)
        assertEquals("en", subtitleConfigs[1].language)
        assertEquals("English", subtitleConfigs[1].label)

        val unsafe = AnimeStreamHeaders.fromRawMap(
            mapOf(
                "Referer" to "http://insecure.example.com/",
                "Origin" to "https://evil.example.com\r\nX-Injected: true",
                "User-Agent" to "ValidAgent/1.0",
            ),
        )
        assertNull(unsafe.referer)
        assertNull(unsafe.origin)
        assertEquals("ValidAgent/1.0", unsafe.userAgent)
    }

    @Test
    fun `http 403 on cached stream invalidates cache retries same provider once and falls back to Miruro strictly by anilistId and episodeNumber`() =
        runTest {
            var anivexaCalls = 0
            var anivexaShouldFailOnFresh = false
            var miruroRequestedEpNumber: Int? = null

            val primaryProvider = object : AnimeStreamProvider {
                override val providerId: String = "anivexa"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun getEpisodes(
                    anilistId: Int,
                    audioTrack: AnimeAudioTrack,
                ): ProviderResult<List<AnimeEpisode>> = ProviderResult.Success(emptyList())

                override suspend fun getEpisodeStream(
                    anilistId: Int,
                    episodeNumber: Int,
                    episodeId: String,
                    audioTrack: AnimeAudioTrack,
                ): ProviderResult<AnimeResolvedStream> {
                    anivexaCalls++
                    if (anivexaShouldFailOnFresh) {
                        return ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)
                    }
                    val token = if (anivexaCalls == 1) "expired-token" else "fresh-token"
                    return ProviderResult.Success(
                        AnimeResolvedStream(
                            anilistId = anilistId,
                            episodeNumber = episodeNumber,
                            episodeId = episodeId,
                            audioTrack = audioTrack,
                            providerId = providerId,
                            primaryUrl = "https://cdn.anivexa.example/$token/master.m3u8",
                            sources = listOf(AnimeStreamQualitySource("https://cdn.anivexa.example/$token/master.m3u8")),
                        ),
                    )
                }

                override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult =
                    ProviderHealthResult(providerId, true, 10L, ProviderHealthStatus.CONNECTED)
            }

            val fallbackProvider = object : AnimeStreamProvider {
                override val providerId: String = "miruro"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun getEpisodes(
                    anilistId: Int,
                    audioTrack: AnimeAudioTrack,
                ): ProviderResult<List<AnimeEpisode>> = ProviderResult.Success(emptyList())

                override suspend fun getEpisodeStream(
                    anilistId: Int,
                    episodeNumber: Int,
                    episodeId: String,
                    audioTrack: AnimeAudioTrack,
                ): ProviderResult<AnimeResolvedStream> {
                    kotlinx.coroutines.delay(40L)
                    miruroRequestedEpNumber = episodeNumber
                    return ProviderResult.Success(
                        AnimeResolvedStream(
                            anilistId = anilistId,
                            episodeNumber = episodeNumber,
                            episodeId = "miruro-$anilistId-ep-$episodeNumber",
                            audioTrack = audioTrack,
                            providerId = providerId,
                            primaryUrl = "https://cdn.miruro.example/ep$episodeNumber/master.m3u8",
                            sources = listOf(
                                AnimeStreamQualitySource("https://cdn.miruro.example/ep$episodeNumber/master.m3u8"),
                            ),
                        ),
                    )
                }

                override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult =
                    ProviderHealthResult(providerId, true, 12L, ProviderHealthStatus.CONNECTED)
            }

            val coordinator = FallbackAnimeStreamCoordinator(
                providers = listOf(primaryProvider, fallbackProvider),
                streamCacheDao = db.animeStreamCacheDao(),
                moshi = moshi,
            )

            // 1. Seed Room cache with initial (expiring) stream
            val initial = coordinator.getEpisodeStream(
                anilistId = 21,
                episodeNumber = 5,
                episodeId = "hianime-5",
                audioTrack = AnimeAudioTrack.SUB,
            )
            assertTrue(initial is AnimeServiceResult.Success)
            assertEquals(
                "https://cdn.anivexa.example/expired-token/master.m3u8",
                (initial as AnimeServiceResult.Success).data.primaryUrl,
            )

            // Confirm cache hit before 403
            val cached = coordinator.getEpisodeStream(21, 5, "hianime-5", AnimeAudioTrack.SUB)
            assertTrue((cached as AnimeServiceResult.Success).fromCache)
            assertEquals(1, anivexaCalls)

            // 2. Simulate HTTP 403 on cached stream -> invalidates cache and re-fetches fresh URL from Anivexa once
            miruroRequestedEpNumber = null
            val recoveredSame = coordinator.recoverAfterPlaybackHttpError(
                anilistId = 21,
                episodeNumber = 5,
                episodeId = "hianime-5",
                audioTrack = AnimeAudioTrack.SUB,
                failedProviderId = "anivexa",
                wasFromCache = true,
                alreadyRetriedSameProvider = false,
            )
            assertTrue(recoveredSame is AnimeServiceResult.Success)
            assertEquals("anivexa", (recoveredSame as AnimeServiceResult.Success).data.providerId)
            assertEquals("https://cdn.anivexa.example/fresh-token/master.m3u8", recoveredSame.data.primaryUrl)
            assertEquals(2, anivexaCalls)
            assertNull(miruroRequestedEpNumber)

            // 3. Simulate fresh Anivexa URL also failing with 403 -> falls back to Miruro with exact episodeNumber=5
            anivexaShouldFailOnFresh = true
            val recoveredFallback = coordinator.recoverAfterPlaybackHttpError(
                anilistId = 21,
                episodeNumber = 5,
                episodeId = "hianime-5",
                audioTrack = AnimeAudioTrack.SUB,
                failedProviderId = "anivexa",
                wasFromCache = false,
                alreadyRetriedSameProvider = true,
            )
            assertTrue(recoveredFallback is AnimeServiceResult.Success)
            val fbData = (recoveredFallback as AnimeServiceResult.Success).data
            assertEquals("miruro", fbData.providerId)
            assertEquals(5, miruroRequestedEpNumber)
            assertEquals("https://cdn.miruro.example/ep5/master.m3u8", fbData.primaryUrl)
        }


    @Test
    fun `toggling SUB to DUB mid-episode preserves exact playback position and maps exact episodeNumber`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val fakeAniListApi = object : AniListGraphQlApi {
                override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse =
                    AniListPageGraphQlResponse(AniListPageDataDto(AniListPageDto(emptyList())))

                override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse =
                    AniListDetailGraphQlResponse(
                        AniListDetailDataDto(
                            AniListMediaDto(
                                id = 5114,
                                title = AniListTitleDto(english = "Fullmetal Alchemist: Brotherhood"),
                                episodes = 64,
                            ),
                        ),
                    )

                override suspend fun queryAiringSchedule(
                    request: AniListGraphQlRequest,
                ): com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse =
                    com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse()
            }

            val resolvedTrackCalls = CopyOnWriteArrayList<Pair<AnimeAudioTrack, String>>()
            val fakeProvider = object : AnimeStreamProvider {
                override val providerId: String = "anivexa"
                override suspend fun isConfigured(): Boolean = true

                override suspend fun getEpisodes(
                    anilistId: Int,
                    audioTrack: AnimeAudioTrack,
                ): ProviderResult<List<AnimeEpisode>> = ProviderResult.Success(
                    listOf(
                        AnimeEpisode(
                            episodeId = "hianime-3-${audioTrack.apiParam}",
                            number = 3,
                            title = "City of Heresy",
                        ),
                        AnimeEpisode(
                            episodeId = "hianime-4-${audioTrack.apiParam}",
                            number = 4,
                            title = "An Alchemist's Anguish",
                        ),
                    ),
                )

                override suspend fun getEpisodeStream(
                    anilistId: Int,
                    episodeNumber: Int,
                    episodeId: String,
                    audioTrack: AnimeAudioTrack,
                ): ProviderResult<AnimeResolvedStream> {
                    resolvedTrackCalls.add(audioTrack to episodeId)
                    return ProviderResult.Success(
                        AnimeResolvedStream(
                            anilistId = anilistId,
                            episodeNumber = episodeNumber,
                            episodeId = episodeId,
                            audioTrack = audioTrack,
                            providerId = providerId,
                            primaryUrl = "https://hls.example.com/$episodeId/master.m3u8",
                            sources = listOf(AnimeStreamQualitySource("https://hls.example.com/$episodeId/master.m3u8")),
                            headers = AnimeStreamHeaders(
                                referer = "https://cdn.example.com/embed/$episodeId",
                                cookie = "cf_clearance=token_$episodeId",
                            ),
                            subtitles = listOf(
                                AnimeSubtitleTrack(
                                    url = "https://subs.example.com/en.vtt",
                                    lang = "en",
                                    label = "English",
                                ),
                            ),
                        ),
                    )
                }

                override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult =
                    ProviderHealthResult(providerId, true, 15L, ProviderHealthStatus.CONNECTED)
            }

            val repo = AnimeRepository(
                aniListService = AniListService(fakeAniListApi),
                streamCoordinator = FallbackAnimeStreamCoordinator(
                    providers = listOf(fakeProvider),
                    streamCacheDao = db.animeStreamCacheDao(),
                    moshi = moshi,
                ),
                metadataCacheDao = db.animeMetadataCacheDao(),
                collectionDao = db.animeCollectionDao(),
            )

            val viewModel = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.ANIME,
                    exactId = "5114",
                    title = "Fullmetal Alchemist: Brotherhood",
                    episodeNumber = 3,
                    animeEpisodeId = "hianime-3-sub",
                    animeAudioTrack = AnimeAudioTrack.SUB,
                ),
                animeRepository = repo,
                exoPlayerCreator = { null },
            )

            awaitCondition { !viewModel.uiState.value.isResolving && viewModel.uiState.value.hasNextEpisode }

            assertEquals(AnimeAudioTrack.SUB, viewModel.uiState.value.animeAudioTrack)
            assertTrue(viewModel.uiState.value.hasNextEpisode)
            assertEquals(4, viewModel.uiState.value.nextEpisodeNumber)
            assertEquals(
                "https://cdn.example.com/embed/hianime-3-sub",
                viewModel.lastPreparedHeaders["Referer"],
            )
            assertEquals("cf_clearance=token_hianime-3-sub", viewModel.lastPreparedHeaders["Cookie"])

            // User scrubs/watches to 05:14 (314,000 ms) then switches SUB -> DUB mid-episode
            viewModel.seekTo(314_000L)
            assertEquals(314_000L, viewModel.uiState.value.currentPositionMs)

            viewModel.switchAnimeAudioTrack(AnimeAudioTrack.DUB)
            awaitCondition {
                viewModel.uiState.value.animeAudioTrack == AnimeAudioTrack.DUB && !viewModel.uiState.value.isResolving
            }

            assertEquals(AnimeAudioTrack.DUB, viewModel.uiState.value.animeAudioTrack)
            assertEquals(314_000L, viewModel.lastPreparedStartPositionMs)
            assertEquals(314_000L, viewModel.uiState.value.currentPositionMs)
            assertEquals(
                "https://cdn.example.com/embed/hianime-3-dub",
                viewModel.lastPreparedHeaders["Referer"],
            )
            assertEquals("cf_clearance=token_hianime-3-dub", viewModel.lastPreparedHeaders["Cookie"])
            assertTrue(resolvedTrackCalls.contains(AnimeAudioTrack.DUB to "hianime-3-dub"))
            assertFalse(viewModel.uiState.value.isResolving)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
