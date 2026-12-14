package com.example.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeItem
import com.example.data.local.OmniDatabase
import com.example.data.local.entity.NetworkResponseCacheEntity
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.dto.TmdbCollectionDetailsDto
import com.example.data.remote.dto.TmdbCreditsDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbEpisodeDto
import com.example.data.remote.dto.TmdbGenreDto
import com.example.data.remote.dto.TmdbMediaDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.remote.dto.TmdbSeasonDetailsDto
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.data.repository.RepoResult
import com.example.data.repository.SearchCategory
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.HomeSection
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackProgressCtaHelper
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvEpisodeProgress
import com.example.domain.model.TvSeasonSummary
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.home.HomeViewModel
import com.example.ui.library.LibraryViewModel
import com.example.ui.player.PlayerSettingsMenu
import com.example.ui.player.PlayerSettingsPage
import com.example.ui.player.PlayerUiState
import com.example.ui.theme.OmniStreamTheme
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerSettingsProgressAndCacheTest {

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

    // -------------------------------------------------------------------------
    // 1. JioHotstar-style Compact 2-Level Player Settings Menu & Picture Defaults
    // -------------------------------------------------------------------------
    @Test
    fun `compact 2-level PlayerSettingsMenu hides advanced controls on Level 1 and keeps neutral picture defaults in More Tools`() {
        var resetCalled = false
        val uiState = PlayerUiState(
            title = "Frieren: Ep 1",
            availableServers = emptyList(), // <= 1 mirror => Switch Server hidden
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                PlayerSettingsMenu(
                    state = uiState,
                    isLandscapeDrawer = true,
                    initialPage = PlayerSettingsPage.MAIN,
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
                    onResetCalibration = { resetCalled = true },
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

        // Level 1 shows clean single-line rows and hides Switch Server (<= 1 mirror)
        composeTestRule.onNodeWithTag("player_settings_landscape_overlay").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_settings_level1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_row_quality").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_row_audio_subtitles").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_row_speed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_row_screen_fit").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_advanced_toggle").assertIsDisplayed()
        assertTrue(
            "Switch Server should be hidden when <= 1 mirror is available",
            composeTestRule.onAllNodesWithTag("settings_row_switch_server").fetchSemanticsNodes().isEmpty(),
        )

        // Advanced controls & Sleep Timer must NOT appear on default view
        assertTrue(
            "Contrast slider must not be exposed on default view",
            composeTestRule.onAllNodesWithText("Contrast", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "Sleep Timer must not be exposed in settings popup",
            composeTestRule.onAllNodesWithText("Sleep Timer", substring = true).fetchSemanticsNodes().isEmpty(),
        )

        // Tap Quality to verify data usage hints (~1.5 GB/hr, ~700 MB/hr, ~350 MB/hr, ~180 MB/hr)
        composeTestRule.onNodeWithTag("settings_row_quality").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("player_settings_quality_page").assertIsDisplayed()
        composeTestRule.onNodeWithText("~1.5 GB/hr").assertIsDisplayed()
        composeTestRule.onNodeWithText("~700 MB/hr").assertIsDisplayed()
        composeTestRule.onNodeWithText("~350 MB/hr").assertIsDisplayed()
        composeTestRule.onNodeWithText("~180 MB/hr").assertIsDisplayed()

        // Navigate back to Level 1, then expand collapsed "Advanced" section
        composeTestRule.onNodeWithTag("player_settings_back_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_advanced_toggle").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_advanced_content").assertIsDisplayed()
        composeTestRule.onNodeWithTag("more_tools_audio_only").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("more_tools_eq_picture_toggle").performScrollTo().assertIsDisplayed()

        // Expand nested Audio EQ & Picture Tuning section and assert neutral defaults
        composeTestRule.onNodeWithTag("more_tools_eq_picture_toggle").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("more_tools_eq_picture_content").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Contrast").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("picture_tuning_contrast_value").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Saturation").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("picture_tuning_saturation_value").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Night Warmth").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("picture_tuning_night_warmth_value").performScrollTo().assertIsDisplayed()
        assertEquals(1.0f, uiState.videoCalibration.contrast, 0.001f)
        assertEquals(1.0f, uiState.videoCalibration.saturation, 0.001f)
        assertEquals(0.0f, uiState.videoCalibration.nightWarmth, 0.001f)

        // Verify Reset button callback
        composeTestRule.onNodeWithTag("picture_tuning_reset_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue("Picture tuning reset should invoke onResetCalibration", resetCalled)
    }

    // -------------------------------------------------------------------------
    // 2. Automatic Playback Progress, >= 85% Auto-Completion & CTA Calculation
    // -------------------------------------------------------------------------
    @Test
    fun `PlaybackProgressCtaHelper computes Watch Now, Resume with Xm left, and Play Ep X+1 accurately`() {
        // Movie: Unwatched -> Watch Now
        val movieUnwatched = PlaybackProgressCtaHelper.computeMovieCta(positionMs = 0L, durationMs = 7_200_000L)
        assertEquals("Watch Now", movieUnwatched.label)
        assertEquals(0f, movieUnwatched.progressFraction, 0.001f)

        // Movie: < 10s watched -> still Watch Now
        val movieTooEarly = PlaybackProgressCtaHelper.computeMovieCta(positionMs = 8_000L, durationMs = 7_200_000L)
        assertEquals("Watch Now", movieTooEarly.label)

        // Movie: 60 min into a 120 min movie -> Resume • 60m left, 50% progress
        val movieMid = PlaybackProgressCtaHelper.computeMovieCta(positionMs = 3_600_000L, durationMs = 7_200_000L)
        assertEquals("Resume • 60m left", movieMid.label)
        assertTrue(movieMid.isResume)
        assertEquals(0.5f, movieMid.progressFraction, 0.02f)

        // Movie: >= 85% watched -> auto-completed, returns to Watch Now
        val movieDone = PlaybackProgressCtaHelper.computeMovieCta(positionMs = 6_200_000L, durationMs = 7_200_000L)
        assertEquals("Watch Now", movieDone.label)
        assertFalse(movieDone.isResume)

        // Series: Unwatched -> Watch Ep 1
        val seasons = listOf(TvSeasonSummary(1, "Season 1", 10), TvSeasonSummary(2, "Season 2", 8))
        val seriesUnwatched = PlaybackProgressCtaHelper.computeSeriesCta(emptyMap(), seasons)
        assertEquals("Watch Ep 1", seriesUnwatched.label)
        assertEquals(1, seriesUnwatched.targetSeason)
        assertEquals(1, seriesUnwatched.targetEpisode)

        // Series: 20m into 45m S1 E3 -> Resume S1 E3 • 25m left
        val s1e3InProgress = TvEpisodeProgress(
            episodeKey = TvEpisodeProgress.buildEpisodeKey("CINEMETA_SERIES:tt1234567", 1, 3),
            mediaKey = "CINEMETA_SERIES:tt1234567",
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Turning Point",
            positionMs = 20L * 60_000L,
            durationMs = 45L * 60_000L,
            watched = false,
            updatedAt = 2000L,
        )
        val seriesResume = PlaybackProgressCtaHelper.computeSeriesCta(
            episodeProgress = mapOf((1 to 3) to s1e3InProgress),
            seasons = seasons,
        )
        assertEquals("Resume S1 E3 • 25m left", seriesResume.label)
        assertEquals(1, seriesResume.targetSeason)
        assertEquals(3, seriesResume.targetEpisode)
        assertTrue(seriesResume.progressFraction > 0.4f)

        // Series: S1 E3 reaches >= 85% -> Play S1 E4
        val s1e3Completed = s1e3InProgress.copy(positionMs = 40L * 60_000L, watched = true, updatedAt = 3000L)
        val seriesNext = PlaybackProgressCtaHelper.computeSeriesCta(
            episodeProgress = mapOf((1 to 3) to s1e3Completed),
            seasons = seasons,
        )
        assertEquals("Play S1 E4", seriesNext.label)
        assertEquals(1, seriesNext.targetSeason)
        assertEquals(4, seriesNext.targetEpisode)

        // Anime: Unwatched -> Watch Ep 1; In progress Ep 2 -> Resume Ep 2 • 14m left; Done Ep 2 -> Play Ep 3
        val animeUnwatched = PlaybackProgressCtaHelper.computeAnimeCta(emptyMap(), totalEpisodes = 12)
        assertEquals("Watch Ep 1", animeUnwatched.label)

        val ep2InProgress = TvEpisodeProgress(
            episodeKey = TvEpisodeProgress.buildEpisodeKey("ANIME:154587", 1, 2),
            mediaKey = "ANIME:154587",
            seasonNumber = 1,
            episodeNumber = 2,
            episodeTitle = "Episode 2",
            positionMs = 10L * 60_000L,
            durationMs = 24L * 60_000L,
            watched = false,
            updatedAt = 5000L,
        )
        val animeResume = PlaybackProgressCtaHelper.computeAnimeCta(mapOf(2 to ep2InProgress), totalEpisodes = 12)
        assertEquals("Resume Ep 2 • 14m left", animeResume.label)
        assertEquals(2, animeResume.targetEpisode)

        val ep2Done = ep2InProgress.copy(positionMs = 21L * 60_000L, watched = true, updatedAt = 6000L)
        val animeNext = PlaybackProgressCtaHelper.computeAnimeCta(mapOf(2 to ep2Done), totalEpisodes = 12)
        assertEquals("Play Ep 3", animeNext.label)
        assertEquals(3, animeNext.targetEpisode)
    }

    // -------------------------------------------------------------------------
    // 3. Watchlist Isolation: Playing / Seeking / Completing NEVER adds to My List
    // -------------------------------------------------------------------------
    @Test
    fun `playing seeking and completing Movie Series and Anime never adds to My List unless explicitly toggled`() = runTest {
        val libraryRepository = LibraryRepository(
            watchlistDao = database.watchlistDao(),
            playbackHistoryDao = database.playbackHistoryDao(),
            mediaCollectionDao = database.mediaCollectionDao(),
            episodeProgressDao = database.episodeProgressDao(),
        )
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val animeRepository = AnimeRepository(
            aniListService = AniListService(emptyAniListApi()),
            streamCoordinator = FallbackAnimeStreamCoordinator(
                providers = emptyList(),
                streamCacheDao = database.animeStreamCacheDao(),
                moshi = moshi,
            ),
            metadataCacheDao = database.animeMetadataCacheDao(),
            collectionDao = database.animeCollectionDao(),
            playbackHistoryDao = database.playbackHistoryDao(),
            episodeProgressDao = database.episodeProgressDao(),
        )

        val movie = MediaItem(
            exactId = "tt1375666",
            source = MediaSource.CINEMETA_MOVIE,
            title = "Inception",
        )
        val series = MediaItem(
            exactId = "tt0903747",
            source = MediaSource.CINEMETA_SERIES,
            title = "Breaking Bad",
        )
        val anime = AnimeItem(
            anilistId = 154587,
            title = "Frieren: Beyond Journey's End",
            episodeCount = 28,
        )

        // 1) Play & seek Movie (50%) -> Continue Watching has it; My List stays EMPTY
        libraryRepository.savePlaybackProgress(
            item = movie,
            positionMs = 3_600_000L,
            durationMs = 7_200_000L,
        )
        // Complete Movie (>= 85%) -> auto-hides from Continue Watching; My List still EMPTY
        libraryRepository.savePlaybackProgress(
            item = movie,
            positionMs = 6_500_000L,
            durationMs = 7_200_000L,
        )

        // 2) Play & complete Series S1 E1 (>= 85%) -> auto-advances Continue Watching to S1 E2; My List still EMPTY
        libraryRepository.savePlaybackProgress(
            item = series,
            positionMs = 2_600_000L,
            durationMs = 3_000_000L,
            seasonNumber = 1,
            episodeNumber = 1,
            episodeTitle = "Pilot",
            nextSeasonNumber = 1,
            nextEpisodeNumber = 2,
        )

        // 3) Play & complete Anime Ep 1 (>= 85%) -> auto-advances Continue Watching to Ep 2; My List still EMPTY
        animeRepository.recordEpisodeProgress(
            item = anime,
            episodeNumber = 1,
            episodeId = "hianime-1",
            positionMs = 1_300_000L,
            durationMs = 1_440_000L,
            episodeTitle = "The Journey's End",
            nextEpisodeId = "hianime-2",
        )

        // Verify STRICT Watchlist / My List isolation across all 3 tables + LibraryViewModel
        assertEquals(0, database.watchlistDao().observeAll().first().size)
        assertEquals(0, database.mediaCollectionDao().observeAll().first().size)
        assertEquals(0, database.animeCollectionDao().observeAll().first().size)

        val libraryVm = LibraryViewModel(
            libraryRepository = libraryRepository,
            animeRepository = animeRepository,
        )
        val initialEntries = libraryVm.uiState.first().entries
        assertEquals("My List must remain empty after playback", 0, initialEntries.size)

        // Verify Continue Watching reflects completed movie hidden & series/anime auto-advanced
        val continueRows = database.playbackHistoryDao().observeContinueWatching().first()
        assertFalse("Completed movie must auto-hide from Continue Watching", continueRows.any { it.exactId == "tt1375666" })
        val seriesRow = continueRows.firstOrNull { it.exactId == "tt0903747" }
        assertNotNull("Series should remain in Continue Watching with next episode", seriesRow)
        assertEquals(1, seriesRow!!.seasonNumber)
        assertEquals(2, seriesRow.episodeNumber)
        val animeRow = continueRows.firstOrNull { it.exactId == "154587" }
        assertNotNull("Anime should remain in Continue Watching with next episode", animeRow)
        assertEquals(2, animeRow!!.episodeNumber)

        // Verify episode_progress marked S1 E1 and Anime Ep 1 watched automatically
        val seriesEpProgress = libraryRepository.observeEpisodeProgress(MediaSource.CINEMETA_SERIES, "tt0903747").first()
        assertTrue(seriesEpProgress[1 to 1]?.watched == true)
        val animeEpProgress = animeRepository.observeEpisodeProgress(154587).first()
        assertTrue(animeEpProgress[1]?.watched == true)

        // 4) Explicitly tap "+ My List" -> now items appear in My List, and toggling off removes them
        assertTrue(libraryRepository.toggleWatchlist(movie))
        assertTrue(animeRepository.toggleWatchlist(anime))
        assertEquals(1, database.watchlistDao().observeAll().first().size)
        assertEquals(1, database.animeCollectionDao().observeAll().first().size)

        assertFalse(libraryRepository.toggleWatchlist(movie))
        assertFalse(animeRepository.toggleWatchlist(anime))
        assertEquals(0, database.watchlistDao().observeAll().first().size)
        assertEquals(0, database.animeCollectionDao().observeAll().first().size)
    }

    // -------------------------------------------------------------------------
    // 4. Room MIGRATION_10_11 & Comprehensive Offline Network Response Caching
    // -------------------------------------------------------------------------
    @Test
    fun `Room MIGRATION_10_11 preserves existing rows and CatalogRepository hydrates Home and details offline from Room cache`() = runTest {
        val dbName = "migration_10_11_cache_test.db"
        context.deleteDatabase(dbName)

        // Build a v10 database by running migrations 1 -> 10 on base v1 schema
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(10) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `cached_catalog` (
                                    `section` TEXT NOT NULL, `mediaKey` TEXT NOT NULL, `exactId` TEXT NOT NULL,
                                    `source` TEXT NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL,
                                    `overview` TEXT NOT NULL, `posterUrl` TEXT, `backdropUrl` TEXT,
                                    `year` TEXT, `rating` REAL, `durationSeconds` INTEGER,
                                    `sortOrder` INTEGER NOT NULL, `cachedAt` INTEGER NOT NULL,
                                    PRIMARY KEY(`section`, `mediaKey`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS `index_cached_catalog_section_sortOrder` ON `cached_catalog` (`section`, `sortOrder`)",
                            )
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `watchlist` (
                                    `mediaKey` TEXT NOT NULL, `exactId` TEXT NOT NULL, `source` TEXT NOT NULL,
                                    `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, `overview` TEXT NOT NULL,
                                    `posterUrl` TEXT, `backdropUrl` TEXT, `year` TEXT, `rating` REAL,
                                    `durationSeconds` INTEGER, `addedAt` INTEGER NOT NULL,
                                    PRIMARY KEY(`mediaKey`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `playback_history` (
                                    `mediaKey` TEXT NOT NULL, `exactId` TEXT NOT NULL, `source` TEXT NOT NULL,
                                    `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, `posterUrl` TEXT,
                                    `backdropUrl` TEXT, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL,
                                    `isLive` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `lastWatchedAt` INTEGER NOT NULL,
                                    PRIMARY KEY(`mediaKey`)
                                )
                                """.trimIndent(),
                            )
                            OmniDatabase.MIGRATION_1_2.migrate(db)
                            OmniDatabase.MIGRATION_2_3.migrate(db)
                            OmniDatabase.MIGRATION_3_4.migrate(db)
                            OmniDatabase.MIGRATION_4_5.migrate(db)
                            OmniDatabase.MIGRATION_5_6.migrate(db)
                            OmniDatabase.MIGRATION_6_7.migrate(db)
                            OmniDatabase.MIGRATION_7_8.migrate(db)
                            OmniDatabase.MIGRATION_8_9.migrate(db)
                            OmniDatabase.MIGRATION_9_10.migrate(db)
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.use { v10Db ->
            v10Db.execSQL(
                """
                INSERT INTO `playback_history` (
                    `mediaKey`, `exactId`, `source`, `title`, `subtitle`,
                    `posterUrl`, `backdropUrl`, `positionMs`, `durationMs`,
                    `isLive`, `completed`, `lastWatchedAt`
                ) VALUES (
                    'CINEMETA_MOVIE:tt999', 'tt999', 'CINEMETA_MOVIE', 'Preserved Film', '2024',
                    NULL, NULL, 900000, 3600000, 0, 0, 123456
                )
                """.trimIndent(),
            )
        }
        helper.close()

        // Migrate non-destructively to v11
        val migratedDb = Room.databaseBuilder(context, OmniDatabase::class.java, dbName)
            .addMigrations(
                OmniDatabase.MIGRATION_1_2,
                OmniDatabase.MIGRATION_2_3,
                OmniDatabase.MIGRATION_3_4,
                OmniDatabase.MIGRATION_4_5,
                OmniDatabase.MIGRATION_5_6,
                OmniDatabase.MIGRATION_6_7,
                OmniDatabase.MIGRATION_7_8,
                OmniDatabase.MIGRATION_8_9,
                OmniDatabase.MIGRATION_9_10,
                OmniDatabase.MIGRATION_10_11,
                OmniDatabase.MIGRATION_11_12,
            )
            .allowMainThreadQueries()
            .build()

        try {
            // 1) Existing playback_history row survived with new nullable episode columns
            val restored = migratedDb.playbackHistoryDao().getByMediaKey("CINEMETA_MOVIE:tt999")
            assertNotNull("Existing playback_history row must survive MIGRATION_10_11", restored)
            assertEquals("Preserved Film", restored!!.title)
            assertEquals(900_000L, restored.positionMs)

            // 2) network_response_cache table is live and writable
            migratedDb.networkResponseCacheDao().upsert(
                NetworkResponseCacheEntity(
                    cacheKey = "test:ping",
                    category = "TEST",
                    payloadJson = """{"ok":true}""",
                    cachedAt = 1000L,
                    expiresAt = 9_999_999_999_999L,
                ),
            )
            assertNotNull(migratedDb.networkResponseCacheDao().getByKey("test:ping"))

            // 3) Online CatalogRepository populates Room cache for Home, regional rows, Details, Seasons, Discover, Search
            val onlineTmdb = fakeOnlineTmdbApi()
            val onlineRepo = CatalogRepository(
                tmdbApi = onlineTmdb,
                archiveApi = emptyArchiveApi(),
                iptvApi = emptyIptvApi(),
                catalogCacheDao = migratedDb.catalogCacheDao(),
                playbackResolver = PlaybackResolver(emptyArchiveApi(), emptyIptvApi()),
                networkResponseCacheDao = migratedDb.networkResponseCacheDao(),
            )

            // Cache Home Trending + Regional Hindi row + Movie Details + Season Episodes + Discover + Search
            val trendingItem = MediaItem(
                exactId = "550",
                source = MediaSource.TMDB_MOVIE,
                title = "Fight Club",
                year = "1999",
            )
            val hindiItem = MediaItem(
                exactId = "888",
                source = MediaSource.TMDB_MOVIE,
                title = "3 Idiots",
                year = "2009",
                originalLanguage = "hi",
            )
            onlineRepo.cacheSectionByKey(HomeSection.TRENDING.name, listOf(trendingItem))
            onlineRepo.cacheSectionByKey(HomeViewModel.REGIONAL_KEY_HINDI, listOf(hindiItem))

            val onlineDetails = onlineRepo.getDetails(MediaSource.TMDB_MOVIE, "550")
            assertTrue("Online details should succeed", onlineDetails is RepoResult.Success)
            val onlineSeason = onlineRepo.getSeasonEpisodes(MediaSource.TMDB_TV, "1396", 1)
            assertTrue("Online season episodes should succeed", onlineSeason is RepoResult.Success)
            val onlineDiscover = onlineRepo.discoverByFilters(
                category = SearchCategory.MOVIES,
                language = LanguageFilterOption.HINDI,
                genre = GenreFilterOption.ALL,
            )
            assertTrue("Online discover should succeed", onlineDiscover is RepoResult.Success)
            val onlineSearch = onlineRepo.search(SearchCategory.MOVIES, "Fight")
            assertTrue("Online search should succeed", onlineSearch is RepoResult.Success)

            // 4) Switch to completely OFFLINE CatalogRepository (every network call throws IOException)
            val offlineRepo = CatalogRepository(
                tmdbApi = failingTmdbApi(),
                archiveApi = failingArchiveApi(),
                iptvApi = failingIptvApi(),
                catalogCacheDao = migratedDb.catalogCacheDao(),
                playbackResolver = PlaybackResolver(failingArchiveApi(), failingIptvApi()),
                networkResponseCacheDao = migratedDb.networkResponseCacheDao(),
            )

            // Verify instant offline hydration from Room for Details, Seasons, Discover, Search & Regional Home rows
            val offlineDetails = offlineRepo.getDetails(MediaSource.TMDB_MOVIE, "550")
            assertTrue("Offline details must hydrate from Room cache", offlineDetails is RepoResult.Success)
            assertEquals("Fight Club", (offlineDetails as RepoResult.Success).data.item.title)

            val offlineSeason = offlineRepo.getSeasonEpisodes(MediaSource.TMDB_TV, "1396", 1)
            assertTrue("Offline season episodes must hydrate from Room cache", offlineSeason is RepoResult.Success)
            assertEquals("Pilot", (offlineSeason as RepoResult.Success).data.first().title)

            val offlineDiscover = offlineRepo.discoverByFilters(
                category = SearchCategory.MOVIES,
                language = LanguageFilterOption.HINDI,
                genre = GenreFilterOption.ALL,
            )
            assertTrue("Offline discover must hydrate from Room cache", offlineDiscover is RepoResult.Success)
            assertEquals("3 Idiots", (offlineDiscover as RepoResult.Success).data.first().title)

            val offlineSearch = offlineRepo.search(SearchCategory.MOVIES, "Fight")
            assertTrue("Offline search must hydrate from Room cache", offlineSearch is RepoResult.Success)
            assertEquals("Fight Club", (offlineSearch as RepoResult.Success).data.first().title)

            val cachedTrending = offlineRepo.observeHomeSection(HomeSection.TRENDING).first()
            val cachedHindi = offlineRepo.observeCachedSectionKey(HomeViewModel.REGIONAL_KEY_HINDI).first()
            assertEquals("Fight Club", cachedTrending.first().title)
            assertEquals("3 Idiots", cachedHindi.first().title)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    private fun emptyAniListApi(): AniListGraphQlApi = object : AniListGraphQlApi {
        override suspend fun queryPage(request: AniListGraphQlRequest) = AniListPageGraphQlResponse()
        override suspend fun queryDetail(request: AniListGraphQlRequest) = AniListDetailGraphQlResponse()
        override suspend fun queryAiringSchedule(request: AniListGraphQlRequest) = AniListAiringScheduleGraphQlResponse()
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

    private fun failingArchiveApi(): ArchiveApi = object : ArchiveApi {
        override suspend fun searchMovies(
            query: String,
            fields: List<String>,
            sort: String,
            rows: Int,
            page: Int,
            output: String,
        ): ArchiveSearchResponseDto = throw IOException("Offline")

        override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto = throw IOException("Offline")
    }

    private fun failingIptvApi(): IptvApi = object : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = throw IOException("Offline")
        override suspend fun getStreams(): List<IptvStreamDto> = throw IOException("Offline")
    }

    private fun fakeOnlineTmdbApi(): TmdbApi = object : TmdbApi {
        override suspend fun getTrendingAll(includeAdult: Boolean, page: Int) = TmdbPagedResponse()
        override suspend fun getPopularMovies(includeAdult: Boolean, page: Int) = TmdbPagedResponse()
        override suspend fun discoverMovies(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ) = TmdbPagedResponse(
            results = listOf(
                TmdbMediaDto(
                    id = 888,
                    title = "3 Idiots",
                    overview = "Two friends search for their long lost companion.",
                    releaseDate = "2009-12-25",
                    voteAverage = 8.4,
                    originalLanguage = "hi",
                ),
            ),
        )

        override suspend fun discoverTv(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ) = TmdbPagedResponse()

        override suspend fun searchMovies(query: String, includeAdult: Boolean, page: Int) =
            TmdbPagedResponse(
                results = listOf(
                    TmdbMediaDto(
                        id = 550,
                        title = "Fight Club",
                        overview = "An insomniac office worker forms an underground club.",
                        releaseDate = "1999-10-15",
                        voteAverage = 8.4,
                    ),
                ),
            )

        override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int) = TmdbPagedResponse()
        override suspend fun getMovieDetails(
            movieId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ) = TmdbDetailsDto(
            id = movieId,
            title = "Fight Club",
            overview = "An insomniac office worker forms an underground club.",
            releaseDate = "1999-10-15",
            voteAverage = 8.4,
            runtime = 139,
            genres = listOf(TmdbGenreDto(18, "Drama")),
            credits = TmdbCreditsDto(),
        )

        override suspend fun getTvDetails(
            tvId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ) = TmdbDetailsDto(id = tvId, name = "Show")

        override suspend fun getTvSeasonDetails(
            tvId: Long,
            seasonNumber: Int,
            includeAdult: Boolean,
        ) = TmdbSeasonDetailsDto(
            seasonNumber = seasonNumber,
            episodes = listOf(
                TmdbEpisodeDto(
                    episodeNumber = 1,
                    seasonNumber = seasonNumber,
                    name = "Pilot",
                    overview = "The beginning.",
                    runtime = 58,
                ),
            ),
        )

        override suspend fun getCollectionDetails(collectionId: Long, includeAdult: Boolean): TmdbCollectionDetailsDto =
            throw IOException("Unused")
    }

    private fun failingTmdbApi(): TmdbApi = object : TmdbApi {
        override suspend fun getTrendingAll(includeAdult: Boolean, page: Int): TmdbPagedResponse = throw IOException("Offline")
        override suspend fun getPopularMovies(includeAdult: Boolean, page: Int): TmdbPagedResponse = throw IOException("Offline")
        override suspend fun discoverMovies(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ): TmdbPagedResponse = throw IOException("Offline")

        override suspend fun discoverTv(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ): TmdbPagedResponse = throw IOException("Offline")

        override suspend fun searchMovies(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse = throw IOException("Offline")
        override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse = throw IOException("Offline")
        override suspend fun getMovieDetails(movieId: Long, appendToResponse: String, includeAdult: Boolean): TmdbDetailsDto = throw IOException("Offline")
        override suspend fun getTvDetails(tvId: Long, appendToResponse: String, includeAdult: Boolean): TmdbDetailsDto = throw IOException("Offline")
        override suspend fun getTvSeasonDetails(tvId: Long, seasonNumber: Int, includeAdult: Boolean): TmdbSeasonDetailsDto = throw IOException("Offline")
        override suspend fun getCollectionDetails(collectionId: Long, includeAdult: Boolean): TmdbCollectionDetailsDto = throw IOException("Offline")
    }
}
