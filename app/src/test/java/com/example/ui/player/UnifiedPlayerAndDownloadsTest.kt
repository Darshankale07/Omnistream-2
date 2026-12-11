package com.example.ui.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.domain.model.VideoQualityOption
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.DownloadStatus
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.OmniDownloadEngine
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.repository.LibraryRepository
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackType
import com.example.domain.resolver.PlaybackResolver
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * Comprehensive verification of the unified PlayerScreen/PlayerViewModel and Offline Downloads:
 * 1. Exact-ID playback with no fallback & strict URL security (HTTPS / content:// only).
 * 2. Resume saving and restoring exact playback position in Room.
 * 3. Track selection: Quality via TrackSelectionParameters & embedded Audio via TrackSelectionOverride without reload.
 * 4. Subtitle offset (-5s to +5s) clamping/shifting and DataStore style persistence.
 * 5. Download state transitions (queued -> downloading -> paused -> resumed -> completed / failed / canceled / deleted),
 *    Wi-Fi-only toggle, total storage tracking, and non-destructive Room migrations.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UnifiedPlayerAndDownloadsTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private lateinit var moshi: Moshi
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var settingsStore: SecureSettingsStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        libraryRepository = LibraryRepository(
            watchlistDao = db.watchlistDao(),
            playbackHistoryDao = db.playbackHistoryDao(),
            mediaCollectionDao = db.mediaCollectionDao(),
        )
        settingsStore = SecureSettingsStore(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    // =========================================================================
    // 1. EXACT-ID PLAYBACK WITH NO FALLBACK & STRICT URL SCHEME SECURITY
    // =========================================================================

    @Test
    fun `exact-ID playback fails cleanly with Stream unavailable and never falls back to another title or trailer`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val emptyOrchestrator = StreamOrchestrator(
                providersSupplier = { emptyList() },
                streamCacheDao = db.mediaStreamCacheDao(),
                moshi = moshi,
            )
            val failingArchiveApi = object : ArchiveApi {
                override suspend fun searchMovies(
                    query: String,
                    fields: List<String>,
                    sort: String,
                    rows: Int,
                    page: Int,
                    output: String,
                ): ArchiveSearchResponseDto = ArchiveSearchResponseDto()

                override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto =
                    ArchiveMetadataResponseDto(files = emptyList())
            }
            val resolver = PlaybackResolver(
                archiveApi = failingArchiveApi,
                iptvApi = dummyIptvApi(),
                streamOrchestrator = emptyOrchestrator,
            )
            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = libraryRepository,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "missing_archive_exact_id_999",
                    title = "Nonexistent Classic",
                ),
                settingsStore = settingsStore,
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )

            awaitCondition { !vm.uiState.value.isResolving && vm.uiState.value.error != null }

            assertEquals(FriendlyError.STREAM_UNVERIFIED, vm.uiState.value.error)
            assertFalse(vm.uiState.value.isPlayingTrailer)
            assertFalse(vm.uiState.value.isPlayingEmbed)
            assertNull(vm.uiState.value.fallbackTrailerYoutubeId)
            assertNull(vm.getActivePlayableUrl())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `blocked URL schemes javascript file data intent and http are rejected while https and content succeed`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val blockedUrls = listOf(
                "javascript:alert(1)",
                "file:///etc/passwd",
                "file:///sdcard/movie.mp4",
                "data:video/mp4;base64,AAAA",
                "intent://evil/#Intent;end",
                "http://insecure.example.com/video.mp4",
            )
            blockedUrls.forEach { badUrl ->
                val vm = PlayerViewModel(
                    appContext = context,
                    mediaHttpClient = OkHttpClient(),
                    playbackResolver = null,
                    catalogRepository = null,
                    libraryRepository = libraryRepository,
                    request = PlaybackRequest(
                        source = MediaSource.ARCHIVE_MOVIE,
                        exactId = "bad_${badUrl.hashCode()}",
                        title = "Blocked Stream",
                        streamUrl = badUrl,
                        type = PlaybackType.DIRECT_URL,
                    ),
                    settingsStore = settingsStore,
                    moshi = moshi,
                    exoPlayerCreator = { null },
                )
                awaitCondition { !vm.uiState.value.isResolving && vm.uiState.value.error != null }
                assertEquals("Expected STREAM_NOT_HTTPS for $badUrl", FriendlyError.STREAM_NOT_HTTPS, vm.uiState.value.error)
                assertNull("Blocked URL must never become active: $badUrl", vm.getActivePlayableUrl())
            }

            // Verified HTTPS direct URL succeeds with custom headers
            val fakeHttpsPlayer = FakeExoPlayerState()
            val httpsVm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = libraryRepository,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "direct_https_1",
                    title = "Public Domain Sample",
                    streamUrl = "https://archive.org/download/night_of_the_living_dead/night_of_the_living_dead.mp4",
                    headers = mapOf("Referer" to "https://archive.org/"),
                    type = PlaybackType.DIRECT_URL,
                ),
                settingsStore = settingsStore,
                moshi = moshi,
                exoPlayerCreator = { fakeHttpsPlayer.asExoPlayer() },
            )
            awaitCondition { !httpsVm.uiState.value.isResolving && httpsVm.getActivePlayableUrl() != null }
            assertNull(httpsVm.uiState.value.error)
            assertEquals("https://archive.org/", httpsVm.lastPreparedHeaders["Referer"])

            // User-picked content:// local video succeeds
            val fakeLocalPlayer = FakeExoPlayerState()
            val localVm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = libraryRepository,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "local_vid_1",
                    title = "Local Camera Clip",
                    streamUrl = "content://com.android.providers.media.documents/document/video%3A42",
                    type = PlaybackType.LOCAL_FILE,
                ),
                settingsStore = settingsStore,
                moshi = moshi,
                exoPlayerCreator = { fakeLocalPlayer.asExoPlayer() },
            )
            awaitCondition { !localVm.uiState.value.isResolving && localVm.getActivePlayableUrl() != null }
            assertNull(localVm.uiState.value.error)
            assertTrue(localVm.getActivePlayableUrl()!!.startsWith("content://"))
        } finally {
            Dispatchers.resetMain()
        }
    }

    // =========================================================================
    // 2. RESUME SAVING & LIFECYCLE SURVIVAL (ROTATION / PIP VS STOP)
    // =========================================================================

    @Test
    fun `exact playback position is persisted to Room on stop and restored on reopen while PiP and rotation do not release`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val streamUrl = "https://archive.org/download/charade_1963/charade_1963.mp4"
            val fakePlayer1 = FakeExoPlayerState(durationMs = 6_000_000L)

            val vm1 = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = libraryRepository,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "charade_1963",
                    title = "Charade (1963)",
                    expectedDurationSec = 6000L,
                    streamUrl = streamUrl,
                    type = PlaybackType.ARCHIVE_VOD,
                ),
                settingsStore = settingsStore,
                moshi = moshi,
                exoPlayerCreator = { fakePlayer1.asExoPlayer() },
            )
            awaitCondition { !vm1.uiState.value.isResolving && vm1.playerFlow.value != null }

            vm1.seekTo(185_500L)
            assertEquals(185_500L, fakePlayer1.currentPositionMs)

            // Rotation (isChangingConfigurations = true) and PiP (isInPipMode = true) must NOT release ExoPlayer
            vm1.onHostStop(isInPipMode = true, isChangingConfigurations = false)
            assertFalse(fakePlayer1.released)
            assertNotNull(vm1.playerFlow.value)

            vm1.onHostStop(isInPipMode = false, isChangingConfigurations = true)
            assertFalse(fakePlayer1.released)
            assertNotNull(vm1.playerFlow.value)

            // Real stop saves exact position to Room and releases ExoPlayer
            vm1.onHostStop(isInPipMode = false, isChangingConfigurations = false)
            assertTrue(fakePlayer1.released)
            assertNull(vm1.playerFlow.value)

            awaitCondition {
                runBlocking { libraryRepository.getSavedPositionMs(MediaSource.ARCHIVE_MOVIE, "charade_1963") } == 185_500L
            }
            val savedMs = runBlocking { libraryRepository.getSavedPositionMs(MediaSource.ARCHIVE_MOVIE, "charade_1963") }
            assertEquals(185_500L, savedMs)

            // Reopening the same exact ID restores the exact saved position from Room
            val fakePlayer2 = FakeExoPlayerState(durationMs = 6_000_000L)
            val vm2 = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = libraryRepository,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "charade_1963",
                    title = "Charade (1963)",
                    expectedDurationSec = 6000L,
                    streamUrl = streamUrl,
                    type = PlaybackType.ARCHIVE_VOD,
                ),
                settingsStore = settingsStore,
                moshi = moshi,
                exoPlayerCreator = { fakePlayer2.asExoPlayer() },
            )
            awaitCondition { !vm2.uiState.value.isResolving && vm2.playerFlow.value != null }
            assertEquals(185_500L, vm2.lastPreparedStartPositionMs)
            assertEquals(185_500L, fakePlayer2.lastSetMediaItemStartPosMs)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // =========================================================================
    // 3. TRACK SELECTION (QUALITY VIA TrackSelectionParameters & AUDIO OVERRIDE WITHOUT RELOAD)
    // =========================================================================

    @Test
    fun `quality selection updates TrackSelectionParameters and embedded audio uses TrackSelectionOverride without reload`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val videoGroup = TrackGroup(
                "video_group",
                Format.Builder().setId("v1080").setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(1920).setHeight(1080).setAverageBitrate(5_000_000).build(),
                Format.Builder().setId("v720").setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(1280).setHeight(720).setAverageBitrate(2_500_000).build(),
                Format.Builder().setId("v480").setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(854).setHeight(480).setAverageBitrate(1_000_000).build(),
            )
            val audioGroupEn = TrackGroup(
                "audio_en",
                Format.Builder().setId("a_en").setSampleMimeType(MimeTypes.AUDIO_AAC).setLanguage("en").setLabel("English").build(),
            )
            val audioGroupJa = TrackGroup(
                "audio_ja",
                Format.Builder().setId("a_ja").setSampleMimeType(MimeTypes.AUDIO_AAC).setLanguage("ja").setLabel("Japanese").build(),
            )
            val fakeTracks = Tracks(
                listOf(
                    Tracks.Group(
                        videoGroup,
                        /* adaptiveSupported = */ true,
                        intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED, C.FORMAT_HANDLED),
                        booleanArrayOf(true, false, false),
                    ),
                    Tracks.Group(
                        audioGroupEn,
                        /* adaptiveSupported = */ false,
                        intArrayOf(C.FORMAT_HANDLED),
                        booleanArrayOf(true),
                    ),
                    Tracks.Group(
                        audioGroupJa,
                        /* adaptiveSupported = */ false,
                        intArrayOf(C.FORMAT_HANDLED),
                        booleanArrayOf(false),
                    ),
                ),
            )
            val fakePlayer = FakeExoPlayerState(tracks = fakeTracks)

            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = libraryRepository,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "multi_track_hls_1",
                    title = "Multi Track HLS",
                    streamUrl = "https://cdn.example.com/master.m3u8",
                    type = PlaybackType.DIRECT_URL,
                ),
                settingsStore = settingsStore,
                moshi = moshi,
                exoPlayerCreator = { fakePlayer.asExoPlayer() },
            )
            awaitCondition { !vm.uiState.value.isResolving && vm.playerFlow.value != null }

            val initialPrepareCount = fakePlayer.prepareCallCount
            val initialSetMediaItemCount = fakePlayer.setMediaItemCallCount

            // Select 720p embedded video track via TrackSelectionParameters override (no reload)
            vm.selectEmbeddedVideoQuality(
                EmbeddedVideoQualityOption(
                    id = "0_1",
                    label = "720p",
                    width = 1280,
                    height = 720,
                    bitrateKbps = 2500,
                    groupIndex = 0,
                    trackIndex = 1,
                    selected = false,
                ),
            )
            assertEquals("720p", vm.uiState.value.selectedQualityLabel)
            val videoOverride = fakePlayer.trackSelectionParameters.overrides[videoGroup]
            assertNotNull("Expected TrackSelectionOverride for 720p video track", videoOverride)
            assertEquals(listOf(1), videoOverride!!.trackIndices)
            assertEquals(initialPrepareCount, fakePlayer.prepareCallCount)
            assertEquals(initialSetMediaItemCount, fakePlayer.setMediaItemCallCount)

            // Switch to Auto -> clears video overrides and video size constraints
            vm.selectAutoQuality()
            assertEquals("Auto", vm.uiState.value.selectedQualityLabel)
            assertNull(fakePlayer.trackSelectionParameters.overrides[videoGroup])
            assertEquals(Int.MAX_VALUE, fakePlayer.trackSelectionParameters.maxVideoHeight)

            // Fallback VideoQualityOption constraint (e.g., 480p max height)
            vm.selectVideoQuality(VideoQualityOption.P480)
            assertEquals(480, fakePlayer.trackSelectionParameters.maxVideoHeight)

            // Switch embedded Audio track (English -> Japanese) via TrackSelectionOverride WITHOUT reload
            vm.selectEmbeddedAudioTrack(
                EmbeddedAudioOption(
                    id = "2_0",
                    label = "Japanese",
                    languageCode = "ja",
                    groupIndex = 2,
                    trackIndex = 0,
                    selected = false,
                ),
            )
            val audioOverride = fakePlayer.trackSelectionParameters.overrides[audioGroupJa]
            assertNotNull("Expected TrackSelectionOverride for Japanese audio track", audioOverride)
            assertEquals(listOf(0), audioOverride!!.trackIndices)
            assertEquals("Audio track switch must NOT reload ExoPlayer", initialPrepareCount, fakePlayer.prepareCallCount)
            assertEquals("Audio track switch must NOT call setMediaItem", initialSetMediaItemCount, fakePlayer.setMediaItemCallCount)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // =========================================================================
    // 4. SUBTITLE OFFSET (-5s TO +5s) & DATASTORE STYLE PERSISTENCE
    // =========================================================================

    @Test
    fun `subtitle offset clamps between -5s and +5s shifts cues and persists style to DataStore`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            // Clamping bounds check
            assertEquals(-5_000L, SubtitleTimestampShifter.clampOffsetMs(-9_000L))
            assertEquals(5_000L, SubtitleTimestampShifter.clampOffsetMs(12_000L))
            assertEquals(-1_500L, SubtitleTimestampShifter.clampOffsetMs(-1_500L))

            // SRT timestamp shifting check (+1.5s)
            val sampleSrt = """
                1
                00:00:10,000 --> 00:00:12,500
                Hello world!
            """.trimIndent()
            val shiftedSrt = SubtitleTimestampShifter.shiftSubtitleText(sampleSrt, offsetMs = 1_500L)
            assertTrue(shiftedSrt.contains("00:00:11,500 --> 00:00:14,000"))

            // ViewModel offset adjustment + reset + DataStore style persistence
            val fakePlayer = FakeExoPlayerState()
            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = libraryRepository,
                request = PlaybackRequest(
                    source = MediaSource.ARCHIVE_MOVIE,
                    exactId = "sub_test_1",
                    title = "Subtitle Test",
                    streamUrl = "https://cdn.example.com/video.mp4",
                    type = PlaybackType.DIRECT_URL,
                ),
                settingsStore = settingsStore,
                moshi = moshi,
                exoPlayerCreator = { fakePlayer.asExoPlayer() },
            )
            awaitCondition { !vm.uiState.value.isResolving }

            vm.adjustSubtitleOffset(2_000L)
            assertEquals(2_000L, vm.uiState.value.subtitleOffsetMs)
            vm.adjustSubtitleOffset(10_000L) // clamped to +5s
            assertEquals(5_000L, vm.uiState.value.subtitleOffsetMs)
            vm.adjustSubtitleOffset(-20_000L) // clamped to -5s
            assertEquals(-5_000L, vm.uiState.value.subtitleOffsetMs)
            vm.resetSubtitleOffset()
            assertEquals(0L, vm.uiState.value.subtitleOffsetMs)

            // Persist subtitle size, color, and background opacity in DataStore
            vm.updateSubtitleSize(SubtitleSizeOption.LARGE)
            vm.updateSubtitleColor(SubtitleColorOption.YELLOW)
            vm.updateSubtitleBgOpacity(SubtitleBgOpacityOption.HIGH)

            awaitCondition {
                val persisted = runBlocking { settingsStore.subtitleStyle.first() }
                persisted.size == SubtitleSizeOption.LARGE &&
                    persisted.color == SubtitleColorOption.YELLOW &&
                    persisted.backgroundOpacity == SubtitleBgOpacityOption.HIGH
            }
            val savedStyle = runBlocking { settingsStore.subtitleStyle.first() }
            assertEquals(SubtitleSizeOption.LARGE, savedStyle.size)
            assertEquals(SubtitleColorOption.YELLOW, savedStyle.color)
            assertEquals(SubtitleBgOpacityOption.HIGH, savedStyle.backgroundOpacity)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // =========================================================================
    // 5. DOWNLOAD STATE CHANGES, WIFI-ONLY TOGGLE, STORAGE & NON-DESTRUCTIVE MIGRATION
    // =========================================================================

    @Test
    fun `downloads support queued downloading paused resumed completed failed cancel delete wifi-only and total storage`() =
        runBlocking {
            val engine = OmniDownloadEngine(
                context = context,
                offlineDownloadDao = db.offlineDownloadDao(),
                moshi = moshi,
            )
            val repo = OfflineDownloadRepository(
                offlineDownloadDao = db.offlineDownloadDao(),
                downloadEngine = engine,
                moshi = moshi,
            )

            // Wi-Fi only toggle
            repo.setWifiOnlyDownloads(true)
            assertTrue(repo.isWifiOnlyEnabled())
            repo.setWifiOnlyDownloads(false)
            assertFalse(repo.isWifiOnlyEnabled())

            // Reject non-HTTPS / unsafe direct download URLs
            assertNull(repo.enqueueDirectUrlDownload("http://example.com/v.mp4", "Unsafe"))
            assertNull(repo.enqueueDirectUrlDownload("javascript:alert(1)", "XSS"))
            assertNull(repo.enqueueDirectUrlDownload("file:///sdcard/a.mp4", "File"))

            // Enqueue valid Archive.org public-domain download -> QUEUED
            val enqueued = repo.enqueueDownload(
                DownloadRequestSpec(
                    mediaId = "night_of_the_living_dead",
                    mediaType = DownloadMediaType.MOVIE,
                    mediaSource = MediaSource.ARCHIVE_MOVIE,
                    title = "Night of the Living Dead (1968)",
                    streamUrl = "https://archive.org/download/night_of_the_living_dead/night_of_the_living_dead.mp4",
                    mimeType = MimeTypes.VIDEO_MP4,
                    qualityLabel = "720p HD",
                    audioLanguage = "Original",
                    estimatedBytes = 400_000_000L,
                ),
            )
            assertNotNull(enqueued)
            val downloadId = enqueued!!.downloadId
            assertEquals(DownloadStatus.QUEUED, enqueued.status)

            // Transition to DOWNLOADING with partial bytes
            db.offlineDownloadDao().updateProgress(
                downloadId = downloadId,
                bytesDownloaded = 150_000_000L,
                totalBytes = 400_000_000L,
                status = DownloadStatus.DOWNLOADING.name,
            )
            var current = repo.observeAllDownloads().first().first { it.downloadId == downloadId }
            assertEquals(DownloadStatus.DOWNLOADING, current.status)
            assertEquals(150_000_000L, repo.observeTotalBytes().first())

            // Pause -> PAUSED
            repo.pauseDownload(downloadId)
            current = repo.observeAllDownloads().first().first { it.downloadId == downloadId }
            assertEquals(DownloadStatus.PAUSED, current.status)

            // Resume -> QUEUED
            repo.resumeDownload(downloadId)
            current = repo.observeAllDownloads().first().first { it.downloadId == downloadId }
            assertEquals(DownloadStatus.QUEUED, current.status)

            // Completed -> COMPLETED & retrievable for offline playback
            db.offlineDownloadDao().updateProgress(
                downloadId = downloadId,
                bytesDownloaded = 400_000_000L,
                totalBytes = 400_000_000L,
                status = DownloadStatus.COMPLETED.name,
            )
            val completed = repo.getCompletedDownload("night_of_the_living_dead")
            assertNotNull(completed)
            assertEquals(DownloadStatus.COMPLETED, completed!!.status)
            assertEquals(400_000_000L, repo.observeTotalBytes().first())

            // Enqueue a second direct HTTPS video, fail it, then cancel it
            val second = repo.enqueueDirectUrlDownload(
                rawUrl = "https://example.com/user_owned_clip.mp4",
                title = "User Owned Clip",
            )
            assertNotNull(second)
            db.offlineDownloadDao().updateStatus(second!!.downloadId, DownloadStatus.FAILED.name)
            assertEquals(
                DownloadStatus.FAILED,
                repo.observeAllDownloads().first().first { it.downloadId == second.downloadId }.status,
            )
            repo.cancelDownload(second.downloadId)
            assertTrue(repo.observeAllDownloads().first().none { it.downloadId == second.downloadId })

            // Delete completed download -> storage drops to 0
            repo.deleteDownload(downloadId)
            assertTrue(repo.observeAllDownloads().first().isEmpty())
            assertEquals(0L, repo.observeTotalBytes().first())

            // Verify Room non-destructive migration exists for offline_downloads (v6 -> v7)
            assertEquals(6, OmniDatabase.MIGRATION_6_7.startVersion)
            assertEquals(7, OmniDatabase.MIGRATION_6_7.endVersion)
        }

    // =========================================================================
    // Test Helpers
    // =========================================================================

    private class FakeExoPlayerState(
        var durationMs: Long = 120_000L,
        var tracks: Tracks = Tracks.EMPTY,
    ) {
        var currentPositionMs: Long = 0L
        var bufferedPositionMs: Long = 0L
        var playWhenReady: Boolean = false
        var playbackState: Int = Player.STATE_READY
        var trackSelectionParameters: TrackSelectionParameters = TrackSelectionParameters.DEFAULT
        var setMediaItemCallCount: Int = 0
        var prepareCallCount: Int = 0
        var lastSetMediaItemStartPosMs: Long = 0L
        var released: Boolean = false
        private val listeners = mutableListOf<Player.Listener>()

        fun asExoPlayer(): ExoPlayer {
            return Proxy.newProxyInstance(
                ExoPlayer::class.java.classLoader,
                arrayOf(ExoPlayer::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "addListener" -> {
                        (args?.firstOrNull() as? Player.Listener)?.let { listeners.add(it) }
                        null
                    }
                    "removeListener" -> {
                        (args?.firstOrNull() as? Player.Listener)?.let { listeners.remove(it) }
                        null
                    }
                    "setMediaItem" -> {
                        setMediaItemCallCount++
                        if (args != null && args.size >= 2 && args[1] is Long) {
                            val start = args[1] as Long
                            lastSetMediaItemStartPosMs = start
                            if (start != C.TIME_UNSET) currentPositionMs = start
                        }
                        null
                    }
                    "prepare" -> {
                        prepareCallCount++
                        null
                    }
                    "setPlayWhenReady" -> {
                        playWhenReady = (args?.firstOrNull() as? Boolean) ?: false
                        null
                    }
                    "getPlayWhenReady" -> playWhenReady
                    "isPlaying" -> playWhenReady && playbackState == Player.STATE_READY
                    "play" -> {
                        playWhenReady = true
                        null
                    }
                    "pause" -> {
                        playWhenReady = false
                        null
                    }
                    "seekTo" -> {
                        val pos = when (args?.size) {
                            1 -> args[0] as? Long
                            2 -> args[1] as? Long
                            else -> null
                        }
                        if (pos != null) currentPositionMs = pos
                        null
                    }
                    "getCurrentPosition" -> currentPositionMs
                    "getDuration" -> durationMs
                    "getBufferedPosition" -> bufferedPositionMs
                    "getPlaybackState" -> playbackState
                    "getCurrentTracks" -> tracks
                    "getTrackSelectionParameters" -> trackSelectionParameters
                    "setTrackSelectionParameters" -> {
                        trackSelectionParameters = args?.firstOrNull() as TrackSelectionParameters
                        null
                    }
                    "setPlaybackSpeed" -> null
                    "getAudioSessionId" -> C.AUDIO_SESSION_ID_UNSET
                    "release" -> {
                        released = true
                        null
                    }
                    "equals" -> false
                    "hashCode" -> System.identityHashCode(this)
                    "toString" -> "FakeExoPlayerState"
                    else -> defaultValueFor(method.returnType)
                }
            } as ExoPlayer
        }

        private fun defaultValueFor(returnType: Class<*>): Any? = when (returnType) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            else -> null
        }
    }

    private fun dummyIptvApi(): IptvApi = object : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
        override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20L)
        }
        assertTrue("Condition was not met within ${timeoutMs}ms", predicate())
    }
}
