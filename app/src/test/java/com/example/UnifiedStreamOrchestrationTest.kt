package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AniListDetailDataDto
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeServiceResult
import com.example.core.SecureSettingsStore
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.provider.HttpMediaStreamProvider
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.MovieBoxStreamProvider
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.prioritizeFailureReason
import com.example.data.remote.provider.raceWithGraceWindow
import com.example.data.repository.DeepMetadataHydrator
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.player.OttSwitchServerBottomSheet
import com.example.ui.player.PlayerSettingsMenu
import com.example.ui.player.PlayerSettingsPage
import com.example.ui.player.PlayerUiState
import com.example.ui.player.PlayerViewModel
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnifiedStreamOrchestrationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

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
    fun `Movies Series and Anime route through unified PlaybackResolver + StreamOrchestrator preserving full Anime cross-IDs`() =
        runBlocking {
            val capturedQueries = CopyOnWriteArrayList<StreamQuery>()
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

            val unifiedProvider = object : MediaStreamProvider {
                override val providerId: String = "unified_plugin"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

                override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
                    capturedQueries += query
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = query.exactId,
                            source = query.source,
                            title = query.searchTitle,
                            streamUrl = "https://cdn.unified.example/${query.source.name}/${query.exactId}/master.m3u8",
                            mimeType = "application/x-mpegURL",
                            durationSeconds = if (query.source == MediaSource.TMDB_MOVIE) 7200L else null,
                            isLive = false,
                            providerId = providerId,
                            seasonNumber = query.seasonNumber,
                            episodeNumber = query.episodeNumber,
                        ),
                    )
                }
            }

            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(unifiedProvider) },
                streamVerifier = passVerifier,
            )
            val resolver = PlaybackResolver(
                archiveApi = emptyArchiveApi(),
                iptvApi = emptyIptvApi(),
                streamOrchestrator = orchestrator,
            )

            // 1. Movie
            val movieRes = resolver.resolve(
                source = MediaSource.TMDB_MOVIE,
                exactId = "27205",
                title = "Inception",
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            )
            assertTrue(movieRes is PlaybackResolutionResult.Success)

            // 2. Series
            val seriesRes = resolver.resolve(
                source = MediaSource.TMDB_TV,
                exactId = "1396",
                seasonNumber = 2,
                episodeNumber = 5,
                title = "Breaking Bad",
                preferredAudioLanguage = AudioLanguagePreference.ENGLISH,
            )
            assertTrue(seriesRes is PlaybackResolutionResult.Success)

            // 3. Anime with mapped AniList 21 (One Piece -> MAL 21, IMDb tt0388629, TMDB 37854) and compound episodeId
            val animeRes = resolver.resolve(
                source = MediaSource.ANIME,
                exactId = "21",
                episodeNumber = 15,
                title = "One Piece",
                episodeId = "tt0388629:2:15",
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            )
            assertTrue(animeRes is PlaybackResolutionResult.Success)

            assertEquals(3, capturedQueries.size)
            val animeQuery = capturedQueries[2]
            assertEquals(MediaSource.ANIME, animeQuery.source)
            assertEquals(21, animeQuery.anilistId)
            assertEquals(21, animeQuery.malId)
            assertEquals("tt0388629", animeQuery.imdbId)
            assertEquals("37854", animeQuery.tmdbId)
            assertEquals(2, animeQuery.seasonNumber)
            assertEquals(15, animeQuery.episodeNumber)
            assertEquals("tt0388629:2:15", animeQuery.episodeId)
            assertEquals(AudioLanguagePreference.HINDI, animeQuery.preferredAudioLanguage)

            // Verify HttpMediaStreamProvider and MovieBoxStreamProvider reject unmapped raw AniList IDs cleanly
            val httpProvider = HttpMediaStreamProvider(
                httpClient = OkHttpClient(),
                moshi = moshi,
                baseUrlProvider = { "https://http.example.org" },
            )
            val movieBoxProvider = MovieBoxStreamProvider(
                httpClient = OkHttpClient(),
                moshi = moshi,
                baseUrlProvider = { "https://moviebox.example.org" },
            )
            val unmappedAnimeQuery = StreamQuery(
                exactId = "99999999",
                source = MediaSource.ANIME,
                anilistId = 99999999,
                seasonNumber = 1,
                episodeNumber = 1,
            )
            val httpGuard = httpProvider.resolveByQuery(unmappedAnimeQuery)
            val mbGuard = movieBoxProvider.resolveByQuery(unmappedAnimeQuery)
            assertTrue(httpGuard is PlaybackResolutionResult.Failure)
            assertEquals(PlaybackErrorReason.ID_MISMATCH, (httpGuard as PlaybackResolutionResult.Failure).reason)
            assertTrue(mbGuard is PlaybackResolutionResult.Failure)
            assertEquals(PlaybackErrorReason.ID_MISMATCH, (mbGuard as PlaybackResolutionResult.Failure).reason)
        }

    @Test
    fun `AnimeRepository getEpisodes falls back cleanly via DeepMetadataHydrator and knownEpisodeCount`() = runBlocking {
        val emptyAniListApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest) = AniListPageGraphQlResponse()
            override suspend fun queryDetail(request: AniListGraphQlRequest) = AniListDetailGraphQlResponse(
                data = AniListDetailDataDto(media = null),
            )

            override suspend fun queryAiringSchedule(
                request: AniListGraphQlRequest,
            ) = com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse()
        }
        val offlineHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(503)
                    .message("Offline test")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()
        val hydrator = DeepMetadataHydrator(
            httpClient = offlineHttpClient,
            moshi = moshi,
        )
        val orchestrator = StreamOrchestrator(providersSupplier = { emptyList() })
        val repo = AnimeRepository(
            aniListService = AniListService(emptyAniListApi),
            streamOrchestrator = orchestrator,
            metadataCacheDao = db.animeMetadataCacheDao(),
            collectionDao = db.animeCollectionDao(),
            deepMetadataHydrator = hydrator,
        )

        // One Piece (21) is present in AnimeIdMappingRepository with knownEpisodeCount even with offline Jikan/Kitsu
        val mappedFallback = repo.getEpisodes(anilistId = 21)
        assertTrue(mappedFallback is AnimeServiceResult.Success)
        val episodes = (mappedFallback as AnimeServiceResult.Success).data
        assertTrue(episodes.isNotEmpty())
        assertEquals(1, episodes.first().number)
        assertEquals("21:1:1", episodes.first().episodeId)
    }

    @Test
    fun `PlayerViewModel selectAudioVariant isolates Anime audio preference from MoviesSeries preference`() =
        runBlocking {
            val mainDispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(mainDispatcher)
            val settingsStore = SecureSettingsStore(context)
            try {
                settingsStore.saveMoviesSeriesAudioLanguage(AudioLanguagePreference.ENGLISH)
                settingsStore.saveAnimeAudioMode(AnimeAudioTrack.SUB)

                val animeVm = PlayerViewModel(
                    appContext = context,
                    mediaHttpClient = OkHttpClient(),
                    playbackResolver = null,
                    catalogRepository = null,
                    libraryRepository = null,
                    request = PlaybackRequest(
                        source = MediaSource.ANIME,
                        exactId = "21",
                        title = "One Piece",
                        episodeNumber = 1,
                        animeAudioTrack = AnimeAudioTrack.SUB,
                    ),
                    settingsStore = settingsStore,
                    moshi = moshi,
                    exoPlayerCreator = { null },
                    isNetworkAvailableProvider = { true },
                )
                val animePlayback = ResolvedPlayback(
                    exactId = "21",
                    source = MediaSource.ANIME,
                    title = "One Piece",
                    streamUrl = "https://cdn.example.org/op_sub.m3u8",
                    mimeType = "application/x-mpegURL",
                    durationSeconds = null,
                    isLive = false,
                    providerId = "anime_plugin",
                    activeAudioVariantId = "sub",
                )
                animeVm.applyResolvedPlayback(animePlayback, startPositionMs = 0L, playWhenReady = false)
                animeVm.selectAudioVariant(
                    StreamAudioVariant(
                        id = "hindi",
                        label = "Hindi",
                        languageCode = "hi",
                        streamUrl = "https://cdn.example.org/op_hindi.m3u8",
                    ),
                )
                for (attempt in 0 until 40) {
                    if (settingsStore.getAnimeAudioMode() == AnimeAudioTrack.HINDI) break
                    delay(25L)
                }

                // Anime track updated, Movie/Series preference untouched!
                assertEquals(AnimeAudioTrack.HINDI, settingsStore.getAnimeAudioMode())
                assertEquals(AnimeAudioTrack.HINDI, animeVm.uiState.value.animeAudioTrack)
                assertEquals(AudioLanguagePreference.ENGLISH, settingsStore.getMoviesSeriesAudioLanguage())

                // Now select Tamil on a Movie and confirm Anime preference remains untouched!
                val movieVm = PlayerViewModel(
                    appContext = context,
                    mediaHttpClient = OkHttpClient(),
                    playbackResolver = null,
                    catalogRepository = null,
                    libraryRepository = null,
                    request = PlaybackRequest(
                        source = MediaSource.TMDB_MOVIE,
                        exactId = "27205",
                        title = "Inception",
                    ),
                    settingsStore = settingsStore,
                    moshi = moshi,
                    exoPlayerCreator = { null },
                    isNetworkAvailableProvider = { true },
                )
                val moviePlayback = ResolvedPlayback(
                    exactId = "27205",
                    source = MediaSource.TMDB_MOVIE,
                    title = "Inception",
                    streamUrl = "https://cdn.example.org/inc_en.m3u8",
                    mimeType = "application/x-mpegURL",
                    durationSeconds = 8880L,
                    isLive = false,
                    providerId = "movie_plugin",
                    activeAudioVariantId = "en",
                )
                movieVm.applyResolvedPlayback(moviePlayback, startPositionMs = 0L, playWhenReady = false)
                movieVm.selectAudioVariant(
                    StreamAudioVariant(
                        id = "ta",
                        label = "Tamil",
                        languageCode = "ta",
                        streamUrl = "https://cdn.example.org/inc_ta.m3u8",
                    ),
                )
                for (attempt in 0 until 40) {
                    if (settingsStore.getMoviesSeriesAudioLanguage() == AudioLanguagePreference.TAMIL) break
                    delay(25L)
                }

                assertEquals(AudioLanguagePreference.TAMIL, settingsStore.getMoviesSeriesAudioLanguage())
                assertEquals(AnimeAudioTrack.HINDI, settingsStore.getAnimeAudioMode())
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `empty provider state never fabricates Server 1 2 3 mirrors in orchestrator or player UI`() = runBlocking {
        val emptyOrchestrator = StreamOrchestrator(providersSupplier = { emptyList() })
        val statuses = emptyOrchestrator.getServerStatuses(activeProviderId = null)
        assertTrue("Empty orchestrator must return empty server list", statuses.isEmpty())

        composeTestRule.setContent {
            OmniStreamTheme {
                OttSwitchServerBottomSheet(
                    activeProviderId = null,
                    serverStatuses = statuses,
                    availableServers = emptyList(),
                    connectingServerName = null,
                    onSelectServer = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("player_no_servers_empty").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithText("Server 1", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithText("HD Mirror", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithText("Backup", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `PlayerSettingsMenu server page handles empty servers cleanly without crashes or fake mirrors`() {
        composeTestRule.setContent {
            OmniStreamTheme {
                PlayerSettingsMenu(
                    state = PlayerUiState(
                        title = "Demo",
                        serverStatuses = emptyList(),
                        availableServers = emptyList(),
                    ),
                    isLandscapeDrawer = true,
                    initialPage = PlayerSettingsPage.SWITCH_SERVER,
                    audioChoices = emptyList(),
                    onSelectAutoQuality = {},
                    onSelectFallbackQuality = {},
                    onSelectEmbeddedVideoTrack = {},
                    onSelectProviderQuality = {},
                    onSelectAudio = {},
                    onDisableSubtitles = {},
                    onSelectEmbeddedSubtitle = {},
                    onOpenFullSubtitleStyleAndSync = {},
                    onSelectSpeed = {},
                    onSelectAspectRatio = {},
                    onSelectServer = { _, _ -> },
                    onSetDspEnabled = {},
                    onSelectDspPreset = {},
                    onSetDspBand = { _, _ -> },
                    onSetBassBoost = {},
                    onSetVolumeBoost = {},
                    onUpdateCalibration = { _, _, _ -> },
                    onResetCalibration = {},
                    onToggleAbRepeat = {},
                    onClearAbRepeat = {},
                    onSelectSleepTimer = {},
                    onToggleAudioOnly = {},
                    onCaptureScreenshot = {},
                    onLaunchExternalPlayer = {},
                    onOpenCastSettings = {},
                    onToggleLanCastBridge = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("player_settings_no_servers_empty").assertIsDisplayed()
        composeTestRule.onNodeWithText("No active streaming servers available.").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithText("Server 1", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `shared raceWithGraceWindow and prioritizeFailureReason propagate real failures cleanly`() = runBlocking {
        val rankedReasons = listOf(
            PlaybackErrorReason.NO_PLAYABLE_STREAM,
            PlaybackErrorReason.NETWORK_ERROR,
            PlaybackErrorReason.ANTI_BOT_OR_BLOCKED,
        )
        assertEquals(PlaybackErrorReason.ANTI_BOT_OR_BLOCKED, prioritizeFailureReason(rankedReasons))
        assertEquals(
            PlaybackErrorReason.NETWORK_ERROR,
            prioritizeFailureReason(listOf(PlaybackErrorReason.NO_PLAYABLE_STREAM, PlaybackErrorReason.NETWORK_ERROR)),
        )

        val raced = raceWithGraceWindow(
            items = listOf("fast", "slow", "blocked"),
            overallTimeoutMs = 2_000L,
            graceWindowMs = 60L,
            perItemTimeoutMs = 1_000L,
            hasSuccess = { it.startsWith("ok:") },
            worker = { item ->
                when (item) {
                    "fast" -> {
                        delay(10L)
                        "ok:fast"
                    }
                    "blocked" -> "err:blocked"
                    else -> {
                        delay(800L)
                        "ok:slow"
                    }
                }
            },
        )
        assertTrue(raced.contains("ok:fast"))
        assertTrue(raced.contains("err:blocked"))
        assertFalse("Slow winner beyond grace window should be cancelled cleanly", raced.contains("ok:slow"))
    }

    private fun emptyArchiveApi(): ArchiveApi = object : ArchiveApi {
        override suspend fun searchMovies(
            query: String,
            fields: List<String>,
            sort: String,
            rows: Int,
            page: Int,
            output: String,
        ) = ArchiveSearchResponseDto()

        override suspend fun getMetadata(identifier: String) = ArchiveMetadataResponseDto()
    }

    private fun emptyIptvApi(): IptvApi = object : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
        override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
    }
}
