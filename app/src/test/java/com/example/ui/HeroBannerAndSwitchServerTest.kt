package com.example.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.core.UrlSecurity
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.CinemetaApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.dto.ArchiveFileDto
import com.example.data.remote.dto.ArchiveItemMetadataDto
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.CinemetaCatalogResponseDto
import com.example.data.remote.dto.CinemetaMetaDto
import com.example.data.remote.dto.CinemetaMetaResponseDto
import com.example.data.remote.dto.CinemetaTrailerDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.dto.TmdbCollectionDetailsDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.remote.dto.TmdbSeasonDetailsDto
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderCircuitBreaker
import com.example.data.remote.provider.ServerHealthBadge
import com.example.data.remote.provider.ServerStatusItem
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.repository.CatalogRepository
import com.example.data.repository.CinemetaRepository
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.resolver.PlaybackResolver
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import com.example.ui.home.formatHeroBannerMetadata
import com.example.ui.player.OttOfficialTrailerPlayer
import com.example.ui.player.OttSwitchServerBottomSheet
import com.example.ui.player.PlayerViewModel
import com.example.ui.player.createHardenedTrailerWebViewClient
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeroBannerAndSwitchServerTest {

    @get:Rule
    val composeTestRule = createComposeRule()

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
    fun `hero banner metadata deduplicates year and formats year type and rating cleanly`() {
        val dupYearMovie = MediaItem(
            exactId = "tt9990001",
            source = MediaSource.CINEMETA_MOVIE,
            title = "Odyssey",
            year = "2026",
            subtitle = "2026 • Movie",
            rating = 8.7,
        )
        assertEquals("2026 • Movie • ★ 8.7", formatHeroBannerMetadata(dupYearMovie))

        val yearOnlySubtitle = MediaItem(
            exactId = "tt9990002",
            source = MediaSource.TMDB_MOVIE,
            title = "Solaris",
            year = "2026",
            subtitle = "2026",
            rating = 8.7,
        )
        assertEquals("2026 • Movie • ★ 8.7", formatHeroBannerMetadata(yearOnlySubtitle))

        val seriesFallback = MediaItem(
            exactId = "tt9990003",
            source = MediaSource.CINEMETA_SERIES,
            title = "Severance",
            year = "2025",
            subtitle = "",
            rating = 9.1,
        )
        assertEquals("2025 • Series • ★ 9.1", formatHeroBannerMetadata(seriesFallback))
    }

    @Test
    fun `parallel stream resolution picks fastest mirror hides unconfigured servers and switches cleanly`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val now = 1_000_000L
            val breaker = ProviderCircuitBreaker(clock = { now })
            val slowPrimaryFastNow = AtomicBoolean(false)

            val slowPrimary = object : MediaStreamProvider {
                override val providerId: String = "moviebox_primary"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                    resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

                override suspend fun resolveEpisodeStream(
                    tmdbId: Long,
                    seasonNumber: Int,
                    episodeNumber: Int,
                ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)

                override suspend fun resolveMovieByExactId(
                    exactId: String,
                    source: MediaSource,
                ): PlaybackResolutionResult {
                    if (!slowPrimaryFastNow.get()) {
                        delay(350L)
                    }
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = exactId,
                            source = source,
                            title = "Dune",
                            streamUrl = "https://cdn.primary.example/dune/master.m3u8",
                            mimeType = "application/x-mpegURL",
                            durationSeconds = 9300L,
                            isLive = false,
                            providerId = providerId,
                        ),
                    )
                }
            }

            val fastMirror = object : MediaStreamProvider {
                override val providerId: String = "hd_mirror_2"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                    resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

                override suspend fun resolveEpisodeStream(
                    tmdbId: Long,
                    seasonNumber: Int,
                    episodeNumber: Int,
                ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)

                override suspend fun resolveMovieByExactId(
                    exactId: String,
                    source: MediaSource,
                ): PlaybackResolutionResult {
                    delay(15L)
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = exactId,
                            source = source,
                            title = "Dune",
                            streamUrl = "https://cdn.mirror.example/dune/1080p.m3u8",
                            mimeType = "application/x-mpegURL",
                            durationSeconds = 9300L,
                            isLive = false,
                            providerId = providerId,
                        ),
                    )
                }
            }

            val unconfiguredPlaceholder = object : MediaStreamProvider {
                override val providerId: String = "stremio-unconfigured"
                override suspend fun isConfigured(): Boolean = false
                override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)

                override suspend fun resolveEpisodeStream(
                    tmdbId: Long,
                    seasonNumber: Int,
                    episodeNumber: Int,
                ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.PROVIDER_UNCONFIGURED)
            }

            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(slowPrimary, fastMirror, unconfiguredPlaceholder) },
                streamCacheDao = db.mediaStreamCacheDao(),
                moshi = moshi,
                circuitBreaker = breaker,
                clock = { now },
            )
            val resolver = PlaybackResolver(
                archiveApi = dummyArchiveApi(),
                iptvApi = dummyIptvApi(),
                streamOrchestrator = orchestrator,
            )

            val viewModel = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.CINEMETA_MOVIE,
                    exactId = "tt1160419",
                    title = "Dune",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )

            // Parallel racing automatically picks fastMirror without waiting on slowPrimary
            awaitCondition {
                !viewModel.uiState.value.isResolving &&
                    viewModel.uiState.value.providerId == "hd_mirror_2"
            }
            assertNull(viewModel.uiState.value.error)
            assertFalse(viewModel.uiState.value.isPlayingTrailer)

            // Unconfigured placeholder server is silently hidden; only clean user-friendly labels appear
            val statuses = viewModel.uiState.value.serverStatuses
            assertEquals(2, statuses.size)
            assertTrue(statuses.none { it.id == "stremio-unconfigured" })
            assertTrue(statuses.none { it.health.label.contains("Not Configured", ignoreCase = true) })
            assertEquals("Server 1 • Auto", statuses[0].displayName)
            assertEquals("Server 2 • HD Mirror", statuses[1].displayName)
            assertEquals(ServerHealthBadge.AVAILABLE, statuses[0].health)
            assertEquals(ServerHealthBadge.ACTIVE, statuses[1].health)

            // Tapping Server 1 switches cleanly to slowPrimary
            slowPrimaryFastNow.set(true)
            viewModel.switchServer(targetProviderId = "moviebox_primary", displayName = "Server 1 • Auto")
            awaitCondition {
                !viewModel.uiState.value.isResolving &&
                    viewModel.uiState.value.providerId == "moviebox_primary"
            }
            assertNull(viewModel.uiState.value.error)
            assertEquals(
                ServerHealthBadge.ACTIVE,
                viewModel.uiState.value.serverStatuses.first { it.id == "moviebox_primary" }.health,
            )
            assertEquals("Server 1 • Auto", viewModel.uiState.value.activeServerDisplayName)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `placeholder provider URLs are silently filtered out by UrlSecurity`() {
        assertNull(UrlSecurity.sanitizeConfiguredProviderUrlOrNull(""))
        assertNull(UrlSecurity.sanitizeConfiguredProviderUrlOrNull("https://your-moviebox-proxy.example.com"))
        assertNull(UrlSecurity.sanitizeConfiguredProviderUrlOrNull("https://placeholder.streaming.net/api"))
        assertNull(UrlSecurity.sanitizeConfiguredProviderUrlOrNull("https://stream.example.com/addon"))
        assertNull(UrlSecurity.sanitizeConfiguredProviderUrlOrNull("http://insecure.server.io"))
        assertEquals(
            "https://live.stream-mirror.net/api",
            UrlSecurity.sanitizeConfiguredProviderUrlOrNull("https://live.stream-mirror.net/api/"),
        )
    }

    @Test
    fun `watch now never silently redirects to YouTube trailer when zero full streams exist and shows offline error offline`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val emptyOrchestrator = StreamOrchestrator(
                providersSupplier = { emptyList() },
                streamCacheDao = db.mediaStreamCacheDao(),
                moshi = moshi,
            )
            val resolver = PlaybackResolver(
                archiveApi = dummyArchiveApi(),
                iptvApi = dummyIptvApi(),
                streamOrchestrator = emptyOrchestrator,
            )
            val cinemetaApi = object : CinemetaApi {
                override suspend fun getTopMovies(): CinemetaCatalogResponseDto = CinemetaCatalogResponseDto()
                override suspend fun getTopSeries(): CinemetaCatalogResponseDto = CinemetaCatalogResponseDto()
                override suspend fun searchCatalog(type: String, encodedQuery: String): CinemetaCatalogResponseDto =
                    CinemetaCatalogResponseDto()

                override suspend fun getMeta(type: String, imdbId: String): CinemetaMetaResponseDto =
                    CinemetaMetaResponseDto(
                        meta = CinemetaMetaDto(
                            id = imdbId,
                            type = type,
                            name = "Dune: Part Two",
                            trailers = listOf(
                                CinemetaTrailerDto(source = "Way9Dexny3w", type = "Trailer"),
                            ),
                        ),
                    )
            }
            val catalogRepo = CatalogRepository(
                tmdbApi = dummyTmdbApi(),
                archiveApi = dummyArchiveApi(),
                iptvApi = dummyIptvApi(),
                catalogCacheDao = db.catalogCacheDao(),
                playbackResolver = resolver,
                cinemetaRepository = CinemetaRepository(primaryApi = cinemetaApi),
            )

            // 1. Online with zero playable full streams -> MUST NOT silently play a YouTube trailer
            val onlineViewModel = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = catalogRepo,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.CINEMETA_MOVIE,
                    exactId = "tt15239678",
                    title = "Dune: Part Two",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )

            awaitCondition {
                !onlineViewModel.uiState.value.isResolving &&
                    onlineViewModel.uiState.value.error != null
            }
            assertEquals(FriendlyError.STREAM_UNVERIFIED, onlineViewModel.uiState.value.error)
            assertFalse(onlineViewModel.uiState.value.isOfflineError)
            assertFalse("Playing a title must never auto-redirect to a YouTube trailer", onlineViewModel.uiState.value.isPlayingTrailer)
            assertNull(onlineViewModel.uiState.value.fallbackTrailerYoutubeId)
            assertTrue(onlineViewModel.uiState.value.serverStatuses.none { it.health.label.contains("Not Configured", ignoreCase = true) })

            // 2. Offline device -> shows clean offline error state without trailer fallback
            val offlineViewModel = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = catalogRepo,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.CINEMETA_MOVIE,
                    exactId = "tt15239678",
                    title = "Dune: Part Two",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { false },
            )

            awaitCondition {
                !offlineViewModel.uiState.value.isResolving &&
                    offlineViewModel.uiState.value.isOfflineError
            }
            assertEquals(FriendlyError.NETWORK, offlineViewModel.uiState.value.error)
            assertFalse(offlineViewModel.uiState.value.isPlayingTrailer)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `switch server sheet UI displays clean servers with zero manual URL input or Not Configured text`() {
        var selectedServerId: String? = null
        var selectedServerName: String? = null
        val statuses = listOf(
            ServerStatusItem(
                id = "srv_1",
                displayName = "Server 1 • Auto",
                health = ServerHealthBadge.ACTIVE,
                isActive = true,
            ),
            ServerStatusItem(
                id = "srv_2",
                displayName = "Server 2 • HD Mirror",
                health = ServerHealthBadge.AVAILABLE,
            ),
            ServerStatusItem(
                id = "srv_3",
                displayName = "Server 3 • Backup",
                health = ServerHealthBadge.BUSY,
            ),
        )

        composeTestRule.setContent {
            MaterialTheme {
                OttSwitchServerBottomSheet(
                    activeProviderId = "srv_1",
                    serverStatuses = statuses,
                    availableServers = listOf("srv_1", "srv_2", "srv_3"),
                    connectingServerName = null,
                    onSelectServer = { id, name ->
                        selectedServerId = id
                        selectedServerName = name
                    },
                    onDismiss = {},
                )
            }
        }

        // Clean server names and simple status badges are shown
        composeTestRule.onNodeWithText("Server 1 • Auto").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server 2 • HD Mirror").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server 3 • Backup").assertIsDisplayed()
        composeTestRule.onNodeWithText("Active").assertIsDisplayed()
        composeTestRule.onNodeWithText("Available").assertIsDisplayed()
        composeTestRule.onNodeWithText("Busy").assertIsDisplayed()

        // Zero manual URL input boxes, Add & Test buttons, or "Not Configured" labels
        composeTestRule.onNodeWithText("Not Configured", substring = true, ignoreCase = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("manifest.json", substring = true, ignoreCase = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Add & Test", substring = true, ignoreCase = true).assertDoesNotExist()
        composeTestRule.onNodeWithTag("player_stremio_quick_add_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("player_stremio_quick_add_button").assertDoesNotExist()

        // Tapping Server 2 switches immediately
        composeTestRule.onNodeWithTag("player_server_option_srv_2").performClick()
        assertEquals("srv_2", selectedServerId)
        assertEquals("Server 2 • HD Mirror", selectedServerName)
    }

    @Test
    fun `official trailer fallback player UI displays subtle Playing Official Trailer pill with no error screen`() {
        var switchServerClicked = false
        composeTestRule.setContent {
            MaterialTheme {
                OttOfficialTrailerPlayer(
                    youtubeVideoId = "Way9Dexny3w",
                    title = "Dune: Part Two",
                    onBack = {},
                    onOpenSwitchServer = { switchServerClicked = true },
                )
            }
        }

        composeTestRule.onNodeWithTag("player_official_trailer_pill").assertIsDisplayed()
        composeTestRule.onNodeWithText("Playing Official Trailer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_stream_unavailable_card").assertDoesNotExist()
        composeTestRule.onNodeWithText("Not Configured", substring = true, ignoreCase = true).assertDoesNotExist()

        composeTestRule.onNodeWithTag("player_trailer_switch_server_button").performClick()
        assertTrue(switchServerClicked)
    }

    @Test
    fun `trailer webview client absorbs chromium renderer crash cleanly and never terminates host app`() {
        var rendererGoneCalled = false
        var reportedCrash = false
        val client = createHardenedTrailerWebViewClient(
            onRendererGone = { didCrash ->
                rendererGoneCalled = true
                reportedCrash = didCrash
            },
            onMainFrameLoadFailed = {},
        )
        val detail = object : RenderProcessGoneDetail() {
            override fun didCrash(): Boolean = true
            override fun rendererPriorityAtExit(): Int = WebView.RENDERER_PRIORITY_IMPORTANT
        }

        val handled = client.onRenderProcessGone(null, detail)
        assertTrue("onRenderProcessGone must return true so Android does not kill the app process", handled)
        assertTrue(rendererGoneCalled)
        assertTrue(reportedCrash)
    }

    @Test
    fun `archive org and iptv org play directly and expose clean Direct and Live TV server statuses`() = runTest {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val emptyOrchestrator = StreamOrchestrator(
                providersSupplier = { emptyList() },
                streamCacheDao = db.mediaStreamCacheDao(),
                moshi = moshi,
            )
            val archiveApi = object : ArchiveApi {
                override suspend fun searchMovies(
                    query: String,
                    fields: List<String>,
                    sort: String,
                    rows: Int,
                    page: Int,
                    output: String,
                ): ArchiveSearchResponseDto = ArchiveSearchResponseDto()

                override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto =
                    ArchiveMetadataResponseDto(
                        metadata = ArchiveItemMetadataDto(
                            identifier = identifier,
                            title = "Night of the Living Dead",
                            mediatype = "movies",
                            runtime = "5760",
                        ),
                        files = listOf(
                            ArchiveFileDto(
                                name = "night_of_the_living_dead.mp4",
                                length = "5760",
                                size = "720000000",
                            ),
                        ),
                    )
            }
            val iptvApi = object : IptvApi {
                override suspend fun getChannels(): List<IptvChannelDto> = listOf(
                    IptvChannelDto(id = "NASA.us", name = "NASA TV", isNsfw = false),
                )

                override suspend fun getStreams(): List<IptvStreamDto> = listOf(
                    IptvStreamDto(
                        channel = "NASA.us",
                        url = "https://ntv1.akamaized.net/hls/live/2014075/NASA-NTV1-HLS/master.m3u8",
                    ),
                )
            }

            val resolver = PlaybackResolver(
                archiveApi = archiveApi,
                iptvApi = iptvApi,
                streamOrchestrator = emptyOrchestrator,
            )

            val archiveRes = resolver.resolve(MediaSource.ARCHIVE_MOVIE, "night_of_the_living_dead")
            assertTrue(archiveRes is PlaybackResolutionResult.Success)
            assertTrue((archiveRes as PlaybackResolutionResult.Success).playback.streamUrl.startsWith("https://archive.org/download/"))

            val iptvRes = resolver.resolve(MediaSource.IPTV_CHANNEL, "NASA.us")
            assertTrue(iptvRes is PlaybackResolutionResult.Success)
            assertTrue((iptvRes as PlaybackResolutionResult.Success).playback.isLive)
            assertFalse(MediaSource.ARCHIVE_MOVIE.supportsStreamAdapter)
            assertFalse(MediaSource.IPTV_CHANNEL.supportsStreamAdapter)

            // Verify Archive.org ViewModel exposes clean "Archive.org Direct" status
            val archiveVm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "night_of_the_living_dead",
                    title = "Night of the Living Dead",
                ),
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )
            awaitCondition { !archiveVm.uiState.value.isResolving && archiveVm.uiState.value.serverStatuses.isNotEmpty() }
            assertNull(archiveVm.uiState.value.error)
            assertFalse(archiveVm.uiState.value.isPlayingTrailer)
            assertEquals("Archive.org Direct", archiveVm.uiState.value.serverStatuses.first().displayName)
            assertEquals(ServerHealthBadge.ACTIVE, archiveVm.uiState.value.serverStatuses.first().health)

            // Verify IPTV-org ViewModel exposes clean "Live TV" status
            val iptvVm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.IPTV_CHANNEL,
                    exactId = "NASA.us",
                    title = "NASA TV",
                ),
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )
            awaitCondition { !iptvVm.uiState.value.isResolving && iptvVm.uiState.value.serverStatuses.isNotEmpty() }
            assertNull(iptvVm.uiState.value.error)
            assertFalse(iptvVm.uiState.value.isPlayingTrailer)
            assertEquals("Live TV", iptvVm.uiState.value.serverStatuses.first().displayName)
            assertEquals(ServerHealthBadge.ACTIVE, iptvVm.uiState.value.serverStatuses.first().health)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun dummyTmdbApi() = object : TmdbApi {
        override suspend fun getTrendingAll(includeAdult: Boolean, page: Int): TmdbPagedResponse = TmdbPagedResponse()
        override suspend fun getPopularMovies(includeAdult: Boolean, page: Int): TmdbPagedResponse = TmdbPagedResponse()
        override suspend fun discoverMovies(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ): TmdbPagedResponse = TmdbPagedResponse()

        override suspend fun discoverTv(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ): TmdbPagedResponse = TmdbPagedResponse()

        override suspend fun searchMovies(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
            TmdbPagedResponse()

        override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
            TmdbPagedResponse()

        override suspend fun getMovieDetails(
            movieId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ): TmdbDetailsDto = TmdbDetailsDto(id = movieId, title = "Movie")

        override suspend fun getTvDetails(
            tvId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ): TmdbDetailsDto = TmdbDetailsDto(id = tvId, name = "Show")

        override suspend fun getTvSeasonDetails(
            tvId: Long,
            seasonNumber: Int,
            includeAdult: Boolean,
        ): TmdbSeasonDetailsDto = TmdbSeasonDetailsDto(seasonNumber = seasonNumber)

        override suspend fun getCollectionDetails(
            collectionId: Long,
            includeAdult: Boolean,
        ): TmdbCollectionDetailsDto = TmdbCollectionDetailsDto(id = collectionId, name = "Collection")
    }

    private fun dummyArchiveApi() = object : ArchiveApi {
        override suspend fun searchMovies(
            query: String,
            fields: List<String>,
            sort: String,
            rows: Int,
            page: Int,
            output: String,
        ): ArchiveSearchResponseDto = ArchiveSearchResponseDto()

        override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto =
            ArchiveMetadataResponseDto()
    }

    private fun dummyIptvApi() = object : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
        override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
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
