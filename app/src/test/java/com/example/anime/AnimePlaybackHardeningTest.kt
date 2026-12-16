package com.example.anime

import android.content.Context
import androidx.media3.common.C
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
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.data.local.OmniDatabase
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamQualityOption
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
    fun `unified StreamOrchestrator always resolves fresh anime urls without caching and fails over cleanly via excludeProviderIds`() =
        runTest {
            var anivexaCalls = 0
            var miruroRequestedEpNumber: Int? = null

            val passVerifier = object : StreamCandidateVerifier {
                override suspend fun verify(
                    streamUrl: String,
                    headers: Map<String, String>,
                    expectedDurationSeconds: Long?,
                    isLive: Boolean,
                ): StreamProbeResult = StreamProbeResult.Verified(
                    resolvedUrl = streamUrl,
                    detectedMimeType = "application/x-mpegURL",
                    latencyMs = 15L,
                )
            }

            val primaryProvider = object : MediaStreamProvider {
                override val providerId: String = "anivexa"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
                    anivexaCalls++
                    val token = "fresh-token-$anivexaCalls"
                    val url = "https://cdn.anivexa.example/$token/master.m3u8"
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = query.exactId,
                            source = query.source,
                            title = query.searchTitle,
                            streamUrl = url,
                            mimeType = "application/x-mpegURL",
                            durationSeconds = null,
                            isLive = false,
                            providerId = providerId,
                            episodeNumber = query.episodeNumber,
                            availableQualities = listOf(StreamQualityOption("1080p", 1080, url)),
                        ),
                    )
                }
            }

            val fallbackProvider = object : MediaStreamProvider {
                override val providerId: String = "miruro"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
                    kotlinx.coroutines.delay(40L)
                    miruroRequestedEpNumber = query.episodeNumber
                    val ep = query.episodeNumber ?: 1
                    val url = "https://cdn.miruro.example/ep$ep/master.m3u8"
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = query.exactId,
                            source = query.source,
                            title = query.searchTitle,
                            streamUrl = url,
                            mimeType = "application/x-mpegURL",
                            durationSeconds = null,
                            isLive = false,
                            providerId = providerId,
                            episodeNumber = ep,
                            availableQualities = listOf(StreamQualityOption("1080p", 1080, url)),
                        ),
                    )
                }
            }

            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(primaryProvider, fallbackProvider) },
                streamVerifier = passVerifier,
            )

            // 1. First resolution calls provider -> fresh token 1, fromCache = false
            val first = orchestrator.resolveStream(
                source = MediaSource.ANIME,
                exactId = "21",
                episodeNumber = 5,
                episodeId = "hianime-5",
                preferredAudioLanguage = AudioLanguagePreference.JAPANESE,
                anilistId = 21,
            )
            assertTrue(first is PlaybackResolutionResult.Success)
            val firstSuccess = (first as PlaybackResolutionResult.Success).playback
            assertFalse(firstSuccess.fromCache)
            assertEquals("https://cdn.anivexa.example/fresh-token-1/master.m3u8", firstSuccess.streamUrl)

            // 2. Second resolution also calls provider on demand -> fresh token 2, never stale cached token
            val second = orchestrator.resolveStream(
                source = MediaSource.ANIME,
                exactId = "21",
                episodeNumber = 5,
                episodeId = "hianime-5",
                preferredAudioLanguage = AudioLanguagePreference.JAPANESE,
                anilistId = 21,
            )
            assertTrue(second is PlaybackResolutionResult.Success)
            val secondSuccess = (second as PlaybackResolutionResult.Success).playback
            assertFalse(secondSuccess.fromCache)
            assertEquals("https://cdn.anivexa.example/fresh-token-2/master.m3u8", secondSuccess.streamUrl)
            assertEquals(2, anivexaCalls)

            // 3. Simulate mid-stream HTTP 403 -> record failure & resolve excluding failed provider -> clean failover to Miruro
            orchestrator.recordPlaybackFailure("anivexa", httpStatus = 403)
            val recoveredFallback = orchestrator.resolveStream(
                source = MediaSource.ANIME,
                exactId = "21",
                episodeNumber = 5,
                episodeId = "hianime-5",
                preferredAudioLanguage = AudioLanguagePreference.JAPANESE,
                forceRefresh = true,
                excludeProviderIds = setOf("anivexa"),
                anilistId = 21,
            )
            assertTrue(recoveredFallback is PlaybackResolutionResult.Success)
            val fbData = (recoveredFallback as PlaybackResolutionResult.Success).playback
            assertEquals("miruro", fbData.providerId)
            assertEquals(5, miruroRequestedEpNumber)
            assertEquals("https://cdn.miruro.example/ep5/master.m3u8", fbData.streamUrl)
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

            val resolvedTrackCalls = CopyOnWriteArrayList<Pair<AudioLanguagePreference, String>>()
            val fakeProvider = object : MediaStreamProvider {
                override val providerId: String = "anivexa"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
                    val epTag = query.episodeId?.takeIf { it.isNotBlank() } ?: "ep-${query.episodeNumber ?: 1}"
                    val langTag = query.preferredAudioLanguage.variantKey
                    resolvedTrackCalls.add(query.preferredAudioLanguage to epTag)
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = query.exactId,
                            source = query.source,
                            title = query.searchTitle,
                            streamUrl = "https://hls.example.com/$epTag-$langTag/master.m3u8",
                            mimeType = "application/x-mpegURL",
                            durationSeconds = null,
                            isLive = false,
                            providerId = providerId,
                            episodeNumber = query.episodeNumber,
                            headers = AnimeStreamHeaders(
                                referer = "https://cdn.example.com/embed/$epTag-$langTag",
                                cookie = "cf_clearance=token_$epTag-$langTag",
                            ),
                            externalSubtitles = listOf(
                                ExternalSubtitleTrack(
                                    url = "https://subs.example.com/en.vtt",
                                    mimeType = "text/vtt",
                                    language = "en",
                                    label = "English",
                                ),
                            ),
                            availableQualities = listOf(
                                StreamQualityOption(
                                    label = "1080p",
                                    resolutionHeight = 1080,
                                    streamUrl = "https://hls.example.com/$epTag-$langTag/master.m3u8",
                                ),
                            ),
                        ),
                    )
                }
            }

            val passVerifier = object : StreamCandidateVerifier {
                override suspend fun verify(
                    streamUrl: String,
                    headers: Map<String, String>,
                    expectedDurationSeconds: Long?,
                    isLive: Boolean,
                ): StreamProbeResult = StreamProbeResult.Verified(
                    resolvedUrl = streamUrl,
                    detectedMimeType = "application/x-mpegURL",
                    latencyMs = 15L,
                )
            }

            val repo = AnimeRepository(
                aniListService = AniListService(fakeAniListApi),
                streamOrchestrator = StreamOrchestrator(
                    providersSupplier = { listOf(fakeProvider) },
                    streamVerifier = passVerifier,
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
                "https://cdn.example.com/embed/hianime-3-sub-sub",
                viewModel.lastPreparedHeaders["Referer"],
            )
            assertEquals("cf_clearance=token_hianime-3-sub-sub", viewModel.lastPreparedHeaders["Cookie"])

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
            assertTrue(
                viewModel.lastPreparedHeaders["Referer"]?.endsWith("-dub-en") == true,
            )
            assertTrue(
                viewModel.lastPreparedHeaders["Cookie"]?.endsWith("-dub-en") == true,
            )
            assertTrue(resolvedTrackCalls.any { it.first == AudioLanguagePreference.ENGLISH })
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
