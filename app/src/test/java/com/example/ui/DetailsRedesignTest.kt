package com.example.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse
import com.example.anime.data.remote.anilist.AniListCoverImageDto
import com.example.anime.data.remote.anilist.AniListDetailDataDto
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListMediaDto
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListRecommendationConnectionDto
import com.example.anime.data.remote.anilist.AniListRecommendationNodeDto
import com.example.anime.data.remote.anilist.AniListRecommendedMediaDto
import com.example.anime.data.remote.anilist.AniListRelatedMediaNodeDto
import com.example.anime.data.remote.anilist.AniListRelationConnectionDto
import com.example.anime.data.remote.anilist.AniListRelationEdgeDto
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.anilist.AniListStudioConnectionDto
import com.example.anime.data.remote.anilist.AniListStudioNodeDto
import com.example.anime.data.remote.anilist.AniListTitleDto
import com.example.anime.data.remote.anilist.AniListTrailerDto
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.ui.detail.AnimeDetailScreen
import com.example.anime.ui.detail.AnimeDetailViewModel
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.dto.TmdbCastDto
import com.example.data.remote.dto.TmdbCollectionDetailsDto
import com.example.data.remote.dto.TmdbContentRatingEntryDto
import com.example.data.remote.dto.TmdbContentRatingsResponseDto
import com.example.data.remote.dto.TmdbCreditsDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbEpisodeDto
import com.example.data.remote.dto.TmdbExternalIdsDto
import com.example.data.remote.dto.TmdbGenreDto
import com.example.data.remote.dto.TmdbImageAssetDto
import com.example.data.remote.dto.TmdbImagesDto
import com.example.data.remote.dto.TmdbMediaDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.remote.dto.TmdbSeasonDetailsDto
import com.example.data.remote.dto.TmdbSeasonSummaryDto
import com.example.data.remote.dto.TmdbVideoDto
import com.example.data.remote.dto.TmdbVideosResponseDto
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.data.repository.RecommendationRepository
import com.example.data.repository.RepoResult
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.details.DetailsScreen
import com.example.ui.details.DetailsViewModel
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DetailsRedesignTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: OmniDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `tv series detail renders hero controls, logo metadata, rate popup, season tabs, rich episodes, and more like this`() {
        val tmdbApi = buildRichTmdbApi()
        val (catalogRepository, libraryRepository, recommendationRepository) = buildRepositories(tmdbApi)

        val fetchedDetails = runBlocking {
            catalogRepository.getDetails(MediaSource.TMDB_TV, "1399")
        } as RepoResult.Success
        assertEquals("https://image.tmdb.org/t/p/w500/chronicle_logo.png", fetchedDetails.data.logoUrl)
        assertEquals("U/A 13+", fetchedDetails.data.ageRating)

        val viewModel = DetailsViewModel(
            source = MediaSource.TMDB_TV,
            exactId = "1399",
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
            recommendationRepository = recommendationRepository,
        )
        var clickedSimilar: MediaItem? = null

        composeTestRule.setContent {
            OmniStreamTheme {
                DetailsScreen(
                    viewModel = viewModel,
                    onBack = {},
                    onPlay = {},
                    onPlayEpisode = { _, _ -> },
                    onOpenSimilar = { clickedSimilar = it },
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        // 1. Floating top controls & hero poster
        composeTestRule.onNodeWithTag("details_back_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_top_bookmark_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_top_share_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_hero_poster").assertIsDisplayed()

        // 2. Metadata & genres (no fabricated 1080p, SUB/DUB, or audio toggle pills)
        composeTestRule.onNodeWithTag("details_metadata_row").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_genres_row").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("details_audio_quality_badges").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("details_episodes_audio_toggle").fetchSemanticsNodes().size)

        // 3. Streamlined action buttons + 4-icon bar (and NO permanent reaction clutter)
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_download_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_watchlist_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_trailer_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_share_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_rate_button").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithTag("reaction_pill_love").fetchSemanticsNodes().isEmpty(),
        )

        // Tapping Rate opens the popup sheet with Love/Like/Not for me
        composeTestRule.onNodeWithTag("details_rate_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("details_rate_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reaction_pill_love").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reaction_pill_love").performClick()
        composeTestRule.waitForIdle()

        // Dismiss sheet by pressing back via state isn't needed if we just verify state persisted
        composeTestRule.onNodeWithTag("details_content_list").performScrollToKey("details_synopsis_cast")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("details_availability_summary").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_synopsis_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_cast_line").assertIsDisplayed()

        // 5. Gradient Season tabs & Rich Episode Cards
        composeTestRule.onNodeWithTag("details_content_list").performScrollToKey("details_tv_seasons")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("season_tab_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("season_tab_2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tv_episode_s1_e1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tv_episode_download_s1_e1").assertIsDisplayed()

        // 6. More Like This carousel opens clicked title
        composeTestRule.onNodeWithTag("details_content_list").performScrollToKey("details_similar_carousel")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("details_similar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("more_like_this_${MediaSource.TMDB_TV.name}:2001").performClick()
        composeTestRule.waitForIdle()
        assertNotNull(clickedSimilar)
        assertEquals("2001", clickedSimilar?.exactId)
    }

    @Test
    fun `anime detail renders full-bleed hero, season pills, 100+ episode range tabs, and clickable more like this`() {
        val fakeAniListApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse =
                AniListPageGraphQlResponse()

            override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse =
                AniListDetailGraphQlResponse(
                    data = AniListDetailDataDto(
                        media = AniListMediaDto(
                            id = 21,
                            title = AniListTitleDto(english = "One Piece", romaji = "One Piece"),
                            coverImage = AniListCoverImageDto(large = "https://s4.anilist.co/cover_op.jpg"),
                            bannerImage = "https://s4.anilist.co/banner_op.jpg",
                            description = "Monkey D. Luffy sets sail across the Grand Line in search of the legendary treasure One Piece alongside his loyal crew of pirates, navigating storms, rivalries, and epic islands.",
                            genres = listOf("Action", "Adventure", "Fantasy"),
                            averageScore = 88,
                            episodes = 120,
                            duration = 24,
                            status = "RELEASING",
                            seasonYear = 1999,
                            format = "TV",
                            isAdult = false,
                            trailer = AniListTrailerDto(id = "S8_YwFLCh4U", site = "youtube"),
                            studios = AniListStudioConnectionDto(
                                nodes = listOf(AniListStudioNodeDto(name = "Toei Animation")),
                            ),
                            relations = AniListRelationConnectionDto(
                                edges = listOf(
                                    AniListRelationEdgeDto(
                                        relationType = "SEQUEL",
                                        node = AniListRelatedMediaNodeDto(
                                            id = 22,
                                            title = AniListTitleDto(english = "One Piece Season 2"),
                                            format = "TV",
                                            episodes = 48,
                                            seasonYear = 2002,
                                        ),
                                    ),
                                ),
                            ),
                            recommendations = AniListRecommendationConnectionDto(
                                nodes = listOf(
                                    AniListRecommendationNodeDto(
                                        mediaRecommendation = AniListRecommendedMediaDto(
                                            id = 1735,
                                            title = AniListTitleDto(english = "Naruto Shippuden"),
                                            coverImage = AniListCoverImageDto(large = "https://s4.anilist.co/naruto.jpg"),
                                            averageScore = 82,
                                            seasonYear = 2007,
                                            episodes = 500,
                                            format = "TV",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )

            override suspend fun queryAiringSchedule(
                request: AniListGraphQlRequest,
            ): AniListAiringScheduleGraphQlResponse = AniListAiringScheduleGraphQlResponse()
        }

        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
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
        val viewModel = AnimeDetailViewModel(
            anilistId = 21,
            animeRepository = animeRepository,
        )
        var openedRecommendationId: Int? = null

        composeTestRule.setContent {
            OmniStreamTheme {
                AnimeDetailScreen(
                    viewModel = viewModel,
                    onBack = {},
                    onPlayEpisode = { _, _, _, _ -> },
                    onSelectSeason = {},
                    onOpenRecommendedAnime = { openedRecommendationId = it },
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        // Floating controls + streamlined actions
        composeTestRule.onNodeWithTag("anime_detail_back_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_top_bookmark_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_top_share_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_download_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_rate_button").assertIsDisplayed()

        // Season pills + 100-episode range tabs (1-100, 101-120)
        composeTestRule.onNodeWithTag("anime_detail_list").performScrollToKey("anime_episodes_section")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("anime_season_tab_21").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_season_tab_22").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_episode_range_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_episode_range_1").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("anime_audio_sub").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("anime_audio_dub").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("anime_audio_hindi").fetchSemanticsNodes().size)

        // Scroll to More Like This and tap recommended anime
        composeTestRule.onNodeWithTag("anime_detail_list").performScrollToKey("anime_more_like_this")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("anime_similar").assertIsDisplayed()
        composeTestRule.onNodeWithText("Naruto Shippuden").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1735, openedRecommendationId)
    }

    private fun buildRepositories(
        tmdbApi: TmdbApi,
    ): Triple<CatalogRepository, LibraryRepository, RecommendationRepository> {
        val emptyArchive = object : ArchiveApi {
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
        val emptyIptv = object : IptvApi {
            override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
            override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
        }
        val playbackResolver = PlaybackResolver(archiveApi = emptyArchive, iptvApi = emptyIptv)
        val catalogRepo = CatalogRepository(
            tmdbApi = tmdbApi,
            archiveApi = emptyArchive,
            iptvApi = emptyIptv,
            catalogCacheDao = database.catalogCacheDao(),
            playbackResolver = playbackResolver,
        )
        val libraryRepo = LibraryRepository(
            watchlistDao = database.watchlistDao(),
            playbackHistoryDao = database.playbackHistoryDao(),
        )
        val recRepo = RecommendationRepository(
            telemetryDao = database.telemetryEventDao(),
            libraryRepository = libraryRepo,
            contentReactionDao = database.contentReactionDao(),
        )
        return Triple(catalogRepo, libraryRepo, recRepo)
    }

    private fun buildRichTmdbApi(): TmdbApi = object : TmdbApi {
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
        ): TmdbDetailsDto = TmdbDetailsDto(id = movieId, title = "Movie #$movieId")

        override suspend fun getTvDetails(
            tvId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ): TmdbDetailsDto = TmdbDetailsDto(
            id = tvId,
            name = "Chronicle of Stars",
            overview = "A sweeping sci-fi mystery following an explorer crew across three seasons of uncharted galaxies, hidden signals, and interstellar alliances that reshape human destiny forever.",
            posterPath = "/chronicle_poster.jpg",
            backdropPath = "/chronicle_backdrop.jpg",
            firstAirDate = "2023-05-12",
            voteAverage = 8.6,
            numberOfSeasons = 2,
            numberOfEpisodes = 20,
            genres = listOf(TmdbGenreDto(18, "Drama"), TmdbGenreDto(9648, "Mystery")),
            credits = TmdbCreditsDto(
                cast = listOf(
                    TmdbCastDto(1, "Aria Vance", "Captain"),
                    TmdbCastDto(2, "Liam Chen", "Navigator"),
                    TmdbCastDto(3, "Priya Rao", "Scientist"),
                ),
            ),
            seasons = listOf(
                TmdbSeasonSummaryDto(id = 101, name = "Season 1", seasonNumber = 1, episodeCount = 10),
                TmdbSeasonSummaryDto(id = 102, name = "Season 2", seasonNumber = 2, episodeCount = 10),
            ),
            similar = TmdbPagedResponse(
                results = listOf(
                    TmdbMediaDto(
                        id = 2001,
                        name = "Orbital Echoes",
                        posterPath = "/orbital.jpg",
                        voteAverage = 8.2,
                        firstAirDate = "2024-01-10",
                    ),
                ),
            ),
            externalIds = TmdbExternalIdsDto(imdbId = "tt9991399"),
            videos = TmdbVideosResponseDto(
                results = listOf(TmdbVideoDto(key = "dQw4w9WgXcQ", site = "YouTube", type = "Trailer", official = true)),
            ),
            images = TmdbImagesDto(
                logos = listOf(
                    TmdbImageAssetDto(filePath = "/chronicle_logo.png", iso6391 = "en", voteAverage = 5.4, width = 800),
                ),
            ),
            contentRatings = TmdbContentRatingsResponseDto(
                results = listOf(TmdbContentRatingEntryDto(iso31661 = "IN", rating = "U/A 13+")),
            ),
        )

        override suspend fun getTvSeasonDetails(
            tvId: Long,
            seasonNumber: Int,
            includeAdult: Boolean,
        ): TmdbSeasonDetailsDto = TmdbSeasonDetailsDto(
            id = 100L + seasonNumber,
            name = "Season $seasonNumber",
            seasonNumber = seasonNumber,
            episodes = listOf(
                TmdbEpisodeDto(
                    id = 1001L + seasonNumber,
                    name = "First Contact",
                    overview = "The expedition detects a mysterious harmonic transmission from beyond the nebula.",
                    episodeNumber = 1,
                    seasonNumber = seasonNumber,
                    runtime = 46,
                    airDate = "2023-05-12",
                    stillPath = "/ep1_still.jpg",
                ),
            ),
        )

        override suspend fun getCollectionDetails(collectionId: Long, includeAdult: Boolean): TmdbCollectionDetailsDto =
            TmdbCollectionDetailsDto(id = collectionId, name = "Saga")
    }
}
