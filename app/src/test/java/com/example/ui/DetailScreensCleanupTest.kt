package com.example.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
import com.example.anime.data.remote.anilist.AniListExternalLinkDto
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListMediaDto
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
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
import com.example.data.remote.MissingTmdbKeyException
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.dto.ArchiveFileDto
import com.example.data.remote.dto.ArchiveItemMetadataDto
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.dto.TmdbCollectionDetailsDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbEpisodeDto
import com.example.data.remote.dto.TmdbGenreDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.remote.dto.TmdbProviderDto
import com.example.data.remote.dto.TmdbRegionProvidersDto
import com.example.data.remote.dto.TmdbSeasonDetailsDto
import com.example.data.remote.dto.TmdbSeasonSummaryDto
import com.example.data.remote.dto.TmdbVideoDto
import com.example.data.remote.dto.TmdbVideosResponseDto
import com.example.data.remote.dto.TmdbWatchProvidersResponseDto
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.TvEpisode
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.details.DetailsScreen
import com.example.ui.details.DetailsViewModel
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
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
class DetailScreensCleanupTest {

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
    fun `tmdb movie detail shows watch now primary cta and secondary trailer without external watch providers`() {
        val tmdbApi = buildFakeTmdbApi()
        val (catalogRepository, libraryRepository) = buildCatalogAndLibrary(tmdbApi = tmdbApi)
        val viewModel = DetailsViewModel(
            source = MediaSource.TMDB_MOVIE,
            exactId = "550",
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
        )
        var playedItem: MediaItem? = null

        composeTestRule.setContent {
            OmniStreamTheme {
                DetailsScreen(
                    viewModel = viewModel,
                    onBack = {},
                    onPlay = { playedItem = it },
                    onOpenSimilar = {},
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Interstellar Odyssey").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Watch Now").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_trailer_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_watchlist_button").assertIsDisplayed()

        // Clicking Watch Now launches the player for this exact movie
        composeTestRule.onNodeWithTag("details_play_button").performClick()
        composeTestRule.waitForIdle()
        assertNotNull(playedItem)
        assertEquals("550", playedItem?.exactId)

        // No Where to Watch / Watch On / JustWatch / external service redirects
        assertTextDoesNotExist("Where to Watch")
        assertTextDoesNotExist("Watch On")
        assertTextDoesNotExist("JustWatch")
        assertTextDoesNotExist("Netflix")
        assertTextDoesNotExist("Disney+")
    }

    @Test
    fun `tmdb tv series detail shows watch now secondary trailer and playable episodes without watch providers`() {
        val tmdbApi = buildFakeTmdbApi()
        val (catalogRepository, libraryRepository) = buildCatalogAndLibrary(tmdbApi = tmdbApi)
        val viewModel = DetailsViewModel(
            source = MediaSource.TMDB_TV,
            exactId = "1399",
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
        )
        val playedEpisodes = mutableListOf<Pair<MediaItem, TvEpisode>>()

        composeTestRule.setContent {
            OmniStreamTheme {
                DetailsScreen(
                    viewModel = viewModel,
                    onBack = {},
                    onPlay = {},
                    onPlayEpisode = { item, episode -> playedEpisodes.add(item to episode) },
                    onOpenSimilar = {},
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Chronicle of Stars").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Watch Now").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_trailer_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_watchlist_button").assertIsDisplayed()

        // Tapping Watch Now starts S1:E1
        composeTestRule.onNodeWithTag("details_play_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, playedEpisodes.size)
        assertEquals(1, playedEpisodes.first().second.seasonNumber)
        assertEquals(1, playedEpisodes.first().second.episodeNumber)

        // Scroll to seasons/episodes section and verify every episode row has Play and Watched controls
        composeTestRule.onNodeWithTag("details_content_list").performScrollToKey("details_tv_seasons")
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("tv_episode_play_s1_e1").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("details_tv_seasons_section").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tv_episode_s1_e1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tv_episode_play_s1_e1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tv_episode_watched_s1_e1").assertIsDisplayed()

        composeTestRule.onNodeWithTag("tv_episode_play_s1_e1").performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, playedEpisodes.size)
        assertEquals("First Contact", playedEpisodes.last().second.title)

        assertTextDoesNotExist("Where to Watch")
        assertTextDoesNotExist("Watch On")
        assertTextDoesNotExist("JustWatch")
        assertTextDoesNotExist("Netflix")
    }

    @Test
    fun `archive org and iptv org details keep in-app play button and have no external watch providers`() {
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
                    server = "ia800100.us.archive.org",
                    dir = "/items/$identifier",
                    metadata = ArchiveItemMetadataDto(
                        identifier = identifier,
                        title = "Charade",
                        description = "Public domain mystery classic.",
                        mediatype = "movies",
                        year = "1963",
                        runtime = "113:00",
                    ),
                    files = listOf(
                        ArchiveFileDto(
                            name = "charade_1963.mp4",
                            source = "original",
                            format = "MPEG4",
                            length = "6780",
                        ),
                    ),
                )
        }
        val iptvApi = object : IptvApi {
            override suspend fun getChannels(): List<IptvChannelDto> = listOf(
                IptvChannelDto(
                    id = "NASA.us",
                    name = "NASA TV",
                    country = "US",
                    categories = listOf("science"),
                    isNsfw = false,
                ),
            )

            override suspend fun getStreams(): List<IptvStreamDto> = listOf(
                IptvStreamDto(
                    channel = "NASA.us",
                    url = "https://ntv1.akamaized.net/hls/live/2014075/NASA-NTV1-HLS/master.m3u8",
                    status = "online",
                ),
            )
        }

        val (catalogRepository, libraryRepository) = buildCatalogAndLibrary(
            archiveApi = archiveApi,
            iptvApi = iptvApi,
        )

        val iptvViewModel = DetailsViewModel(
            source = MediaSource.IPTV_CHANNEL,
            exactId = "NASA.us",
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                DetailsScreen(
                    viewModel = iptvViewModel,
                    onBack = {},
                    onPlay = {},
                    onOpenSimilar = {},
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("NASA TV").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_watchlist_button").assertIsDisplayed()
        assertTextDoesNotExist("Where to Watch")
        assertTextDoesNotExist("JustWatch")
    }

    @Test
    fun `anime detail shows watch now secondary trailer my list and sub dub episodes without watch on links`() {
        val fakeAniListApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse =
                AniListPageGraphQlResponse()

            override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse =
                AniListDetailGraphQlResponse(
                    data = AniListDetailDataDto(
                        media = AniListMediaDto(
                            id = 154587,
                            title = AniListTitleDto(
                                english = "Frieren: Beyond Journey's End",
                                romaji = "Sousou no Frieren",
                            ),
                            coverImage = AniListCoverImageDto(large = "https://s4.anilist.co/file/cover.jpg"),
                            bannerImage = "https://s4.anilist.co/file/banner.jpg",
                            description = "After a ten-year quest, an elf mage reflects on humanity.",
                            genres = listOf("Adventure", "Drama", "Fantasy"),
                            averageScore = 91,
                            episodes = 28,
                            status = "FINISHED",
                            seasonYear = 2023,
                            format = "TV",
                            isAdult = false,
                            trailer = AniListTrailerDto(id = "Iwr1aLEDpe4", site = "youtube"),
                            studios = AniListStudioConnectionDto(
                                nodes = listOf(AniListStudioNodeDto(name = "Madhouse")),
                            ),
                            externalLinks = listOf(
                                AniListExternalLinkDto(
                                    id = 1,
                                    url = "https://www.crunchyroll.com/series/GG5H5XQX4",
                                    site = "Crunchyroll",
                                    type = "STREAMING",
                                ),
                                AniListExternalLinkDto(
                                    id = 2,
                                    url = "https://www.netflix.com/title/81726714",
                                    site = "Netflix",
                                    type = "STREAMING",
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
            anilistId = 154587,
            animeRepository = animeRepository,
        )
        val launched = mutableListOf<Triple<Int, AnimeEpisode, AnimeAudioTrack>>()

        composeTestRule.setContent {
            OmniStreamTheme {
                AnimeDetailScreen(
                    viewModel = viewModel,
                    onBack = {},
                    onPlayEpisode = { id, episode, track, _ ->
                        launched.add(Triple(id, episode, track))
                    },
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        // Primary Watch Now button + Secondary Watch Trailer button both visible
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Watch Now").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_watch_trailer_button").assertIsDisplayed()

        // Tapping Watch Now launches Episode 1 in SUB mode
        composeTestRule.onNodeWithTag("details_play_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, launched.size)
        assertEquals(154587, launched.first().first)
        assertEquals(1, launched.first().second.number)
        assertEquals(AnimeAudioTrack.SUB, launched.first().third)

        // Scroll to My List card and verify collection controls + "+1 Episode Watched" button
        composeTestRule.onNodeWithTag("anime_detail_list").performScrollToKey("anime_collection_controls")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("anime_increment_episode_button").assertIsDisplayed()

        // Scroll to Episodes section, toggle DUB, and click Episode 2 (metadata fallback 1..28)
        composeTestRule.onNodeWithTag("anime_detail_list").performScrollToKey("anime_episodes_section")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("anime_episodes_section").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_audio_sub").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_audio_dub").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_audio_dub").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("anime_episode_item_2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_episode_item_2").performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, launched.size)
        assertEquals(2, launched.last().second.number)
        assertEquals(AnimeAudioTrack.DUB, launched.last().third)

        // Scroll through the rest of the screen to verify no Watch On section exists anywhere
        composeTestRule.onNodeWithTag("anime_detail_list").performScrollToKey("anime_tags")
        composeTestRule.waitForIdle()

        // Watch On section and external streaming service links must be completely absent
        assertTagDoesNotExist("anime_watch_on_section")
        assertTextDoesNotExist("Watch On")
        assertTextDoesNotExist("Where to Watch")
        assertTextDoesNotExist("JustWatch")
        assertTextDoesNotExist("Crunchyroll")
        assertTextDoesNotExist("Netflix")
    }

    @Test
    fun `archive org movie detail keeps in-app play and download buttons with no external watch providers`() {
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
                    server = "ia800100.us.archive.org",
                    dir = "/items/$identifier",
                    metadata = ArchiveItemMetadataDto(
                        identifier = identifier,
                        title = "Charade",
                        description = "Public domain mystery classic.",
                        mediatype = "movies",
                        year = "1963",
                        runtime = "113:00",
                    ),
                    files = listOf(
                        ArchiveFileDto(
                            name = "charade_1963.mp4",
                            source = "original",
                            format = "MPEG4",
                            length = "6780",
                        ),
                    ),
                )
        }
        val (catalogRepository, libraryRepository) = buildCatalogAndLibrary(archiveApi = archiveApi)
        val archiveViewModel = DetailsViewModel(
            source = MediaSource.ARCHIVE_MOVIE,
            exactId = "charade_1963",
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                DetailsScreen(
                    viewModel = archiveViewModel,
                    onBack = {},
                    onPlay = {},
                    onOpenSimilar = {},
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("details_play_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Charade").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_play_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_download_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("details_watchlist_button").assertIsDisplayed()
        assertTextDoesNotExist("Where to Watch")
        assertTextDoesNotExist("JustWatch")
    }

    private fun assertTagDoesNotExist(tag: String) {
        val nodes = composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes()
        assertTrue("Expected node with tag '$tag' not to exist, but found ${nodes.size}", nodes.isEmpty())
    }

    private fun assertTextDoesNotExist(text: String) {
        val nodes = composeTestRule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes()
        assertTrue("Expected text '$text' not to appear in UI, but found ${nodes.size} nodes", nodes.isEmpty())
    }

    private fun buildCatalogAndLibrary(
        tmdbApi: TmdbApi = buildFakeTmdbApi(),
        archiveApi: ArchiveApi = object : ArchiveApi {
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
        },
        iptvApi: IptvApi = object : IptvApi {
            override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
            override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
        },
    ): Pair<CatalogRepository, LibraryRepository> {
        val playbackResolver = PlaybackResolver(archiveApi = archiveApi, iptvApi = iptvApi)
        val catalogRepository = CatalogRepository(
            tmdbApi = tmdbApi,
            archiveApi = archiveApi,
            iptvApi = iptvApi,
            catalogCacheDao = database.catalogCacheDao(),
            playbackResolver = playbackResolver,
        )
        val libraryRepository = LibraryRepository(
            watchlistDao = database.watchlistDao(),
            playbackHistoryDao = database.playbackHistoryDao(),
        )
        return catalogRepository to libraryRepository
    }

    private fun buildFakeTmdbApi(): TmdbApi = object : TmdbApi {
        override suspend fun getTrendingAll(includeAdult: Boolean, page: Int): TmdbPagedResponse =
            TmdbPagedResponse()

        override suspend fun getPopularMovies(includeAdult: Boolean, page: Int): TmdbPagedResponse =
            TmdbPagedResponse()

        override suspend fun searchMovies(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
            TmdbPagedResponse()

        override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
            TmdbPagedResponse()

        override suspend fun getMovieDetails(
            movieId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ): TmdbDetailsDto = TmdbDetailsDto(
            id = movieId,
            title = "Interstellar Odyssey",
            overview = "A deep space voyage to save humanity.",
            releaseDate = "2024-11-05",
            voteAverage = 8.6,
            runtime = 148,
            genres = listOf(TmdbGenreDto(878, "Sci-Fi"), TmdbGenreDto(18, "Drama")),
            videos = TmdbVideosResponseDto(
                results = listOf(
                    TmdbVideoDto(
                        key = "dQw4w9WgXcQ",
                        site = "YouTube",
                        type = "Trailer",
                        official = true,
                    ),
                ),
            ),
            watchProviders = TmdbWatchProvidersResponseDto(
                results = mapOf(
                    "US" to TmdbRegionProvidersDto(
                        link = "https://www.themoviedb.org/movie/550/watch",
                        flatrate = listOf(
                            TmdbProviderDto(8, "Netflix"),
                            TmdbProviderDto(337, "Disney+"),
                        ),
                    ),
                ),
            ),
        )

        override suspend fun getTvDetails(
            tvId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ): TmdbDetailsDto = TmdbDetailsDto(
            id = tvId,
            name = "Chronicle of Stars",
            overview = "An epic saga across distant galaxies.",
            firstAirDate = "2023-04-12",
            voteAverage = 8.9,
            numberOfSeasons = 1,
            numberOfEpisodes = 2,
            seasons = listOf(
                TmdbSeasonSummaryDto(
                    id = 101L,
                    name = "Season 1",
                    seasonNumber = 1,
                    episodeCount = 2,
                ),
            ),
            genres = listOf(TmdbGenreDto(10765, "Sci-Fi & Fantasy")),
            videos = TmdbVideosResponseDto(
                results = listOf(
                    TmdbVideoDto(
                        key = "abc123XYZ99",
                        site = "YouTube",
                        type = "Trailer",
                        official = true,
                    ),
                ),
            ),
            watchProviders = TmdbWatchProvidersResponseDto(
                results = mapOf(
                    "US" to TmdbRegionProvidersDto(
                        link = "https://www.themoviedb.org/tv/1399/watch",
                        flatrate = listOf(TmdbProviderDto(8, "Netflix")),
                    ),
                ),
            ),
        )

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

        override suspend fun getTvSeasonDetails(
            tvId: Long,
            seasonNumber: Int,
            includeAdult: Boolean,
        ): TmdbSeasonDetailsDto = TmdbSeasonDetailsDto(
            id = 101L,
            name = "Season 1",
            seasonNumber = seasonNumber,
            episodes = listOf(
                TmdbEpisodeDto(
                    id = 1001L,
                    name = "First Contact",
                    overview = "The crew detects an unusual beacon.",
                    episodeNumber = 1,
                    seasonNumber = seasonNumber,
                    runtime = 52,
                    airDate = "2023-04-12",
                    voteAverage = 8.5,
                ),
                TmdbEpisodeDto(
                    id = 1002L,
                    name = "Beyond the Horizon",
                    overview = "A jump into uncharted space.",
                    episodeNumber = 2,
                    seasonNumber = seasonNumber,
                    runtime = 49,
                    airDate = "2023-04-19",
                    voteAverage = 8.8,
                ),
            ),
        )

        override suspend fun getCollectionDetails(
            collectionId: Long,
            includeAdult: Boolean,
        ): TmdbCollectionDetailsDto = throw MissingTmdbKeyException()
    }
}
