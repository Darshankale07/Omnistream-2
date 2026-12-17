package com.example

import android.content.Context
import android.content.Intent
import androidx.media3.common.TrackSelectionParameters
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.VideoQualityOption
import com.example.core.ApkInstallerHelper
import com.example.core.AppUpdateRepository
import com.example.core.AppUpdateUiState
import com.example.core.DebridServiceType
import com.example.core.MobileDataSaverPolicy
import com.example.core.SecretCrypto
import com.example.core.SecureSettingsStore
import com.example.core.SemverComparator
import com.example.core.SettingsBackupManager
import com.example.data.local.OmniDatabase
import com.example.data.local.entity.ContentReactionEntity
import com.example.data.local.entity.ContentReactionType
import com.example.data.local.entity.EpisodeProgressEntity
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.remote.DohProviderOption
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.repository.LibraryRepository
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamQualityOption
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.player.PipActionController
import com.example.ui.player.PipRemoteCommand
import com.example.ui.player.buildQualityTrackSelectionParameters
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UpdaterBackupPipAndDataSaverTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private lateinit var settingsStore: SecureSettingsStore
    private lateinit var libraryRepository: LibraryRepository
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    private val passThroughCrypto = object : SecretCrypto {
        override fun encrypt(plainText: String): String = "enc:$plainText"
        override fun decrypt(cipherPayload: String): String? =
            cipherPayload.removePrefix("enc:").takeIf { cipherPayload.startsWith("enc:") }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsStore = SecureSettingsStore(context, crypto = passThroughCrypto)
        libraryRepository = LibraryRepository(
            watchlistDao = db.watchlistDao(),
            playbackHistoryDao = db.playbackHistoryDao(),
            mediaCollectionDao = db.mediaCollectionDao(),
            episodeProgressDao = db.episodeProgressDao(),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun semverComparator_handlesTagsPatchAndPrereleaseCorrectly() {
        assertTrue(SemverComparator.isNewerVersion("v1.1.0", "1.0"))
        assertTrue(SemverComparator.isNewerVersion("v2.0.0", "v1.9.9"))
        assertTrue(SemverComparator.isNewerVersion("1.2.4", "1.2.3"))
        assertTrue(SemverComparator.isNewerVersion("1.2.0", "1.2.0-beta.1"))
        assertFalse(SemverComparator.isNewerVersion("v1.0.0", "1.0"))
        assertFalse(SemverComparator.isNewerVersion("v0.9.5", "1.0"))
        assertFalse(SemverComparator.isNewerVersion("1.2.0-rc.1", "1.2.0"))
    }

    @Test
    fun appUpdateRepository_parsesGithubRelease_respects12hThrottle_andDownloadsApk() = runBlocking {
        val apiHits = AtomicInteger(0)
        val fakeApkPayload = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "FAKE_OMNISTREAM_APK_PAYLOAD".toByteArray()
        val releaseJson = """
            {
              "tag_name": "v2.4.0",
              "name": "OmniStream v2.4.0",
              "body": "Added Auto-PiP actions and Mobile Data Saver.",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/Darshankale07/Omnistream-2/releases/tag/v2.4.0",
              "published_at": "2026-12-14T10:00:00Z",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/Darshankale07/Omnistream-2/releases/download/v2.4.0/checksums.txt",
                  "size": 128
                },
                {
                  "name": "omnistream-v2.4.0-release.apk",
                  "browser_download_url": "https://github.com/Darshankale07/Omnistream-2/releases/download/v2.4.0/omnistream-v2.4.0-release.apk",
                  "size": ${fakeApkPayload.size}
                }
              ]
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    when {
                        url.endsWith("/releases/latest") -> {
                            apiHits.incrementAndGet()
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(releaseJson.toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                        url.endsWith(".apk") -> {
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(fakeApkPayload.toResponseBody("application/vnd.android.package-archive".toMediaType()))
                                .build()
                        }
                        else -> error("Unexpected URL: $url")
                    }
                },
            )
            .build()

        var nowMs = 1_700_000_000_000L
        settingsStore.saveLastUpdateCheckMs(0L)
        settingsStore.saveDismissedUpdateTag(null)

        val repo = AppUpdateRepository(
            context = context,
            httpClient = client,
            moshi = moshi,
            settingsStore = settingsStore,
            currentVersionProvider = { "1.0" },
            currentVersionCodeProvider = { 1L },
            archiveInspector = {
                com.example.core.ApkArchiveMetadata(
                    packageName = context.packageName,
                    versionName = "2.4.0",
                    versionCode = 10240L,
                )
            },
            canInstallPackagesProvider = { true },
            clock = { nowMs },
        )

        val firstCheck = repo.checkForUpdate(force = false)
        assertTrue(firstCheck is AppUpdateUiState.Available)
        val info = (firstCheck as AppUpdateUiState.Available).update
        assertEquals("v2.4.0", info.tagName)
        assertEquals("omnistream-v2.4.0-release.apk", info.apkFileName)
        assertEquals(1, apiHits.get())

        // Within 12 hours, non-forced launch check must be throttled
        nowMs += 6L * 60L * 60L * 1000L
        repo.checkForUpdate(force = false)
        assertEquals(1, apiHits.get())

        // Manual check (force = true) bypasses the 12-hour throttle
        repo.checkForUpdate(force = true)
        assertEquals(2, apiHits.get())

        // Download APK into cacheDir/updates/ and build FileProvider install intent
        val downloadResult = repo.downloadUpdateApk(info)
        assertTrue(downloadResult is AppUpdateUiState.ReadyToInstall)
        val apkFile = (downloadResult as AppUpdateUiState.ReadyToInstall).apkFile
        assertTrue(apkFile.exists())
        assertEquals("omnistream-v2.4.0.apk", apkFile.name)
        assertEquals(File(context.cacheDir, AppUpdateRepository.UPDATES_CACHE_DIR), apkFile.parentFile)
        assertEquals(fakeApkPayload.size.toLong(), apkFile.length())

        val installIntent = ApkInstallerHelper.buildInstallApkIntent(context, apkFile)
        assertEquals(Intent.ACTION_VIEW, installIntent.action)
        assertEquals(ApkInstallerHelper.APK_MIME_TYPE, installIntent.type)
        assertNotNull(installIntent.data)
        assertTrue(installIntent.data.toString().contains("${context.packageName}.fileprovider"))
    }

    @Test
    fun backupRestore_roundTripsHistoryMyListEpisodeProgressReactionsAndPrefs_withStrictIsolation() = runBlocking {
        // Seed preferences + sensitive secrets (which must NEVER be exported)
        settingsStore.savePreferredAudioLanguage(AudioLanguagePreference.HINDI)
        settingsStore.saveAnimeAudioMode(AnimeAudioTrack.HINDI)
        settingsStore.savePreferredSubtitleLanguage(SubtitleLanguagePreference.ENGLISH)
        settingsStore.saveDohProvider(DohProviderOption.ADGUARD)
        settingsStore.setMobileDataSaverEnabled(true)
        settingsStore.setMobileDataSaverMaxQuality(MobileDataSaverPolicy.CAP_720P)
        settingsStore.setAutoSkipIntrosAndRecaps(true)
        settingsStore.saveTmdbApiKey("SECRET_TMDB_KEY_999")
        settingsStore.saveDebridToken(DebridServiceType.REAL_DEBRID, "SECRET_DEBRID_TOKEN_888")
        settingsStore.saveParentalPin("4321")

        // Seed My List (`watchlist`) with Movie A ONLY
        val myListMovie = MediaItem(
            exactId = "tt1375666",
            source = MediaSource.TMDB_MOVIE,
            title = "Inception",
            subtitle = "Sci-Fi Thriller",
            posterUrl = "https://image.tmdb.org/t/p/w500/inception.jpg",
            year = "2010",
        )
        libraryRepository.toggleWatchlist(myListMovie)

        // Seed Watch History (`playback_history`) with Series B ONLY (must NEVER appear in My List!)
        db.playbackHistoryDao().upsert(
            PlaybackHistoryEntity(
                mediaKey = "${MediaSource.TMDB_TV.name}:tt0944947",
                exactId = "tt0944947",
                source = MediaSource.TMDB_TV.name,
                title = "Game of Thrones",
                subtitle = "S1E2",
                posterUrl = "https://image.tmdb.org/t/p/w500/got.jpg",
                backdropUrl = null,
                positionMs = 1_240_000L,
                durationMs = 3_300_000L,
                isLive = false,
                completed = false,
                lastWatchedAt = 1_700_000_500_000L,
                seasonNumber = 1,
                episodeNumber = 2,
            ),
        )

        // Seed Episode Progress
        db.episodeProgressDao().upsert(
            EpisodeProgressEntity(
                episodeKey = "TMDB_TV:tt0944947:S1E2",
                mediaKey = "TMDB_TV:tt0944947",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeTitle = "The Kingsroad",
                positionMs = 1_240_000L,
                durationMs = 3_300_000L,
                watched = false,
                updatedAt = 1_700_000_500_000L,
            ),
        )

        // Seed Content Reaction
        db.contentReactionDao().upsert(
            ContentReactionEntity(
                mediaId = myListMovie.mediaKey,
                mediaType = "MOVIE",
                title = "Inception",
                reaction = ContentReactionType.LOVE.name,
                genresJson = "[\"Sci-Fi\"]",
                language = "en",
                studioOrCast = "Christopher Nolan",
                updatedAt = 1_700_000_600_000L,
            ),
        )

        val backupManager = SettingsBackupManager(
            context = context,
            settingsStore = settingsStore,
            libraryRepository = libraryRepository,
            playbackHistoryDao = db.playbackHistoryDao(),
            episodeProgressDao = db.episodeProgressDao(),
            contentReactionDao = db.contentReactionDao(),
        )

        val exportedJson = backupManager.buildExportJson()

        // Secrets & PIN hash MUST NOT leak into backup JSON
        assertFalse(exportedJson.contains("SECRET_TMDB_KEY_999"))
        assertFalse(exportedJson.contains("SECRET_DEBRID_TOKEN_888"))
        assertFalse(exportedJson.contains("parental_pin"))
        assertTrue(exportedJson.contains("\"schemaVersion\": 2"))

        // Clear all local tables & reset prefs to prove a full clean restore
        db.watchlistDao().delete(myListMovie.mediaKey)
        db.playbackHistoryDao().clearAll()
        db.episodeProgressDao().clearAll()
        db.contentReactionDao().clearAll()
        settingsStore.saveDohProvider(DohProviderOption.CLOUDFLARE)
        settingsStore.setMobileDataSaverEnabled(false)
        settingsStore.setMobileDataSaverMaxQuality(MobileDataSaverPolicy.CAP_480P)
        settingsStore.savePreferredAudioLanguage(AudioLanguagePreference.ENGLISH)

        val summary = backupManager.restoreFromJson(exportedJson)

        assertEquals(1, summary.restoredWatchlistCount)
        assertEquals(1, summary.restoredWatchHistoryCount)
        assertEquals(1, summary.restoredEpisodeProgressCount)
        assertEquals(1, summary.restoredReactionsCount)
        assertTrue(summary.restoredPreferences)

        // Verify strict Watch History vs My List isolation after restore
        val restoredWatchlist = db.watchlistDao().getAllSnapshot()
        val restoredHistory = db.playbackHistoryDao().getAllSnapshot()
        assertEquals(listOf(myListMovie.mediaKey), restoredWatchlist.map { it.mediaKey })
        assertEquals(listOf("TMDB_TV:tt0944947"), restoredHistory.map { it.mediaKey })
        assertNull(db.watchlistDao().getByMediaKey("TMDB_TV:tt0944947"))
        assertNull(db.playbackHistoryDao().getByMediaKey(myListMovie.mediaKey))

        // Verify Episode Progress, Reaction, and Preferences restored cleanly
        val restoredEp = db.episodeProgressDao().getEpisode("TMDB_TV:tt0944947:S1E2")
        assertNotNull(restoredEp)
        assertEquals(1_240_000L, restoredEp?.positionMs)
        assertEquals(ContentReactionType.LOVE.name, db.contentReactionDao().getByMediaId(myListMovie.mediaKey)?.reaction)
        assertEquals(DohProviderOption.ADGUARD, settingsStore.dohProvider.first())
        assertEquals(AudioLanguagePreference.HINDI, settingsStore.preferredAudioLanguage.first())
        assertEquals(AnimeAudioTrack.HINDI, settingsStore.animeAudioMode.first())
        assertTrue(settingsStore.mobileDataSaverEnabled.first())
        assertEquals(MobileDataSaverPolicy.CAP_720P, settingsStore.mobileDataSaverMaxQuality.first())
    }

    @Test
    fun mobileDataSaver_capsQualityOnMeteredAndRestoresUncappedOnWifi() = runBlocking {
        // 1. Policy unit assertions
        assertNull(
            MobileDataSaverPolicy.resolveMaxVideoHeight(
                dataSaverEnabled = false,
                configuredCapHeight = 480,
                isMeteredOrCellular = true,
            ),
        )
        assertEquals(
            480,
            MobileDataSaverPolicy.resolveMaxVideoHeight(
                dataSaverEnabled = true,
                configuredCapHeight = 480,
                isMeteredOrCellular = true,
            ),
        )
        assertEquals(
            720,
            MobileDataSaverPolicy.resolveMaxVideoHeight(
                dataSaverEnabled = true,
                configuredCapHeight = 720,
                isMeteredOrCellular = true,
            ),
        )
        assertNull(
            MobileDataSaverPolicy.resolveMaxVideoHeight(
                dataSaverEnabled = true,
                configuredCapHeight = 480,
                isMeteredOrCellular = false, // Wi-Fi / unmetered
            ),
        )

        // 2. Media3 TrackSelectionParameters capping vs. Wi-Fi restoration
        val meteredParams = buildQualityTrackSelectionParameters(
            current = TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT,
            option = VideoQualityOption.AUTO,
            mobileDataSaverCapHeight = 480,
        )
        assertEquals(480, meteredParams.maxVideoHeight)
        assertEquals(854, meteredParams.maxVideoWidth)

        val wifiParams = buildQualityTrackSelectionParameters(
            current = meteredParams,
            option = VideoQualityOption.AUTO,
            mobileDataSaverCapHeight = null,
        )
        assertEquals(Int.MAX_VALUE, wifiParams.maxVideoHeight)
        assertEquals(Int.MAX_VALUE, wifiParams.maxVideoWidth)

        // 3. StreamOrchestrator auto-selection caps at 480p on metered cellular and picks 1080p on Wi-Fi
        val multiQualityProvider = object : MediaStreamProvider {
            override val providerId: String = "test_multi_quality"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

            override suspend fun resolveEpisodeStream(
                tmdbId: Long,
                seasonNumber: Int,
                episodeNumber: Int,
            ): PlaybackResolutionResult = resolveEpisodeByExactId(
                tmdbId.toString(),
                MediaSource.TMDB_TV,
                seasonNumber,
                episodeNumber,
            )

            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult {
                val qualities = listOf(
                    StreamQualityOption(
                        label = "1080p Full HD",
                        resolutionHeight = 1080,
                        streamUrl = "https://cdn.example.com/movie/1080p.m3u8",
                    ),
                    StreamQualityOption(
                        label = "720p HD",
                        resolutionHeight = 720,
                        streamUrl = "https://cdn.example.com/movie/720p.m3u8",
                    ),
                    StreamQualityOption(
                        label = "480p SD",
                        resolutionHeight = 480,
                        streamUrl = "https://cdn.example.com/movie/480p.m3u8",
                    ),
                )
                return PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        streamUrl = "https://cdn.example.com/movie/1080p.m3u8",
                        mimeType = "application/x-mpegURL",
                        title = "Test Movie",
                        durationSeconds = 5400L,
                        isLive = false,
                        providerId = providerId,
                        availableQualities = qualities,
                    ),
                )
            }

            override suspend fun resolveEpisodeByExactId(
                exactId: String,
                source: MediaSource,
                seasonNumber: Int,
                episodeNumber: Int,
            ): PlaybackResolutionResult = resolveMovieByExactId(exactId, source)
        }

        var currentCap: Int? = 480
        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(multiQualityProvider) },
            maxVideoHeightCapProvider = { currentCap },
        )

        val meteredRes = orchestrator.resolveStream(
            source = MediaSource.TMDB_MOVIE,
            exactId = "tt1375666",
            forceRefresh = true,
        )
        assertTrue(meteredRes is PlaybackResolutionResult.Success)
        assertEquals(
            "https://cdn.example.com/movie/480p.m3u8",
            (meteredRes as PlaybackResolutionResult.Success).playback.streamUrl,
        )

        // Switch to Wi-Fi (uncapped) -> restores 1080p stream automatically
        currentCap = null
        val wifiRes = orchestrator.resolveStream(
            source = MediaSource.TMDB_MOVIE,
            exactId = "tt1375666",
            forceRefresh = true,
        )
        assertTrue(wifiRes is PlaybackResolutionResult.Success)
        assertEquals(
            "https://cdn.example.com/movie/1080p.m3u8",
            (wifiRes as PlaybackResolutionResult.Success).playback.streamUrl,
        )
    }

    @Test
    fun pipActionController_dispatchesPlayPauseAndForward10sCommands() = runBlocking {
        val controller = PipActionController()
        val received = mutableListOf<PipRemoteCommand>()
        val firstJob = async {
            received += controller.commands.first()
        }
        kotlinx.coroutines.yield()
        controller.dispatch(PipRemoteCommand.FORWARD_10S)
        firstJob.await()
        assertEquals(listOf(PipRemoteCommand.FORWARD_10S), received)
    }
}
