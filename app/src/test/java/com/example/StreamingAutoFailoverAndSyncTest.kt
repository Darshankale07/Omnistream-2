package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.provider.AnimeStreamProvider
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.remote.provider.ProviderResult
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.BackendWarmupManager
import com.example.core.SecureSettingsStore
import com.example.core.WakeupPhase
import com.example.data.local.OmniDatabase
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StremioAddonProvider
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.VerifiedBackupStream
import com.example.ui.player.OttStreamUnavailableCard
import com.example.ui.player.PlayerSettingsMenu
import com.example.ui.player.PlayerSettingsPage
import com.example.ui.player.PlayerUiState
import com.example.ui.player.PlayerViewModel
import com.example.ui.player.PortraitWatchMetadataContent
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamingAutoFailoverAndSyncTest {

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

    // -------------------------------------------------------------------------
    // 1. Pre-Playback Stream Probe Verification (HTTP, HTML, Promo Clips, HLS)
    // -------------------------------------------------------------------------
    @Test
    fun httpStreamProbeVerifier_rejectsErrorsHtmlPromoClips_andAcceptsHealthyHlsAndMp4() = runBlocking {
        val validHlsVod = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:10")
            repeat(150) { i ->
                appendLine("#EXTINF:10.0,")
                appendLine("seg_$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        val shortPromoHls = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            promo_1.ts
            #EXTINF:10.0,
            promo_2.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("busy429") -> buildResponse(req, 429, "text/plain", "Too Many Requests")
                    url.contains("forbidden403") -> buildResponse(req, 403, "text/plain", "Forbidden")
                    url.contains("htmlerror") -> buildResponse(req, 200, "text/html", "<html><body>Sign in to watch</body></html>")
                    url.contains("shortpromo.m3u8") -> buildResponse(req, 200, "application/vnd.apple.mpegurl", shortPromoHls)
                    url.contains("healthy.m3u8") -> buildResponse(req, 200, "application/vnd.apple.mpegurl", validHlsVod)
                    url.contains("healthy.mp4") -> {
                        val isHead = req.method.equals("HEAD", ignoreCase = true)
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(if (isHead) 200 else 206)
                            .message("OK")
                            .header("Content-Type", "video/mp4")
                            .header("Content-Length", "524288000")
                            .body((if (isHead) "" else "ftypmp42data").toResponseBody("video/mp4".toMediaType()))
                            .build()
                    }
                    else -> buildResponse(req, 404, "text/plain", "Not Found")
                }
            }
            .build()

        val verifier = HttpStreamProbeVerifier(client)

        assertTrue(verifier.verify("https://cdn.example.org/busy429.mp4") is StreamProbeResult.Rejected)
        assertTrue(verifier.verify("https://cdn.example.org/forbidden403.mp4") is StreamProbeResult.Rejected)
        assertTrue(verifier.verify("https://cdn.example.org/htmlerror.mp4") is StreamProbeResult.Rejected)
        assertTrue(verifier.verify("https://cdn.pengu.uk/login.mp4") is StreamProbeResult.Rejected)

        // Short 20s promo clip for a 24-minute episode must be rejected
        val promoResult = verifier.verify(
            streamUrl = "https://cdn.example.org/shortpromo.m3u8",
            expectedDurationSeconds = 1_440L,
        )
        assertTrue("20s promo clip must be rejected for 24m episode", promoResult is StreamProbeResult.Rejected)

        // Full 25-minute HLS VOD must pass with reported duration
        val healthyHls = verifier.verify(
            streamUrl = "https://cdn.example.org/healthy.m3u8",
            expectedDurationSeconds = 1_440L,
        )
        assertTrue("Healthy HLS VOD must verify", healthyHls is StreamProbeResult.Verified)
        assertEquals(1_500L, (healthyHls as StreamProbeResult.Verified).reportedDurationSeconds)

        // Healthy MP4 with 206 Partial Content must pass
        val healthyMp4 = verifier.verify(
            streamUrl = "https://cdn.example.org/healthy.mp4",
            expectedDurationSeconds = 5_400L,
        )
        assertTrue("Healthy MP4 must verify", healthyMp4 is StreamProbeResult.Verified)
    }

    // -------------------------------------------------------------------------
    // 2. Parallel Probing, Auto-Ranking & Verified Backup Failover List
    // -------------------------------------------------------------------------
    @Test
    fun streamOrchestrator_probesInParallel_picksFastestVerified_andReturnsBackupQueue() = runBlocking {
        val brokenProvider = fakeMovieProvider("broken_403") {
            PlaybackResolutionResult.Success(samplePlayback("broken_403", "https://broken.example.org/403.mp4"))
        }
        val hangingProvider = fakeMovieProvider("hanging_slow") {
            delay(5_000L) // exceeds strict 400ms test per-provider timeout
            PlaybackResolutionResult.Success(samplePlayback("hanging_slow", "https://hanging.example.org/video.mp4"))
        }
        val slowerHealthyProvider = fakeMovieProvider("healthy_slow") {
            delay(40L)
            PlaybackResolutionResult.Success(samplePlayback("healthy_slow", "https://slow.example.org/movie.m3u8"))
        }
        val fastestHealthyProvider = fakeMovieProvider("healthy_fast") {
            delay(20L)
            PlaybackResolutionResult.Success(samplePlayback("healthy_fast", "https://fast.example.org/movie.m3u8"))
        }
        val backupHealthyProvider = fakeMovieProvider("healthy_backup") {
            delay(30L)
            PlaybackResolutionResult.Success(samplePlayback("healthy_backup", "https://backup.example.org/movie.m3u8"))
        }

        val fakeVerifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = when {
                streamUrl.contains("broken") -> StreamProbeResult.Rejected("HTTP 403", httpStatus = 403)
                streamUrl.contains("fast") -> StreamProbeResult.Verified(latencyMs = 45L, resolvedUrl = streamUrl, reportedDurationSeconds = 5_400L)
                streamUrl.contains("backup") -> StreamProbeResult.Verified(latencyMs = 120L, resolvedUrl = streamUrl, reportedDurationSeconds = 5_400L)
                streamUrl.contains("slow") -> StreamProbeResult.Verified(latencyMs = 260L, resolvedUrl = streamUrl, reportedDurationSeconds = 5_400L)
                else -> StreamProbeResult.Rejected("Unknown")
            }
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = {
                listOf(brokenProvider, hangingProvider, slowerHealthyProvider, fastestHealthyProvider, backupHealthyProvider)
            },
            streamCacheDao = db.mediaStreamCacheDao(),
            moshi = moshi,
            streamVerifier = fakeVerifier,
            perProviderTimeoutMs = 400L,
        )

        val startedAt = System.currentTimeMillis()
        val result = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt0137523",
            expectedDurationSeconds = 5_400L,
            forceRefresh = true,
        )
        val elapsedMs = System.currentTimeMillis() - startedAt

        assertTrue("Expected parallel resolution to complete quickly (was ${elapsedMs}ms)", elapsedMs < 2_000L)
        assertTrue(result is PlaybackResolutionResult.Success)
        val playback = (result as PlaybackResolutionResult.Success).playback

        // Fastest healthy server wins automatically
        assertEquals("https://fast.example.org/movie.m3u8", playback.streamUrl)
        assertEquals("healthy_fast", playback.providerId)

        // Pre-verified backup URLs are ordered by latency for silent mid-load ExoPlayer failover
        assertEquals(
            listOf("https://backup.example.org/movie.m3u8", "https://slow.example.org/movie.m3u8"),
            playback.verifiedBackups.map { it.streamUrl },
        )
    }

    // -------------------------------------------------------------------------
    // 3. Block PenguPlay, NoTorrent2, Login Walls & Short Dummy Clips
    // -------------------------------------------------------------------------
    @Test
    fun stremioAddonProvider_blocksPenguNoTorrentAndLoginWallDummyStreams() = runBlocking {
        val penguProvider = StremioAddonProvider(
            httpClient = OkHttpClient(),
            moshi = moshi,
            manifestUrlProvider = { "https://pengu.uk/manifest.json" },
            providerId = "stremio_pengu",
        )
        assertFalse("PenguPlay addon must be blocked", penguProvider.isConfigured())

        val noTorrentProvider = StremioAddonProvider(
            httpClient = OkHttpClient(),
            moshi = moshi,
            manifestUrlProvider = { "https://addon.notorrent2.workers.dev/manifest.json" },
            providerId = "stremio_notorrent",
        )
        assertFalse("Dead NoTorrent2 addon must be blocked", noTorrentProvider.isConfigured())

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                buildResponse(
                    chain.request(),
                    200,
                    "application/json",
                    """
                    {
                      "streams": [
                        {
                          "name": "PenguPlay 4K",
                          "title": "Please sign in to your account to watch",
                          "url": "https://cdn.pengu.uk/login_promo.mp4"
                        },
                        {
                          "name": "Addon Notice",
                          "title": "Configure addon key to unlock",
                          "url": "https://streams.example.org/notice.mp4"
                        },
                        {
                          "name": "Mirror 1080p",
                          "title": "Full Movie 1080p Direct",
                          "url": "https://streams.example.org/full_movie_1080p.m3u8"
                        }
                      ]
                    }
                    """.trimIndent(),
                )
            }
            .build()

        val cleanAddon = StremioAddonProvider(
            httpClient = client,
            moshi = moshi,
            manifestUrlProvider = { "https://streams.example.org/manifest.json" },
            providerId = "stremio_clean",
        )
        val res = cleanAddon.resolveMovieByExactId("tt0137523", MediaSource.CINEMETA_MOVIE)
        assertTrue(res is PlaybackResolutionResult.Success)
        val playback = (res as PlaybackResolutionResult.Success).playback
        assertEquals("https://streams.example.org/full_movie_1080p.m3u8", playback.streamUrl)
        assertEquals(1, playback.availableQualities.size)
        assertTrue(StreamContentFilter.isPlaceholderDuration(45L, 1_440L, isLive = false))
        assertFalse(StreamContentFilter.isPlaceholderDuration(1_420L, 1_440L, isLive = false))
    }

    // -------------------------------------------------------------------------
    // 4. Anime Active /health Wake-Up Polling & Hard 12s Provider Timeout
    // -------------------------------------------------------------------------
    @Test
    fun backendWarmupManager_activelyPollsHealth_emitsProgress_andRespectsHardDeadline() = runBlocking {
        // Case A: Server cold-starts (503 -> 503 -> 200 OK) and emits CONNECTING -> WAKING -> FINDING_STREAM
        val callCount = AtomicInteger(0)
        val nowMs = AtomicLong(1_000L)
        val phases = mutableListOf<WakeupPhase>()

        val wakingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val attempt = callCount.incrementAndGet()
                val code = if (attempt >= 3) 200 else 503
                buildResponse(chain.request(), code, "application/json", """{"ok":${code == 200}}""")
            }
            .build()

        val warmup = BackendWarmupManager(
            httpClient = wakingClient,
            baseUrlsProvider = { listOf("https://anivexa-api-wd1r.onrender.com") },
            wakeupPollIntervalMs = 3_000L,
            maxWakeupDeadlineMs = 45_000L,
            clock = { nowMs.get() },
            sleeper = { ms -> nowMs.addAndGet(ms) },
        )

        val awake = warmup.ensureServerAwake { phases.add(it) }
        assertTrue("Should wake up on 3rd health probe (HTTP 200)", awake)
        assertEquals(3, callCount.get())
        assertEquals(
            listOf(WakeupPhase.CONNECTING, WakeupPhase.WAKING, WakeupPhase.WAKING, WakeupPhase.FINDING_STREAM),
            phases,
        )
        assertTrue(warmup.isServerWarm(nowMs.get()))

        // Case B: Server stays offline -> exits cleanly at 45s cap without hanging
        val deadClock = AtomicLong(1_000L)
        val deadClient = OkHttpClient.Builder()
            .addInterceptor { chain -> buildResponse(chain.request(), 503, "text/plain", "Unavailable") }
            .build()
        val deadWarmup = BackendWarmupManager(
            httpClient = deadClient,
            baseUrlsProvider = { listOf("https://anivexa-api-wd1r.onrender.com") },
            wakeupPollIntervalMs = 3_000L,
            maxWakeupDeadlineMs = 45_000L,
            clock = { deadClock.get() },
            sleeper = { ms -> deadClock.addAndGet(ms) },
        )
        val deadAwake = deadWarmup.ensureServerAwake()
        assertFalse("Must stop cleanly when 45s hard deadline expires", deadAwake)
        assertTrue("Elapsed virtual clock should reach 45s cap", deadClock.get() - 1_000L >= 45_000L)
    }

    @Test
    fun animeCoordinator_enforcesHardOverallTimeout_whenProviderHangs() = runBlocking {
        val hangingAnimeProvider = object : AnimeStreamProvider {
            override val providerId: String = "anivexa_hang"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult =
                ProviderHealthResult(providerId, true, 10L, ProviderHealthStatus.CONNECTED)

            override suspend fun getEpisodes(anilistId: Int, audioTrack: AnimeAudioTrack): ProviderResult<List<AnimeEpisode>> =
                ProviderResult.Success(emptyList())

            override suspend fun getEpisodeStream(
                anilistId: Int,
                episodeNumber: Int,
                episodeId: String,
                audioTrack: AnimeAudioTrack,
            ): ProviderResult<AnimeResolvedStream> {
                delay(10_000L) // simulated silent hang
                return ProviderResult.Failure(providerId, AnimeErrorReason.NETWORK_ERROR)
            }
        }

        val coordinator = FallbackAnimeStreamCoordinator(
            providers = listOf(hangingAnimeProvider),
            streamCacheDao = db.animeStreamCacheDao(),
            moshi = moshi,
            perProviderTimeoutMs = 300L,
            overallTimeoutMs = 450L,
        )

        val startedAt = System.currentTimeMillis()
        val result = coordinator.getEpisodeStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "ep-1",
            audioTrack = AnimeAudioTrack.SUB,
        )
        val elapsedMs = System.currentTimeMillis() - startedAt

        assertTrue("Hanging anime provider must return clean Failure", result is AnimeServiceResult.Failure)
        assertTrue("Hard overall timeout must prevent infinite hang (was ${elapsedMs}ms)", elapsedMs < 2_000L)
    }

    // -------------------------------------------------------------------------
    // 5. Runtime Zero-Duration / Promo Guard + Subtitle & Duration Sync Reset
    // -------------------------------------------------------------------------
    @Test
    fun playerViewModel_failsOverSilentlyOnBrokenDuration_andResetsDurationAndSubtitlesOnNewStream() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.CINEMETA_MOVIE,
                    exactId = "tt0137523",
                    title = "Fight Club",
                    expectedDurationSec = 8_340L,
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )

            val initialPlayback = ResolvedPlayback(
                source = MediaSource.CINEMETA_MOVIE,
                exactId = "tt0137523",
                title = "Fight Club",
                streamUrl = "https://primary.example.org/broken_zero_dur.m3u8",
                mimeType = "application/x-mpegURL",
                durationSeconds = 8_340L,
                isLive = false,
                externalSubtitles = listOf(
                    ExternalSubtitleTrack(
                        label = "English",
                        url = "https://primary.example.org/subs_en.vtt",
                        mimeType = "text/vtt",
                        language = "en",
                    ),
                ),
                providerId = "primary_server",
                verifiedBackups = listOf(
                    VerifiedBackupStream(
                        streamUrl = "https://backup.example.org/healthy_full.m3u8",
                        mimeType = "application/x-mpegURL",
                        providerId = "backup_server",
                        subtitles = listOf(
                            ExternalSubtitleTrack(
                                label = "French",
                                url = "https://backup.example.org/subs_fr.vtt",
                                mimeType = "text/vtt",
                                language = "fr",
                            ),
                        ),
                        latencyMs = 80L,
                    ),
                ),
            )

            vm.applyResolvedPlayback(initialPlayback, startPositionMs = 120_000L)
            assertEquals("https://primary.example.org/broken_zero_dur.m3u8", vm.getActivePlayableUrl())
            assertEquals("English", vm.uiState.value.selectedSubtitleLabel)
            assertEquals(0L, vm.uiState.value.durationMs)

            // Simulate ExoPlayer advancing past 3s while reporting 00:00 total duration (mismatched timeline bug)
            val triggeredFailover = vm.evaluateRuntimeStreamDuration(
                positionMs = 18_000L,
                rawDurationMs = 0L,
                isPlayingOrReady = true,
            )
            assertTrue("Zero total duration while playing must trigger silent failover", triggeredFailover)

            // Verify player silently jumped to verified backup AND reset stale subtitle/duration state
            assertEquals("https://backup.example.org/healthy_full.m3u8", vm.getActivePlayableUrl())
            assertEquals("backup_server", vm.uiState.value.providerId)
            assertEquals(0L, vm.uiState.value.durationMs)
            assertEquals(0L, vm.uiState.value.bufferedPositionMs)
            assertNull(
                "Stale English subtitle label from previous stream must NOT carry over to backup stream",
                vm.uiState.value.selectedSubtitleLabel,
            )
            assertNull(vm.uiState.value.primaryOverlayCueText)
            assertNull(vm.uiState.value.error)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 6. Zero Manual "Switch Server" UI Anywhere (Error Card, Action Bar, Settings)
    // -------------------------------------------------------------------------
    @Test
    fun playerErrorCard_hasOnlyRetryAndGoBack_andNoSwitchServerButton() {
        composeTestRule.setContent {
            OmniStreamTheme {
                OttStreamUnavailableCard(
                    onRetry = {},
                    onBack = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("player_unavailable_retry_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_error_back_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_unavailable_switch_server_button").assertDoesNotExist()
        composeTestRule.onNodeWithText("Switch Server", ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun portraitActionBar_omitsSwitchServerControl() {
        val sampleState = PlayerUiState(
            title = "Fight Club",
            baseTitle = "Fight Club",
            overview = "An insomniac office worker forms an underground club.",
            supportsServerSwitch = true, // Even if forced true, Switch Server pill must stay removed
            availableServers = listOf("s1", "s2"),
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                PortraitWatchMetadataContent(
                    state = sampleState,
                    ambientGlowColor = androidx.compose.ui.graphics.Color.Black,
                    onToggleMyList = {},
                    onDownload = {},
                    onOpenAudioSubtitles = {},
                    onOpenWatchParty = {},
                    onOpenMoreOptions = {},
                    onOpenSwitchServer = {},
                    onSelectSeason = {},
                    onSelectSeriesEpisode = {},
                    onSelectAnimeEpisode = {},
                    onSelectUpNextItem = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("watch_pill_switch_server").assertDoesNotExist()
        composeTestRule.onNodeWithText("Switch Server", ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun settingsMenu_neverShowsSwitchServerRow() {
        val sampleState = PlayerUiState(
            title = "Fight Club",
            baseTitle = "Fight Club",
            supportsServerSwitch = true,
            availableServers = listOf("s1", "s2"),
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                PlayerSettingsMenu(
                    state = sampleState,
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
        composeTestRule.onNodeWithTag("settings_row_switch_server").assertDoesNotExist()
        composeTestRule.onNodeWithText("Switch Server", ignoreCase = true).assertDoesNotExist()
    }

    private fun fakeMovieProvider(
        id: String,
        resolver: suspend () -> PlaybackResolutionResult,
    ): MediaStreamProvider = object : MediaStreamProvider {
        override val providerId: String = id
        override suspend fun isConfigured(): Boolean = true
        override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult = resolver()
        override suspend fun resolveEpisodeStream(
            tmdbId: Long,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

        override suspend fun resolveMovieByExactId(
            exactId: String,
            source: MediaSource,
        ): PlaybackResolutionResult = resolver()

        override suspend fun resolveEpisodeByExactId(
            exactId: String,
            source: MediaSource,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
    }

    private fun samplePlayback(providerId: String, streamUrl: String): ResolvedPlayback = ResolvedPlayback(
        source = MediaSource.CINEMETA_MOVIE,
        exactId = "tt0137523",
        title = "Fight Club",
        streamUrl = streamUrl,
        mimeType = if (streamUrl.endsWith(".m3u8")) "application/x-mpegURL" else "video/mp4",
        durationSeconds = 5_400L,
        isLive = false,
        providerId = providerId,
    )

    private fun buildResponse(
        request: okhttp3.Request,
        code: Int,
        mediaType: String,
        body: String,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "Error")
        .header("Content-Type", mediaType)
        .body(body.toResponseBody(mediaType.toMediaType()))
        .build()
}
