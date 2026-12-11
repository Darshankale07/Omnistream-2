package com.example.ui

import android.content.Context
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.repository.AnimeRepository
import com.example.core.SecureSettingsStore
import com.example.data.local.OmniDatabase
import com.example.data.remote.MissingTmdbKeyException
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.dto.ArchiveFileDto
import com.example.data.remote.dto.ArchiveItemMetadataDto
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchBodyDto
import com.example.data.remote.dto.ArchiveSearchDocDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.details.DetailsScreen
import com.example.ui.details.DetailsViewModel
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeViewModel
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OmniStreamUiFlowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: OmniDatabase
    private lateinit var settingsStore: SecureSettingsStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsStore = SecureSettingsStore(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `home to details and back navigation flow`() {
        val archiveId = "night_of_the_living_dead"
        val movieTitle = "Night of the Living Dead"
        val mediaKey = MediaItem.buildMediaKey(MediaSource.ARCHIVE_MOVIE, archiveId)

        val archiveApi = object : ArchiveApi {
            override suspend fun searchMovies(
                query: String,
                fields: List<String>,
                sort: String,
                rows: Int,
                page: Int,
                output: String,
            ): ArchiveSearchResponseDto = ArchiveSearchResponseDto(
                response = ArchiveSearchBodyDto(
                    docs = listOf(
                        ArchiveSearchDocDto(
                            identifier = archiveId,
                            title = movieTitle,
                            description = "Classic public domain horror film.",
                            year = "1968",
                            runtime = "96:00",
                            mediatype = "movies",
                        ),
                    ),
                ),
            )

            override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto =
                ArchiveMetadataResponseDto(
                    server = "ia800100.us.archive.org",
                    dir = "/items/$identifier",
                    metadata = ArchiveItemMetadataDto(
                        identifier = identifier,
                        title = movieTitle,
                        description = "Classic public domain horror film restored in HD.",
                        mediatype = "movies",
                        year = "1968",
                        runtime = "96:00",
                    ),
                    files = listOf(
                        ArchiveFileDto(
                            name = "night_of_the_living_dead.mp4",
                            source = "derivative",
                            format = "h.264",
                            length = "5760",
                        ),
                    ),
                )
        }

        val (catalogRepository, libraryRepository, animeRepository) = buildRepositories(archiveApi)
        val homeViewModel = HomeViewModel(
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
            animeRepository = animeRepository,
            settingsStore = settingsStore,
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = "home") {
                    composable("home") {
                        HomeScreen(
                            viewModel = homeViewModel,
                            onItemClick = { item ->
                                navController.navigate("details/${item.source.name}/${item.exactId}")
                            },
                            onResumeMovie = {},
                            onResumeAnime = {},
                            onOpenSettings = {},
                        )
                    }
                    composable(
                        route = "details/{source}/{exactId}",
                        arguments = listOf(
                            navArgument("source") { type = NavType.StringType },
                            navArgument("exactId") { type = NavType.StringType },
                        ),
                    ) { backStackEntry ->
                        val source = MediaSource.valueOf(backStackEntry.arguments!!.getString("source")!!)
                        val exactId = backStackEntry.arguments!!.getString("exactId")!!
                        val detailsViewModel = remember(source, exactId) {
                            DetailsViewModel(
                                source = source,
                                exactId = exactId,
                                catalogRepository = catalogRepository,
                                libraryRepository = libraryRepository,
                            )
                        }
                        DetailsScreen(
                            viewModel = detailsViewModel,
                            onBack = { navController.popBackStack() },
                            onPlay = {},
                            onOpenSimilar = {},
                        )
                    }
                }
            }
        }

        val posterTag = "poster_card_$mediaKey"
        composeTestRule.onNodeWithTag("home_feed_list").performScrollToKey("section_free")
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag(posterTag).fetchSemanticsNodes().isNotEmpty()
        }

        // Home -> Details
        composeTestRule.onNodeWithTag(posterTag).assertIsDisplayed().performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("details_content_list").assertIsDisplayed()
        composeTestRule.onNodeWithText(movieTitle).assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()

        // Details -> Back -> Home
        composeTestRule.onNodeWithTag("details_back_button").assertIsDisplayed().performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("home_feed_list").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("home_feed_list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_feed_list").performScrollToKey("section_free")
        composeTestRule.onNodeWithTag(posterTag).assertIsDisplayed()
    }

    @Test
    fun `details error banner hides raw exception and retry loads content`() {
        val archiveId = "metropolis_1927"
        val movieTitle = "Metropolis"
        val attempts = AtomicInteger(0)

        val flakyArchiveApi = object : ArchiveApi {
            override suspend fun searchMovies(
                query: String,
                fields: List<String>,
                sort: String,
                rows: Int,
                page: Int,
                output: String,
            ): ArchiveSearchResponseDto = ArchiveSearchResponseDto()

            override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto {
                if (attempts.incrementAndGet() == 1) {
                    throw IOException("raw_socket_timeout_0xdeadbeef")
                }
                return ArchiveMetadataResponseDto(
                    server = "ia800100.us.archive.org",
                    dir = "/items/$identifier",
                    metadata = ArchiveItemMetadataDto(
                        identifier = identifier,
                        title = movieTitle,
                        description = "Landmark German expressionist science-fiction film.",
                        mediatype = "movies",
                        year = "1927",
                        runtime = "118:00",
                    ),
                    files = listOf(
                        ArchiveFileDto(
                            name = "metropolis.mp4",
                            source = "derivative",
                            format = "h.264",
                            length = "7080",
                        ),
                    ),
                )
            }
        }

        val (catalogRepository, libraryRepository, _) = buildRepositories(flakyArchiveApi)
        val detailsViewModel = DetailsViewModel(
            source = MediaSource.ARCHIVE_MOVIE,
            exactId = archiveId,
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                DetailsScreen(
                    viewModel = detailsViewModel,
                    onBack = {},
                    onPlay = {},
                    onOpenSimilar = {},
                )
            }
        }

        // First attempt fails -> friendly error banner with Retry appears, raw exception text is never exposed
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("friendly_error_banner").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("friendly_error_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("error_retry_button").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("raw_socket_timeout_0xdeadbeef", substring = true)
            .fetchSemanticsNodes()
            .let { nodes -> assert(nodes.isEmpty()) { "Raw error message should never be shown in UI" } }

        // Clicking Retry triggers second attempt -> Details content loads cleanly
        composeTestRule.onNodeWithTag("error_retry_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(movieTitle).assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("friendly_error_banner")
            .fetchSemanticsNodes()
            .let { nodes -> assert(nodes.isEmpty()) { "Error banner should clear after retry succeeds" } }
    }

    private fun buildRepositories(
        archiveApi: ArchiveApi,
    ): Triple<CatalogRepository, LibraryRepository, AnimeRepository> {
        val fakeTmdbApi = object : TmdbApi {
            override suspend fun getTrendingAll(includeAdult: Boolean, page: Int): TmdbPagedResponse =
                throw MissingTmdbKeyException()

            override suspend fun getPopularMovies(includeAdult: Boolean, page: Int): TmdbPagedResponse =
                throw MissingTmdbKeyException()

            override suspend fun searchMovies(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
                throw MissingTmdbKeyException()

            override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
                throw MissingTmdbKeyException()

            override suspend fun getMovieDetails(movieId: Long, appendToResponse: String, includeAdult: Boolean): TmdbDetailsDto =
                throw MissingTmdbKeyException()

            override suspend fun getTvDetails(tvId: Long, appendToResponse: String, includeAdult: Boolean): TmdbDetailsDto =
                throw MissingTmdbKeyException()

            override suspend fun discoverMovies(
                originalLanguage: String?,
                genres: String?,
                sortBy: String,
                includeAdult: Boolean,
                page: Int,
            ): TmdbPagedResponse = throw MissingTmdbKeyException()

            override suspend fun discoverTv(
                originalLanguage: String?,
                genres: String?,
                sortBy: String,
                includeAdult: Boolean,
                page: Int,
            ): TmdbPagedResponse = throw MissingTmdbKeyException()

            override suspend fun getTvSeasonDetails(
                tvId: Long,
                seasonNumber: Int,
                includeAdult: Boolean,
            ): com.example.data.remote.dto.TmdbSeasonDetailsDto = throw MissingTmdbKeyException()

            override suspend fun getCollectionDetails(
                collectionId: Long,
                includeAdult: Boolean,
            ): com.example.data.remote.dto.TmdbCollectionDetailsDto = throw MissingTmdbKeyException()
        }

        val fakeIptvApi = object : IptvApi {
            override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
            override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
        }

        val fakeAniListApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse =
                AniListPageGraphQlResponse()

            override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse =
                AniListDetailGraphQlResponse()

            override suspend fun queryAiringSchedule(
                request: AniListGraphQlRequest,
            ): com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse =
                com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse()
        }

        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val playbackResolver = PlaybackResolver(archiveApi = archiveApi, iptvApi = fakeIptvApi)
        val catalogRepository = CatalogRepository(
            tmdbApi = fakeTmdbApi,
            archiveApi = archiveApi,
            iptvApi = fakeIptvApi,
            catalogCacheDao = database.catalogCacheDao(),
            playbackResolver = playbackResolver,
        )
        val libraryRepository = LibraryRepository(
            watchlistDao = database.watchlistDao(),
            playbackHistoryDao = database.playbackHistoryDao(),
        )
        val animeRepository = AnimeRepository(
            aniListService = AniListService(fakeAniListApi),
            streamCoordinator = FallbackAnimeStreamCoordinator(
                providers = emptyList(),
                streamCacheDao = database.animeStreamCacheDao(),
                moshi = moshi,
            ),
            metadataCacheDao = database.animeMetadataCacheDao(),
            collectionDao = database.animeCollectionDao(),
        )

        return Triple(catalogRepository, libraryRepository, animeRepository)
    }
}
