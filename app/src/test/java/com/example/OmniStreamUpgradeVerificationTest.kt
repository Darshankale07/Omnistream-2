package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse
import com.example.anime.data.remote.anilist.AniListDetailDataDto
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListMediaDto
import com.example.anime.data.remote.anilist.AniListNextAiringEpisodeDto
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListRelatedMediaNodeDto
import com.example.anime.data.remote.anilist.AniListRelationConnectionDto
import com.example.anime.data.remote.anilist.AniListRelationEdgeDto
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.anilist.AniListTitleDto
import com.example.anime.data.remote.provider.MultiProviderJsonParser
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.ui.detail.computeAnimeEpisodeRangePageSize
import com.example.core.BackendWarmupManager
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.remote.subtitles.SkipSegment
import com.example.data.remote.subtitles.SkipSegmentType
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.TvEpisode
import com.example.ui.player.OttAudioChoice
import com.example.ui.player.PlayerControlsOverlay
import com.example.ui.player.PlayerSettingsCatalog
import com.example.ui.player.PlayerSettingsMenu
import com.example.ui.player.PlayerSettingsPage
import com.example.ui.player.PlayerUiState
import com.example.ui.player.formatPlayerHeaderTitle
import com.example.ui.player.shouldShowNextEpisodePill
import com.example.ui.player.shouldShowSkipIntroPill
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OmniStreamUpgradeVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    // -------------------------------------------------------------------------
    // 1. Backend Cold-Start Pre-Warm & 4-Minute Keep-Alive Spacing
    // -------------------------------------------------------------------------
    @Test
    fun `BackendWarmupManager pings health endpoint immediately on launch and throttles within keep-alive window`() = runTest {
        val hitUrls = mutableListOf<String>()
        var nowMs = 1_000_000L
        val client = fakeHttpClient { url ->
            hitUrls += url
            200 to """{"status":"ok"}"""
        }

        val warmup = BackendWarmupManager(
            httpClient = client,
            baseUrlsProvider = { listOf("https://anivexa-api-wd1r.onrender.com/") },
            clock = { nowMs },
        )

        // First ping fires immediately
        warmup.pingAllIfDue(force = true)
        assertEquals(listOf("https://anivexa-api-wd1r.onrender.com/health"), hitUrls)

        // Within 15s (non-forced) -> throttled by DEFAULT_MIN_PING_SPACING_MS
        nowMs += 15_000L
        warmup.pingAllIfDue(force = false)
        assertEquals(1, hitUrls.size)

        // After 4 minutes -> keep-alive ping fires cleanly
        nowMs += BackendWarmupManager.DEFAULT_KEEP_ALIVE_INTERVAL_MS
        warmup.pingAllIfDue(force = false)
        assertEquals(2, hitUrls.size)
    }

    // -------------------------------------------------------------------------
    // 2. AniList Multi-Season Relations & Removal of 12-Episode Cap (>1,000 eps)
    // -------------------------------------------------------------------------
    @Test
    fun `AniListService parses ongoing airedEpisodeCount beyond 12 episodes and builds chronological relatedSeasons`() = runTest {
        val api = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest) = AniListPageGraphQlResponse()
            override suspend fun queryAiringSchedule(request: AniListGraphQlRequest) = AniListAiringScheduleGraphQlResponse()
            override suspend fun queryDetail(request: AniListGraphQlRequest) = AniListDetailGraphQlResponse(
                data = AniListDetailDataDto(
                    media = AniListMediaDto(
                        id = 21,
                        title = AniListTitleDto(romaji = "ONE PIECE", english = "One Piece"),
                        episodes = null, // Ongoing anime returns null total episodes
                        nextAiringEpisode = AniListNextAiringEpisodeDto(episode = 1123, airingAt = 1_900_000_000L),
                        status = "RELEASING",
                        seasonYear = 1999,
                        format = "TV",
                        relations = AniListRelationConnectionDto(
                            edges = listOf(
                                AniListRelationEdgeDto(
                                    relationType = "SEQUEL",
                                    node = AniListRelatedMediaNodeDto(
                                        id = 22,
                                        title = AniListTitleDto(english = "One Piece Season 2"),
                                        episodes = 24,
                                        seasonYear = 2025,
                                        format = "TV",
                                    ),
                                ),
                                AniListRelationEdgeDto(
                                    relationType = "PREQUEL",
                                    node = AniListRelatedMediaNodeDto(
                                        id = 20,
                                        title = AniListTitleDto(english = "One Piece Prologue"),
                                        episodes = 12,
                                        seasonYear = 1998,
                                        format = "TV",
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }

        val result = AniListService(api).fetchAnimeDetails(21)
        assertTrue(result is AnimeServiceResult.Success)
        val item = (result as AnimeServiceResult.Success).data
        assertEquals("Ongoing anime must derive airedEpisodeCount from nextAiringEpisode - 1", 1122, item.airedEpisodeCount)
        assertEquals("Related seasons should include prequel, current, and sequel in order", 3, item.relatedSeasons.size)
        assertEquals(20, item.relatedSeasons[0].anilistId)
        assertEquals(21, item.relatedSeasons[1].anilistId)
        assertTrue(item.relatedSeasons[1].isCurrent)
        assertEquals(22, item.relatedSeasons[2].anilistId)

        // Episode range tabs automatically switch to 100-episode chunks (1-100, 101-200...) for >100 episodes
        assertEquals(100, computeAnimeEpisodeRangePageSize(1122))
        assertEquals(24, computeAnimeEpisodeRangePageSize(24))
    }

    // -------------------------------------------------------------------------
    // 3. Hindi Dub Parsing & Unified Audio Language Detection
    // -------------------------------------------------------------------------
    @Test
    fun `MultiProviderJsonParser and StremioAddonProvider detect Hindi Dub alongside English and Japanese`() = runTest {
        val rawAnimeEpisodesJson = """
            {
              "providers": {
                "hianime": {
                  "hindi": [
                    { "number": 1, "episodeId": "ep-1-hi", "title": "Romance Dawn" },
                    { "number": 2, "episodeId": "ep-2-hi", "title": "Enter Zoro" }
                  ]
                }
              }
            }
        """.trimIndent()

        val parser = MultiProviderJsonParser(moshi)
        val buckets = parser.parseMultiProviderEpisodes(rawAnimeEpisodesJson, AnimeAudioTrack.HINDI)
        assertEquals(1, buckets.size)
        val parsed = buckets.first().episodes
        assertEquals(2, parsed.size)
        assertTrue("Episode 1 from hindi bucket should flag Hindi Dub availability", parsed[0].hasHindiDub)
        assertTrue("Episode 2 from hindi bucket should flag Hindi Dub availability", parsed[1].hasHindiDub)

        val stremioClient = fakeHttpClient { _ ->
            200 to """
                {
                  "streams": [
                    {
                      "name": "Dual Audio 1080p",
                      "title": "Movie 1080p [Hindi + English] HDR",
                      "url": "https://cdn.example.org/hindi_1080p.m3u8"
                    },
                    {
                      "name": "Japanese 1080p",
                      "title": "Movie 1080p [JPN]",
                      "url": "https://cdn.example.org/jpn_1080p.m3u8"
                    }
                  ]
                }
            """.trimIndent()
        }
        val stremio = StremioAddonProvider(
            httpClient = stremioClient,
            moshi = moshi,
            manifestUrlProvider = { "https://streams.example.org/manifest.json" },
            providerId = "stremio_mirror",
        )
        val res = stremio.resolveMovieByExactId("tt0137523", MediaSource.CINEMETA_MOVIE)
        assertTrue(res is PlaybackResolutionResult.Success)
        val variants = (res as PlaybackResolutionResult.Success).playback.availableAudioVariants
        assertTrue(
            "Should detect Hindi audio variant",
            variants.any { it.label.contains("Hindi", ignoreCase = true) || it.languageCode.equals("hi", ignoreCase = true) },
        )
        assertTrue(
            "Should detect Japanese audio variant",
            variants.any { it.label.contains("Japanese", ignoreCase = true) || it.languageCode.equals("ja", ignoreCase = true) },
        )

        // Verify PlayerSettingsCatalog summary reflects Hindi track cleanly
        val hindiSummary = PlayerSettingsCatalog.buildAudioSubtitleSummary(
            PlayerUiState(isAnime = true, animeAudioTrack = AnimeAudioTrack.HINDI, selectedSubtitleLabel = "English"),
        )
        assertEquals("Hindi • English", hindiSummary)
    }

    // -------------------------------------------------------------------------
    // 4. JioHotstar-Style Media Player Overlay & Smart Timestamp Action Pills
    // -------------------------------------------------------------------------
    @Test
    fun `JioHotstar player header formats Show Name S1 E12 and gates Skip Intro and Next Episode by timestamp`() {
        val baseState = PlayerUiState(
            baseTitle = "Jujutsu Kaisen",
            title = "Jujutsu Kaisen",
            isSeries = true,
            seasonNumber = 1,
            episodeNumber = 12,
            hasNextEpisode = true,
            seasonEpisodes = listOf(
                TvEpisode(
                    seasonNumber = 1,
                    episodeNumber = 12,
                    title = "To You, Someday",
                    overview = "",
                    stillUrl = null,
                    airDate = null,
                    runtimeMinutes = 24,
                ),
            ),
            durationMs = 1_440_000L, // 24m
            skipSegments = listOf(
                SkipSegment(SkipSegmentType.INTRO, startMs = 30_000L, endMs = 115_000L, provider = "aniskip"),
                SkipSegment(SkipSegmentType.OUTRO, startMs = 1_350_000L, endMs = 1_440_000L, provider = "aniskip"),
            ),
        )

        assertEquals("Jujutsu Kaisen • S1 E12", formatPlayerHeaderTitle(baseState))

        // Mid-episode (10m): neither Skip Intro nor Next Episode should appear
        val midEpisode = baseState.copy(currentPositionMs = 600_000L)
        assertFalse(shouldShowSkipIntroPill(midEpisode))
        assertFalse(shouldShowNextEpisodePill(midEpisode))

        // Inside intro window (45s): ONLY Skip Intro appears
        val inIntro = baseState.copy(currentPositionMs = 45_000L)
        assertTrue(shouldShowSkipIntroPill(inIntro))
        assertFalse(shouldShowNextEpisodePill(inIntro))

        // Inside outro window (22m40s): ONLY Next Episode appears
        val inOutro = baseState.copy(currentPositionMs = 1_360_000L)
        assertFalse(shouldShowSkipIntroPill(inOutro))
        assertTrue(shouldShowNextEpisodePill(inOutro))

        // Render JioHotstar PlayerControlsOverlay in intro window and verify Top Bar + Center + Single Bottom Row
        val castClicks = AtomicInteger(0)
        composeTestRule.setContent {
            OmniStreamTheme {
                PlayerControlsOverlay(
                    state = inIntro,
                    canUsePip = false,
                    onBack = {},
                    onTogglePlayPause = {},
                    onRewind = {},
                    onForward = {},
                    onSeekTo = {},
                    onSkipIntro = {},
                    onNextEpisode = {},
                    onOpenSwitchServer = {},
                    onOpenEpisodesDrawer = {},
                    onOpenQuality = {},
                    onOpenSpeed = {},
                    onOpenAudioSubtitles = {},
                    onCycleAspectRatio = {},
                    onLockScreen = {},
                    onEnterPip = {},
                    onToggleFullscreen = {},
                    onOpenCast = { castClicks.incrementAndGet() },
                    onOpenSettings = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Jujutsu Kaisen • S1 E12").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_cast_button").assertIsDisplayed().performClick()
        assertEquals(1, castClicks.get())
        composeTestRule.onNodeWithTag("fullscreen_more_options_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_rewind_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_play_pause_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_forward_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_skip_intro_button").assertIsDisplayed()
        assertTrue(
            "Next Episode must NOT show during intro timestamp",
            composeTestRule.onAllNodesWithTag("player_next_episode_button").fetchSemanticsNodes().isEmpty(),
        )
        composeTestRule.onNodeWithTag("player_bottom_quick_actions_row").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_quality_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_subtitles_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_episodes_drawer_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_speed_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_lock_screen_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_fit_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_fullscreen_button").performScrollTo().assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // 5. Audio & Subtitles Picker Exposes Selectable Hindi / English / Japanese Chips
    // -------------------------------------------------------------------------
    @Test
    fun `Audio and Subtitles settings sheet renders selectable Hindi English and Japanese audio chips`() {
        var pickedTrack: AnimeAudioTrack? = null
        val audioChoices = listOf(
            OttAudioChoice.AnimeMode(AnimeAudioTrack.HINDI, "Hindi (DUB)", false),
            OttAudioChoice.AnimeMode(AnimeAudioTrack.DUB, "English (DUB)", false),
            OttAudioChoice.AnimeMode(AnimeAudioTrack.SUB, "Japanese (SUB)", true),
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                PlayerSettingsMenu(
                    state = PlayerUiState(isAnime = true, animeAudioTrack = AnimeAudioTrack.SUB),
                    isLandscapeDrawer = true,
                    initialPage = PlayerSettingsPage.AUDIO_SUBTITLES,
                    audioChoices = audioChoices,
                    onSelectAutoQuality = {},
                    onSelectFallbackQuality = {},
                    onSelectEmbeddedVideoTrack = {},
                    onSelectProviderQuality = {},
                    onSelectAudio = { choice ->
                        if (choice is OttAudioChoice.AnimeMode) pickedTrack = choice.track
                    },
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
                    onToggleAudioOnly = {},
                    onCaptureScreenshot = {},
                    onLaunchExternalPlayer = {},
                    onOpenCastSettings = {},
                    onToggleLanCastBridge = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Hindi (DUB)").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText("English (DUB)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Japanese (SUB)").assertIsDisplayed()
        assertEquals(AnimeAudioTrack.HINDI, pickedTrack)
    }

    private fun fakeHttpClient(handler: (String) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    val (code, body) = handler(req.url.toString())
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code in 200..299) "OK" else "Error")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()
}
