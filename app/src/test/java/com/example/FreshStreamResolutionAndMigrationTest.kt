package com.example

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.core.SecureSettingsStore
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.DownloadResumeResult
import com.example.data.download.DownloadStatus
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.OmniDownloadEngine
import com.example.data.download.RefreshedDownloadStream
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.player.PlayerViewModel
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
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import java.util.concurrent.atomic.AtomicInteger

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FreshStreamResolutionAndMigrationTest {

    private lateinit var context: Context
    private lateinit var moshi: Moshi
    private lateinit var db: OmniDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun streamOrchestrator_and_animeCoordinator_alwaysResolveFreshUrlsOnDemand() = runBlocking {
        val movieCalls = AtomicInteger(0)
        val movieProvider = object : MediaStreamProvider {
            override val providerId: String = "fresh_movie_provider"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult {
                val n = movieCalls.incrementAndGet()
                return PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "The Matrix",
                        streamUrl = "https://cdn.fresh.example/movie/token_$n/master.m3u8",
                        mimeType = MimeTypes.APPLICATION_M3U8,
                        durationSeconds = 8160L,
                        isLive = false,
                        providerId = providerId,
                    ),
                )
            }
        }

        val passVerifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = StreamProbeResult.Verified(
                latencyMs = 20L,
                resolvedUrl = streamUrl,
                detectedMimeType = MimeTypes.APPLICATION_M3U8,
            )
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(movieProvider) },
            streamVerifier = passVerifier,
        )

        val firstMovie = orchestrator.resolveStream(MediaSource.TMDB_MOVIE, "603") as PlaybackResolutionResult.Success
        val secondMovie = orchestrator.resolveStream(MediaSource.TMDB_MOVIE, "603") as PlaybackResolutionResult.Success
        assertEquals(2, movieCalls.get())
        assertEquals("https://cdn.fresh.example/movie/token_1/master.m3u8", firstMovie.playback.streamUrl)
        assertEquals("https://cdn.fresh.example/movie/token_2/master.m3u8", secondMovie.playback.streamUrl)
        assertFalse(firstMovie.playback.fromCache)
        assertFalse(secondMovie.playback.fromCache)

        val animeCalls = AtomicInteger(0)
        val animeProvider = object : MediaStreamProvider {
            override val providerId: String = "fresh_anime_provider"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)

            override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
                val n = animeCalls.incrementAndGet()
                val url = "https://cdn.fresh-anime.example/ep1/token_$n/master.m3u8"
                return PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = query.exactId,
                        source = query.source,
                        title = query.searchTitle,
                        streamUrl = url,
                        mimeType = MimeTypes.APPLICATION_M3U8,
                        durationSeconds = null,
                        isLive = false,
                        providerId = providerId,
                        episodeNumber = query.episodeNumber,
                    ),
                )
            }
        }

        val animeOrchestrator = StreamOrchestrator(
            providersSupplier = { listOf(animeProvider) },
            streamVerifier = passVerifier,
        )
        val firstAnime = animeOrchestrator.resolveStream(
            source = MediaSource.ANIME,
            exactId = "21",
            episodeNumber = 1,
            episodeId = "ep-1",
            preferredAudioLanguage = AudioLanguagePreference.JAPANESE,
            anilistId = 21,
        ) as PlaybackResolutionResult.Success
        val secondAnime = animeOrchestrator.resolveStream(
            source = MediaSource.ANIME,
            exactId = "21",
            episodeNumber = 1,
            episodeId = "ep-1",
            preferredAudioLanguage = AudioLanguagePreference.JAPANESE,
            anilistId = 21,
        ) as PlaybackResolutionResult.Success
        assertEquals(2, animeCalls.get())
        assertEquals("https://cdn.fresh-anime.example/ep1/token_1/master.m3u8", firstAnime.playback.streamUrl)
        assertEquals("https://cdn.fresh-anime.example/ep1/token_2/master.m3u8", secondAnime.playback.streamUrl)
        assertFalse(firstAnime.playback.fromCache)
        assertFalse(secondAnime.playback.fromCache)
    }

    @Test
    fun probeVerifier_keepsHead403ToRangeGetFallback_andRejectsGet403Cleanly() = runBlocking {
        val methods = mutableListOf<String>()
        var getRangeSeen: String? = null
        val headBlockedGetOkClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                methods += req.method
                if (req.method == "HEAD") {
                    makeResponse(req, 403, "HEAD forbidden", "text/plain")
                } else {
                    getRangeSeen = req.header("Range")
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .body(ByteArray(512) { 0x24 }.toResponseBody("video/mp4".toMediaType()))
                        .build()
                }
            }
            .build()

        val validResult = HttpStreamProbeVerifier(headBlockedGetOkClient, probeTimeoutMs = 4_000L)
            .verify("https://cdn.example.org/movie/video.mp4")
        assertTrue("Valid CDN skipping HEAD must pass via direct Range GET", validResult is StreamProbeResult.Verified)
        assertEquals(listOf("GET"), methods)
        assertEquals("bytes=0-511", getRangeSeen)

        val both403Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                makeResponse(chain.request(), 403, "Expired signature", "text/plain")
            }
            .build()
        val rejectedResult = HttpStreamProbeVerifier(both403Client, probeTimeoutMs = 4_000L)
            .verify("https://expired.example.org/movie/video.mp4")
        assertTrue(rejectedResult is StreamProbeResult.Rejected)
        assertEquals(403, (rejectedResult as StreamProbeResult.Rejected).httpStatus)
    }

    @Test
    fun playerViewModel_httpErrorRecovery_excludesFailedProviderAndResolvesFreshFromBackup() = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val providerCalls = mutableListOf<String>()
            val primaryProvider = object : MediaStreamProvider {
                override val providerId: String = "primary_cdn"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long) =
                    resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

                override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

                override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult {
                    providerCalls += providerId
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = exactId,
                            source = source,
                            title = "Inception",
                            streamUrl = "https://primary.example.org/inception/master.m3u8",
                            mimeType = MimeTypes.APPLICATION_M3U8,
                            durationSeconds = 8880L,
                            isLive = false,
                            providerId = providerId,
                        ),
                    )
                }
            }
            val backupProvider = object : MediaStreamProvider {
                override val providerId: String = "backup_cdn"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long) =
                    resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

                override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

                override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult {
                    providerCalls += providerId
                    return PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = exactId,
                            source = source,
                            title = "Inception",
                            streamUrl = "https://backup.example.org/inception/fresh/master.m3u8",
                            mimeType = MimeTypes.APPLICATION_M3U8,
                            durationSeconds = 8880L,
                            isLive = false,
                            providerId = providerId,
                        ),
                    )
                }
            }

            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(primaryProvider, backupProvider) },
                streamVerifier = object : StreamCandidateVerifier {
                    override suspend fun verify(
                        streamUrl: String,
                        headers: Map<String, String>,
                        expectedDurationSeconds: Long?,
                        isLive: Boolean,
                    ): StreamProbeResult = StreamProbeResult.Verified(
                        latencyMs = if (streamUrl.contains("primary")) 10L else 50L,
                        resolvedUrl = streamUrl,
                        detectedMimeType = MimeTypes.APPLICATION_M3U8,
                    )
                },
            )
            val resolver = PlaybackResolver(
                archiveApi = emptyArchiveApi(),
                iptvApi = emptyIptvApi(),
                streamOrchestrator = orchestrator,
            )

            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.TMDB_MOVIE,
                    exactId = "27205",
                    title = "Inception",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )

            awaitUntil { !vm.uiState.value.isResolving && vm.uiState.value.providerId == "primary_cdn" }
            assertEquals("https://primary.example.org/inception/master.m3u8", vm.uiState.value.activeStreamUrl)

            providerCalls.clear()
            vm.attemptHttpErrorRecovery(403)

            awaitUntil {
                !vm.uiState.value.isRecoveringStream &&
                    vm.uiState.value.providerId == "backup_cdn"
            }
            assertEquals("https://backup.example.org/inception/fresh/master.m3u8", vm.uiState.value.activeStreamUrl)
            assertFalse("primary_cdn should be excluded on recovery retry", providerCalls.contains("primary_cdn"))
            assertTrue(providerCalls.contains("backup_cdn"))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun downloadEngine_resumeReResolvesFreshUrl_replacesStaleEntry_andLeavesCompletedOfflineUntouched() = runBlocking {
        val resolveCount = AtomicInteger(0)
        var returnNullOnResolve = false
        val resolver: suspend (com.example.data.local.entity.OfflineDownloadEntity) -> RefreshedDownloadStream? = { entity ->
            if (returnNullOnResolve) {
                null
            } else {
                val n = resolveCount.incrementAndGet()
                RefreshedDownloadStream(
                    streamUrl = "https://fresh-cdn.example.org/movie/${entity.mediaId}/token_$n/video.mp4",
                    mimeType = MimeTypes.VIDEO_MP4,
                    headers = AnimeStreamHeaders(
                        referer = "https://fresh-ref.example.org/",
                        userAgent = "FreshAgent/$n",
                        cookie = "tok=fresh_$n",
                    ),
                    customHeaders = mapOf(
                        "Referer" to "https://fresh-ref.example.org/",
                        "User-Agent" to "FreshAgent/$n",
                        "Cookie" to "tok=fresh_$n",
                        "X-Fresh-Session" to "sess-$n",
                    ),
                )
            }
        }

        val fakeNetworkClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Thread.sleep(400L)
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ByteArray(4096).toResponseBody("video/mp4".toMediaType()))
                    .build()
            }
            .build()
        val engine = OmniDownloadEngine(
            context = context,
            offlineDownloadDao = db.offlineDownloadDao(),
            moshi = moshi,
            httpClient = fakeNetworkClient,
            freshStreamResolver = resolver,
        )

        try {
            val spec = DownloadRequestSpec(
                mediaId = "tt1375666",
                mediaType = DownloadMediaType.MOVIE,
                mediaSource = MediaSource.CINEMETA_MOVIE,
                title = "Inception",
                streamUrl = "https://expired-cdn.example.org/movie/tt1375666/expired_token/video.mp4",
                mimeType = MimeTypes.VIDEO_MP4,
                qualityLabel = "1080p",
                audioLanguage = "Hindi",
                headers = AnimeStreamHeaders(referer = "https://old-ref.example.org/", cookie = "tok=expired"),
                customHeaders = mapOf("Referer" to "https://old-ref.example.org/", "Cookie" to "tok=expired"),
            )
            val downloadId = spec.buildDownloadId()

            // Seed old paused incomplete download entry in Media3 + Room (avoiding background HTTP traffic)
            val expiredRequest = DownloadRequest.Builder(downloadId, Uri.parse(spec.streamUrl))
                .setMimeType(MimeTypes.VIDEO_MP4)
                .build()
            engine.downloadManager.addDownload(expiredRequest)
            engine.downloadManager.setStopReason(downloadId, OmniDownloadEngine.STOP_REASON_USER_PAUSED)
            db.offlineDownloadDao().upsert(
                com.example.data.local.entity.OfflineDownloadEntity(
                    downloadId = downloadId,
                    mediaId = spec.mediaId,
                    mediaType = spec.mediaType.name,
                    mediaSource = spec.mediaSource.name,
                    title = spec.title,
                    streamUrl = spec.streamUrl,
                    mimeType = spec.mimeType,
                    qualityLabel = spec.qualityLabel,
                    audioLanguage = spec.audioLanguage,
                    refererHeader = "https://old-ref.example.org/",
                    cookieHeader = "tok=expired",
                    customHeadersJson = """{"headers":{"Referer":"https://old-ref.example.org/","Cookie":"tok=expired"}}""",
                    bytesDownloaded = 12_345L,
                    totalBytes = 100_000L,
                    status = DownloadStatus.PAUSED.name,
                    createdAt = 1000L,
                ),
            )

            // 1. Offline / unresolvable refresh -> returns Failed and keeps PAUSED state & old URL intact without re-enqueueing
            returnNullOnResolve = true
            val failedResume = engine.resumeDownload(downloadId)
            assertTrue(failedResume is DownloadResumeResult.Failed)
            assertEquals(DownloadStatus.PAUSED.name, db.offlineDownloadDao().getById(downloadId)?.status)
            assertEquals(spec.streamUrl, db.offlineDownloadDao().getById(downloadId)?.streamUrl)

            // 2. Online refresh succeeds with new URI -> updates Room + replaces old Media3 entry cleanly
            returnNullOnResolve = false
            val okResume = engine.resumeDownload(downloadId)
            assertEquals(DownloadResumeResult.Resumed, okResume)
            assertEquals(1, resolveCount.get())

            // Allow Media3 HandlerThread + Main Looper listener / DB IO updates to settle
            awaitUntil(timeoutMs = 2_000L) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                engine.downloadManager.currentDownloads.any {
                    it.request.id == downloadId &&
                        it.request.uri.toString() == "https://fresh-cdn.example.org/movie/tt1375666/token_1/video.mp4"
                }
            }

            val updated = db.offlineDownloadDao().getById(downloadId)
            assertNotNull("Supplanted old URI removal must NOT delete Room row", updated)
            assertEquals("https://fresh-cdn.example.org/movie/tt1375666/token_1/video.mp4", updated!!.streamUrl)
            assertEquals("tok=fresh_1", updated.cookieHeader)
            assertTrue(updated.customHeadersJson.contains("sess-1"))
            assertEquals(0L, updated.bytesDownloaded)
            assertTrue(
                "Expected active download status QUEUED or DOWNLOADING, got ${updated.status}",
                updated.status == DownloadStatus.QUEUED.name || updated.status == DownloadStatus.DOWNLOADING.name,
            )
            assertEquals(
                "Fresh URI headers must be registered for Media3 DataSource",
                "sess-1",
                engine.resolveHeadersForUri(Uri.parse(updated.streamUrl))["X-Fresh-Session"],
            )
            val activeMedia3 = engine.downloadManager.currentDownloads.firstOrNull { it.request.id == downloadId }
            assertNotNull(activeMedia3)
            assertEquals(
                "https://fresh-cdn.example.org/movie/tt1375666/token_1/video.mp4",
                activeMedia3!!.request.uri.toString(),
            )

            // 3. Completed offline download stays untouched and strictly offline-only
            val completedId = "dl_movie_completed_offline"
            db.offlineDownloadDao().upsert(
                com.example.data.local.entity.OfflineDownloadEntity(
                    downloadId = completedId,
                    mediaId = "tt0133093",
                    mediaType = DownloadMediaType.MOVIE.name,
                    mediaSource = MediaSource.CINEMETA_MOVIE.name,
                    title = "The Matrix",
                    streamUrl = "https://cached-offline.example.org/matrix.mp4",
                    mimeType = MimeTypes.VIDEO_MP4,
                    qualityLabel = "1080p",
                    audioLanguage = "English",
                    bytesDownloaded = 500_000L,
                    totalBytes = 500_000L,
                    status = DownloadStatus.COMPLETED.name,
                    createdAt = 2000L,
                ),
            )
            val callsBeforeCompleted = resolveCount.get()
            val completedResume = engine.resumeDownload(completedId)
            assertEquals(DownloadResumeResult.AlreadyCompleted, completedResume)
            assertEquals("Completed download must never hit freshStreamResolver", callsBeforeCompleted, resolveCount.get())
            assertEquals("https://cached-offline.example.org/matrix.mp4", db.offlineDownloadDao().getById(completedId)?.streamUrl)

            // Verify OfflineDownloadRepository still serves completed download offline
            val dlRepo = OfflineDownloadRepository(db.offlineDownloadDao(), engine, moshi)
            val completedItem = dlRepo.getCompletedDownload("tt0133093")
            assertNotNull(completedItem)
            assertEquals(DownloadStatus.COMPLETED, completedItem!!.status)
            assertEquals("https://cached-offline.example.org/matrix.mp4", completedItem.streamUrl)
        } finally {
            runCatching { engine.deleteAllDownloads() }
        }
    }

    @Test
    fun completedOfflineDownload_playsInPlayerViewModelWhenOffline() = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val engine = OmniDownloadEngine(
            context = context,
            offlineDownloadDao = db.offlineDownloadDao(),
            moshi = moshi,
            httpClient = OkHttpClient.Builder().build(),
        )
        try {
            db.offlineDownloadDao().upsert(
                com.example.data.local.entity.OfflineDownloadEntity(
                    downloadId = "dl_movie_tt0133093_main_en",
                    mediaId = "tt0133093",
                    mediaType = DownloadMediaType.MOVIE.name,
                    mediaSource = MediaSource.CINEMETA_MOVIE.name,
                    title = "The Matrix",
                    streamUrl = "https://cached-offline.example.org/matrix.mp4",
                    mimeType = MimeTypes.VIDEO_MP4,
                    qualityLabel = "1080p",
                    audioLanguage = "English",
                    bytesDownloaded = 1000L,
                    totalBytes = 1000L,
                    status = DownloadStatus.COMPLETED.name,
                    createdAt = 2000L,
                ),
            )
            val dlRepo = OfflineDownloadRepository(db.offlineDownloadDao(), engine, moshi)

            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = null,
                catalogRepository = null,
                libraryRepository = null,
                offlineDownloadRepository = dlRepo,
                request = PlaybackRequest(
                    source = MediaSource.CINEMETA_MOVIE,
                    exactId = "tt0133093",
                    title = "The Matrix",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { false }, // Airplane Mode
            )

            awaitUntil {
                !vm.uiState.value.isResolving &&
                    vm.uiState.value.activeStreamUrl == "https://cached-offline.example.org/matrix.mp4"
            }
            assertNull(vm.uiState.value.error)
            assertFalse(vm.uiState.value.isOfflineError)
            assertEquals("offline_cache", vm.uiState.value.providerId)
        } finally {
            runCatching { engine.deleteAllDownloads() }
            Dispatchers.resetMain()
        }
    }

    @Test
    fun roomMigration_12_to_13_dropsExpiringStreamCacheTables_andPreservesAllUserData() = runBlocking {
        val dbName = "omnistream_migration_12_13_test.db"
        context.deleteDatabase(dbName)

        val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        createV1Tables(db)
                        OmniDatabase.MIGRATION_1_2.migrate(db)
                        OmniDatabase.MIGRATION_2_3.migrate(db)
                        OmniDatabase.MIGRATION_3_4.migrate(db)
                        OmniDatabase.MIGRATION_4_5.migrate(db)
                        OmniDatabase.MIGRATION_5_6.migrate(db)
                        OmniDatabase.MIGRATION_6_7.migrate(db)
                        OmniDatabase.MIGRATION_7_8.migrate(db)
                        OmniDatabase.MIGRATION_8_9.migrate(db)
                        OmniDatabase.MIGRATION_9_10.migrate(db)
                        OmniDatabase.MIGRATION_10_11.migrate(db)
                        OmniDatabase.MIGRATION_11_12.migrate(db)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            )
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
        helper.writableDatabase.use { v12 ->
            // Seed legacy expiring stream caches that must be dropped in v13
            v12.execSQL(
                """
                INSERT INTO `media_stream_cache` (
                    `cacheKey`, `tmdbId`, `mediaType`, `seasonNumber`, `episodeNumber`,
                    `providerId`, `streamUrl`, `mimeType`, `subtitlesJson`, `cachedAt`, `expiresAt`,
                    `contentId`, `audioVariant`, `variantsJson`
                ) VALUES (
                    'movie:tt0133093', 603, 'CINEMETA_MOVIE', 0, 0,
                    'stale_provider', 'https://expired.example/stale.m3u8', 'application/x-mpegURL',
                    '[]', 1000, 9999999999999, 'tt0133093', 'en', '[]'
                )
                """.trimIndent(),
            )
            v12.execSQL(
                """
                INSERT INTO `anime_stream_cache` (
                    `cacheKey`, `anilistId`, `episodeId`, `audioTrack`, `providerId`,
                    `primaryUrl`, `payloadJson`, `cachedAt`, `expiresAt`, `episodeNumber`, `subtitlesJson`
                ) VALUES (
                    '21:ep1:SUB', 21, 'ep1', 'SUB', 'stale_anime',
                    'https://expired-anime.example/ep1.m3u8', '[]', 1000, 9999999999999, 1, '[]'
                )
                """.trimIndent(),
            )

            // Seed durable user tables that MUST remain intact
            v12.execSQL(
                """
                INSERT INTO `watchlist` (
                    `mediaKey`, `exactId`, `source`, `title`, `subtitle`, `overview`, `addedAt`
                ) VALUES (
                    'CINEMETA_MOVIE:tt0133093', 'tt0133093', 'CINEMETA_MOVIE', 'The Matrix', 'Sci-Fi', 'Action', 12345
                )
                """.trimIndent(),
            )
            v12.execSQL(
                """
                INSERT INTO `playback_history` (
                    `mediaKey`, `exactId`, `source`, `title`, `subtitle`,
                    `positionMs`, `durationMs`, `isLive`, `completed`, `lastWatchedAt`
                ) VALUES (
                    'CINEMETA_MOVIE:tt0133093', 'tt0133093', 'CINEMETA_MOVIE', 'The Matrix', 'Sci-Fi',
                    420000, 8160000, 0, 0, 55555
                )
                """.trimIndent(),
            )
            v12.execSQL(
                """
                INSERT INTO `media_collection` (
                    `mediaKey`, `exactId`, `source`, `mediaType`, `title`, `subtitle`,
                    `status`, `lastWatchedSeason`, `lastWatchedEpisode`, `lastPositionMs`, `lastDurationMs`, `updatedAt`
                ) VALUES (
                    'CINEMETA_SERIES:tt0903747', 'tt0903747', 'CINEMETA_SERIES', 'SERIES', 'Breaking Bad', 'Drama',
                    'WATCHING', 2, 5, 120000, 2800000, 77777
                )
                """.trimIndent(),
            )
            v12.execSQL(
                """
                INSERT INTO `episode_progress` (
                    `episodeKey`, `mediaKey`, `seasonNumber`, `episodeNumber`, `episodeTitle`,
                    `positionMs`, `durationMs`, `watched`, `updatedAt`
                ) VALUES (
                    'tt0903747:2:5', 'CINEMETA_SERIES:tt0903747', 2, 5, 'Breakage',
                    120000, 2800000, 0, 77777
                )
                """.trimIndent(),
            )
            v12.execSQL(
                """
                INSERT INTO `anime_collection` (
                    `anilistId`, `title`, `status`, `lastWatchedEpisodeNumber`, `lastPositionMs`, `updatedAt`
                ) VALUES (
                    21, 'One Piece', 'WATCHING', 12, 95000, 88888
                )
                """.trimIndent(),
            )
            v12.execSQL(
                """
                INSERT INTO `offline_downloads` (
                    `downloadId`, `mediaId`, `mediaType`, `mediaSource`, `title`,
                    `streamUrl`, `mimeType`, `qualityLabel`, `audioLanguage`,
                    `bytesDownloaded`, `totalBytes`, `status`, `createdAt`
                ) VALUES (
                    'dl_saved_1', 'tt0133093', 'MOVIE', 'CINEMETA_MOVIE', 'The Matrix',
                    'https://cdn.example/matrix.mp4', 'video/mp4', '1080p', 'English',
                    500000, 500000, 'COMPLETED', 99999
                )
                """.trimIndent(),
            )
        }
        helper.close()

        val migrated = Room.databaseBuilder(context, OmniDatabase::class.java, dbName)
            .addMigrations(*OmniDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            // Legacy stream cache tables MUST be dropped
            migrated.openHelper.writableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('media_stream_cache','anime_stream_cache')",
            ).use { cursor ->
                assertEquals(0, cursor.count)
            }

            // Durable user tables MUST preserve all rows
            val watchItem = migrated.watchlistDao().getAllSnapshot()
            assertEquals(1, watchItem.size)
            assertEquals("The Matrix", watchItem.first().title)

            val historyItem = migrated.playbackHistoryDao().getByMediaKey("CINEMETA_MOVIE:tt0133093")
            assertNotNull(historyItem)
            assertEquals(420_000L, historyItem!!.positionMs)

            val collectionItem = migrated.mediaCollectionDao().getEntry("CINEMETA_SERIES:tt0903747")
            assertNotNull(collectionItem)
            assertEquals("Breaking Bad", collectionItem!!.title)

            val epProg = migrated.episodeProgressDao().getEpisode("tt0903747:2:5")
            assertNotNull(epProg)
            assertEquals("Breakage", epProg!!.episodeTitle)

            val animeEntry = migrated.animeCollectionDao().getEntry(21)
            assertNotNull(animeEntry)
            assertEquals("One Piece", animeEntry!!.title)

            val downloadEntry = migrated.offlineDownloadDao().getById("dl_saved_1")
            assertNotNull(downloadEntry)
            assertEquals(DownloadStatus.COMPLETED.name, downloadEntry!!.status)
        } finally {
            migrated.close()
            context.deleteDatabase(dbName)
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(25L)
        }
    }

    private fun makeResponse(
        request: Request,
        code: Int,
        bodyText: String,
        contentType: String,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("HTTP $code")
        .body(bodyText.toResponseBody(contentType.toMediaType()))
        .build()

    private fun emptyArchiveApi(): ArchiveApi = object : ArchiveApi {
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

    private fun emptyIptvApi(): IptvApi = object : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
        override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
    }

    private fun createV1Tables(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `cached_catalog` (
                `section` TEXT NOT NULL,
                `mediaKey` TEXT NOT NULL,
                `exactId` TEXT NOT NULL,
                `source` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `subtitle` TEXT NOT NULL,
                `overview` TEXT NOT NULL,
                `posterUrl` TEXT,
                `backdropUrl` TEXT,
                `year` TEXT,
                `rating` REAL,
                `durationSeconds` INTEGER,
                `sortOrder` INTEGER NOT NULL,
                `cachedAt` INTEGER NOT NULL,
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
                `mediaKey` TEXT NOT NULL,
                `exactId` TEXT NOT NULL,
                `source` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `subtitle` TEXT NOT NULL,
                `overview` TEXT NOT NULL,
                `posterUrl` TEXT,
                `backdropUrl` TEXT,
                `year` TEXT,
                `rating` REAL,
                `durationSeconds` INTEGER,
                `addedAt` INTEGER NOT NULL,
                PRIMARY KEY(`mediaKey`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `playback_history` (
                `mediaKey` TEXT NOT NULL,
                `exactId` TEXT NOT NULL,
                `source` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `subtitle` TEXT NOT NULL,
                `posterUrl` TEXT,
                `backdropUrl` TEXT,
                `positionMs` INTEGER NOT NULL,
                `durationMs` INTEGER NOT NULL,
                `isLive` INTEGER NOT NULL,
                `completed` INTEGER NOT NULL,
                `lastWatchedAt` INTEGER NOT NULL,
                PRIMARY KEY(`mediaKey`)
            )
            """.trimIndent(),
        )
    }
}
