package com.example.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.core.AppContainer
import com.example.core.SecureSettingsStore
import com.example.data.download.DownloadEnqueueResult
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.OmniDownloadEngine
import com.example.data.download.StorageSpaceChecker
import com.example.data.local.OmniDatabase
import com.example.data.remote.NetworkModule
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.components.MidnightGradientPlayButton
import com.example.ui.library.MySpaceSection
import com.example.ui.navigation.MidnightGlassBottomBar
import com.example.ui.navigation.MidnightGlassNavigationRail
import com.example.ui.navigation.MidnightNavTabItem
import com.example.ui.navigation.OfflineModeBanner
import com.example.ui.navigation.OmniRoutes
import com.example.ui.player.AudioSyncOffsetHelper
import com.example.ui.player.ExoPlayerHardeningConfig
import com.example.ui.player.NetworkReconnectController
import com.example.ui.player.NetworkReconnectPolicy
import com.example.ui.player.PlayerLoadingStatusOverlay
import com.example.ui.player.PlayerUiState
import com.example.ui.player.ReconnectDecision
import com.example.ui.player.UpgradedAudioSubtitlesSheet
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayerHardeningAndOfflineTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: OmniDatabase

    private val navTabs = listOf(
        MidnightNavTabItem(OmniRoutes.HOME, R.string.nav_home, Icons.Filled.Home, "nav_tab_home"),
        MidnightNavTabItem(OmniRoutes.MOVIES, R.string.nav_movies, OmniIcons.Movie, "nav_tab_movies"),
        MidnightNavTabItem(OmniRoutes.SERIES, R.string.nav_series, OmniIcons.TvSeries, "nav_tab_series"),
        MidnightNavTabItem(OmniRoutes.ANIME, R.string.nav_anime, OmniIcons.AnimeSpark, "nav_tab_anime"),
        MidnightNavTabItem(OmniRoutes.MORE, R.string.nav_more, OmniIcons.MoreGrid, "nav_tab_more"),
    )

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
    fun `network reconnect controller applies 1500ms 3000ms 6000ms backoff then exhausts and resets on recovery`() {
        val controller = NetworkReconnectController()

        val first = controller.onTransientError(currentPositionMs = 42_500L, isCurrentlyOnline = true)
        assertEquals(ReconnectDecision.ScheduleRetry(1, 1_500L, waitForConnectivity = false), first)
        assertTrue(controller.isReconnecting)
        assertEquals(42_500L, controller.pendingResumePositionMs)

        val second = controller.onTransientError(currentPositionMs = 42_500L, isCurrentlyOnline = false)
        assertEquals(ReconnectDecision.ScheduleRetry(2, 3_000L, waitForConnectivity = true), second)
        assertTrue(controller.waitingForNetwork)
        assertTrue(controller.onNetworkAvailable())
        assertFalse(controller.waitingForNetwork)

        val third = controller.onTransientError(currentPositionMs = 42_500L, isCurrentlyOnline = true)
        assertEquals(ReconnectDecision.ScheduleRetry(3, 6_000L, waitForConnectivity = false), third)

        val exhausted = controller.onTransientError(currentPositionMs = 42_500L, isCurrentlyOnline = true)
        assertEquals(ReconnectDecision.Exhausted, exhausted)
        assertFalse(controller.isReconnecting)

        // Recovering resets attempt counter back to 1st backoff tier
        controller.onPlaybackRecovered()
        assertEquals(0, controller.attemptCount)
        val freshRetry = controller.onTransientError(currentPositionMs = 10_000L, isCurrentlyOnline = true)
        assertEquals(ReconnectDecision.ScheduleRetry(1, 1_500L, waitForConnectivity = false), freshRetry)
    }

    @Test
    fun `transient network error classifier detects network IO and HTTP status PlaybackExceptions`() {
        val networkDrop = PlaybackException(
            "Network lost",
            java.io.IOException("Connection reset"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        val decoderFault = PlaybackException(
            "Decoder init failed",
            IllegalStateException("codec"),
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        )
        assertTrue(NetworkReconnectPolicy.isTransientNetworkError(networkDrop))
        assertFalse(NetworkReconnectPolicy.isTransientNetworkError(decoderFault))
    }

    @Test
    fun `exoPlayer hardening config enforces audio focus noisy disconnect memory safe loadControl and mediaHttpClient timeouts`() {
        val attrs = ExoPlayerHardeningConfig.buildAudioAttributes()
        assertEquals(C.USAGE_MEDIA, attrs.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, attrs.contentType)
        assertTrue(ExoPlayerHardeningConfig.HANDLE_AUDIO_FOCUS)
        assertTrue(ExoPlayerHardeningConfig.HANDLE_AUDIO_BECOMING_NOISY)

        val lowRamSnap = ExoPlayerHardeningConfig.snapshotForDevice(isLowRamDevice = true)
        val standardSnap = ExoPlayerHardeningConfig.snapshotForDevice(isLowRamDevice = false)
        assertEquals(16 * 1024 * 1024, lowRamSnap.targetBufferBytes)
        assertEquals(64 * 1024 * 1024, standardSnap.targetBufferBytes)
        assertTrue(lowRamSnap.targetBufferBytes < standardSnap.targetBufferBytes)

        // Verify LoadControl builds cleanly for both device tiers
        ExoPlayerHardeningConfig.buildMemorySafeLoadControl(isLowRamDevice = true)
        ExoPlayerHardeningConfig.buildMemorySafeLoadControl(isLowRamDevice = false)

        val networkModule = NetworkModule(SecureSettingsStore(context))
        assertEquals(30_000, networkModule.streamingHttpClient.readTimeoutMillis)
        assertEquals(60_000, networkModule.streamingHttpClient.callTimeoutMillis)
        assertFalse(networkModule.streamingHttpClient.retryOnConnectionFailure)
        assertTrue(
            networkModule.streamingHttpClient.interceptors.none {
                it is com.example.data.remote.ExponentialBackoffRetryInterceptor
            },
        )
        assertTrue(networkModule.metadataHttpClient.retryOnConnectionFailure)
        assertTrue(
            networkModule.metadataHttpClient.interceptors.any {
                it is com.example.data.remote.ExponentialBackoffRetryInterceptor
            },
        )
    }

    @Test
    fun `low storage pre-check blocks download below 500 MB without creating DB rows`() = runBlocking {
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val engine = OmniDownloadEngine(
            context = context,
            offlineDownloadDao = database.offlineDownloadDao(),
            moshi = moshi,
        )
        val lowSpaceRepo = OfflineDownloadRepository(
            offlineDownloadDao = database.offlineDownloadDao(),
            downloadEngine = engine,
            moshi = moshi,
            availableBytesProvider = { 240L * 1024L * 1024L }, // 240 MB < 500 MB
        )

        val spec = DownloadRequestSpec(
            mediaId = "tt1375666",
            mediaType = DownloadMediaType.MOVIE,
            mediaSource = MediaSource.TMDB_MOVIE,
            title = "Inception",
            streamUrl = "https://cdn.example.com/inception.m3u8",
            mimeType = androidx.media3.common.MimeTypes.APPLICATION_M3U8,
            qualityLabel = "1080p",
            audioLanguage = "Auto",
            subtitles = listOf(
                ExternalSubtitleTrack(
                    label = "English",
                    url = "https://subs.example.com/inception_en.vtt",
                    mimeType = androidx.media3.common.MimeTypes.TEXT_VTT,
                    language = "en",
                ),
            ),
        )

        val result = lowSpaceRepo.enqueueDownloadChecked(spec)
        assertTrue(result is DownloadEnqueueResult.InsufficientStorage)
        val insufficient = result as DownloadEnqueueResult.InsufficientStorage
        assertEquals(240L, StorageSpaceChecker.formatFreeMb(insufficient.availableBytes))
        assertEquals(StorageSpaceChecker.MIN_REQUIRED_FREE_BYTES, insufficient.requiredBytes)
        assertTrue(database.offlineDownloadDao().observeAll().first().isEmpty())
    }

    @Test
    fun `audio sync offset clamps to -500ms to +500ms in 50ms steps and persists in DataStore along with language preferences`(): Unit = runBlocking {
        assertEquals(-500L, AudioSyncOffsetHelper.clampOffsetMs(-900L))
        assertEquals(500L, AudioSyncOffsetHelper.clampOffsetMs(750L))
        assertEquals(150L, AudioSyncOffsetHelper.clampOffsetMs(160L))
        assertEquals("+150 ms", AudioSyncOffsetHelper.formatOffsetLabel(150L))
        assertEquals("-50 ms", AudioSyncOffsetHelper.formatOffsetLabel(-50L))

        val store = SecureSettingsStore(context)
        store.saveAudioSyncOffsetMs(200L)
        store.savePreferredAudioLanguage(AudioLanguagePreference.HINDI)
        store.savePreferredSubtitleLanguage(SubtitleLanguagePreference.HINDI)

        assertEquals(200L, store.getAudioSyncOffsetMs())
        assertEquals(AudioLanguagePreference.HINDI, store.preferredAudioLanguage.first())
        assertEquals(SubtitleLanguagePreference.HINDI, store.preferredSubtitleLanguage.first())

        // Reset back to defaults to keep shared test prefs clean
        store.saveAudioSyncOffsetMs(0L)
        store.savePreferredAudioLanguage(AudioLanguagePreference.AUTO)
        store.savePreferredSubtitleLanguage(SubtitleLanguagePreference.ENGLISH)
    }

    @Test
    fun `player status overlay renders Reconnecting and Finding stream pills cleanly`() {
        var reconnecting by mutableStateOf(true)
        var statusText by mutableStateOf<String?>(null)

        composeTestRule.setContent {
            OmniStreamTheme {
                PlayerLoadingStatusOverlay(
                    isReconnecting = reconnecting,
                    loadingStatusText = statusText,
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("player_status_pill").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reconnecting…").assertIsDisplayed()

        reconnecting = false
        statusText = "Finding best stream…"
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("player_status_pill").assertIsDisplayed()
        composeTestRule.onNodeWithText("Finding best stream…").assertIsDisplayed()
    }

    @Test
    fun `audio sync controls inside UpgradedAudioSubtitlesSheet step by 50ms and reset to zero`() {
        var audioOffset by mutableStateOf(0L)

        composeTestRule.setContent {
            OmniStreamTheme {
                UpgradedAudioSubtitlesSheet(
                    state = PlayerUiState(
                        title = "Demo Movie",
                        audioSyncOffsetMs = audioOffset,
                    ),
                    audioChoices = emptyList(),
                    onSelectAudio = {},
                    onDisableSubtitles = {},
                    onSelectEmbeddedSubtitle = {},
                    onSearchOnlineSubtitles = {},
                    onBindOnlineSubtitle = { _, _ -> },
                    onClearSecondarySubtitle = {},
                    onPickLocalSubtitle = {},
                    onAdjustSubtitleOffset = {},
                    onResetSubtitleOffset = {},
                    onAdjustAudioSyncOffset = { delta ->
                        audioOffset = AudioSyncOffsetHelper.clampOffsetMs(audioOffset + delta)
                    },
                    onResetAudioSyncOffset = { audioOffset = 0L },
                    onSelectSubtitleSize = {},
                    onSelectSubtitleColor = {},
                    onSelectSubtitleBgOpacity = {},
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("audio_sync_plus_50").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(50L, audioOffset)
        composeTestRule.onNodeWithTag("audio_sync_offset_ms_value").performScrollTo().assertTextEquals("+50 ms")

        composeTestRule.onNodeWithTag("audio_sync_reset").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(0L, audioOffset)
    }

    @Test
    fun `offline banner appears when offline jumps to downloads in one tap and hides when online`() {
        var isOnline by mutableStateOf(false)
        var navigatedToDownloads by mutableStateOf(false)

        composeTestRule.setContent {
            OmniStreamTheme {
                Column {
                    if (!isOnline) {
                        OfflineModeBanner(onViewDownloads = { navigatedToDownloads = true })
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("offline_mode_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("offline_view_downloads_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertTrue(navigatedToDownloads)

        isOnline = true
        composeTestRule.waitForIdle()
        assertTrue(
            composeTestRule.onAllNodesWithTag("offline_mode_banner").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w720dp-h900dp-xhdpi")
    fun `adaptive navigation switches to NavigationRail at 720dp and renders BottomBar cleanly at 360dp with 1_3x font scale`() {
        var currentRoute by mutableStateOf(OmniRoutes.HOME)
        var viewportWidth by mutableStateOf(360.dp)

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 2f, fontScale = 1.3f),
            ) {
                OmniStreamTheme {
                    Box(modifier = Modifier.size(width = viewportWidth, height = 640.dp)) {
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val useRail = maxWidth >= 600.dp
                            if (useRail) {
                                Row(modifier = Modifier.fillMaxSize()) {
                                    MidnightGlassNavigationRail(
                                        tabs = navTabs,
                                        currentRoute = currentRoute,
                                        onSelectTab = { currentRoute = it },
                                    )
                                }
                            } else {
                                MidnightGlassBottomBar(
                                    tabs = navTabs,
                                    currentRoute = currentRoute,
                                    onSelectTab = { currentRoute = it },
                                )
                            }
                        }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("midnight_bottom_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_home").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_more").assertIsDisplayed()

        // Expand viewport to tablet/landscape width -> switches to NavigationRail
        viewportWidth = 720.dp
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("midnight_navigation_rail").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_anime").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(OmniRoutes.ANIME, currentRoute)
    }

    @Test
    fun `ui flow Home to Detail to Play to Back and More to Downloads works cleanly`() {
        var screen by mutableStateOf("HOME")
        var activeSection by mutableStateOf<MySpaceSection?>(null)
        val container = AppContainer(context)
        val settingsVm = SettingsViewModel(container)

        composeTestRule.setContent {
            OmniStreamTheme {
                when (screen) {
                    "HOME" -> {
                        Column(modifier = Modifier.testTag("flow_home_screen")) {
                            Button(
                                onClick = { screen = "DETAIL" },
                                modifier = Modifier.testTag("home_featured_card"),
                            ) { Text("Inception") }
                            Button(
                                onClick = { screen = "MORE" },
                                modifier = Modifier.testTag("home_open_more"),
                            ) { Text("More") }
                        }
                    }
                    "DETAIL" -> {
                        Column(modifier = Modifier.testTag("flow_detail_screen")) {
                            MidnightGradientPlayButton(
                                text = "Watch Now",
                                onClick = { screen = "PLAYER" },
                                modifier = Modifier.testTag("detail_watch_now_btn"),
                            )
                            Button(
                                onClick = { screen = "HOME" },
                                modifier = Modifier.testTag("detail_back_btn"),
                            ) { Text("Back") }
                        }
                    }
                    "PLAYER" -> {
                        Column(modifier = Modifier.testTag("flow_player_screen")) {
                            Text("Now Playing: Inception")
                            Button(
                                onClick = { screen = "DETAIL" },
                                modifier = Modifier.testTag("player_back_btn"),
                            ) { Text("Back") }
                        }
                    }
                    "MORE" -> {
                        SettingsScreen(
                            viewModel = settingsVm,
                            isRootTab = true,
                            onOpenDownloads = {
                                activeSection = MySpaceSection.DOWNLOADS
                                screen = "DOWNLOADS"
                            },
                        )
                    }
                    "DOWNLOADS" -> {
                        Column(modifier = Modifier.testTag("flow_downloads_screen")) {
                            Text("Offline Downloads")
                        }
                    }
                }
            }
        }

        // Flow 1: Home -> Detail -> Play -> Back -> Back
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("flow_home_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_featured_card").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("flow_detail_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("detail_watch_now_btn").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("flow_player_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_back_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("flow_detail_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("detail_back_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("flow_home_screen").assertIsDisplayed()

        // Flow 2: More -> Downloads
        composeTestRule.onNodeWithTag("home_open_more").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("more_hub_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("more_quick_downloads").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("flow_downloads_screen").assertIsDisplayed()
        assertEquals(MySpaceSection.DOWNLOADS, activeSection)
    }
}
