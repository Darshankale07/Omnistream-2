package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadStatus
import com.example.data.download.DownloadedSubtitleTrack
import com.example.data.local.OmniDatabase
import com.example.data.local.dao.MediaStreamCacheDao
import com.example.data.local.entity.MediaStreamCacheEntity
import com.example.data.local.entity.OfflineDownloadEntity
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.MovieBoxStreamProvider
import com.example.data.remote.provider.ProviderCircuitBreaker
import com.example.data.remote.provider.StreamOrchestrator
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MovieBoxAndDownloadsTest {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    // -------------------------------------------------------------------------
    // 1. Room MIGRATION_6_7 Non-Destructive Upgrade Test (v6 -> v7)
    // -------------------------------------------------------------------------

    @Test
    fun `room migration 6 to 7 preserves stream cache rows adds cookieHeader and creates offline_downloads`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "omnistream_migration_6_7_test.db"
        context.deleteDatabase(dbName)

        val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        createV1CoreTables(db)
                        OmniDatabase.MIGRATION_1_2.migrate(db)
                        OmniDatabase.MIGRATION_2_3.migrate(db)
                        OmniDatabase.MIGRATION_3_4.migrate(db)
                        OmniDatabase.MIGRATION_4_5.migrate(db)
                        OmniDatabase.MIGRATION_5_6.migrate(db)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            )
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
        helper.writableDatabase.use { v6Db ->
            v6Db.execSQL(
                """
                INSERT INTO `media_stream_cache` (
                    `cacheKey`, `tmdbId`, `mediaType`, `seasonNumber`, `episodeNumber`,
                    `providerId`, `streamUrl`, `mimeType`, `refererHeader`, `originHeader`,
                    `userAgentHeader`, `subtitlesJson`, `cachedAt`, `expiresAt`,
                    `contentId`, `audioVariant`, `variantsJson`
                ) VALUES (
                    'movie:tt29383379', 0, 'CINEMETA_MOVIE', 0, 0,
                    'moviebox_primary', 'https://cdn.example.com/marco/1080p.mp4', 'video/mp4',
                    'https://moviebox.example.com/', NULL, NULL, '[]', 1000, 9999999999999,
                    'tt29383379', 'dub-hi', '[]'
                )
                """.trimIndent(),
            )
            v6Db.execSQL(
                """
                INSERT INTO `anime_stream_cache` (
                    `cacheKey`, `anilistId`, `episodeId`, `audioTrack`, `providerId`,
                    `primaryUrl`, `payloadJson`, `cachedAt`, `expiresAt`,
                    `refererHeader`, `originHeader`, `userAgentHeader`, `subtitlesJson`
                ) VALUES (
                    '16498:ep1:SUB', 16498, 'ep1', 'SUB', 'anivexa',
                    'https://cdn.anime.example/ep1/master.m3u8', '[]', 1000, 9999999999999,
                    'https://anivexa.example/', NULL, NULL, '[]'
                )
                """.trimIndent(),
            )
        }
        helper.close()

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
            val restoredMedia = migratedDb.mediaStreamCacheDao().getByKey("movie:tt29383379")
            assertNotNull(restoredMedia)
            assertEquals("https://cdn.example.com/marco/1080p.mp4", restoredMedia!!.streamUrl)
            assertNull(restoredMedia.cookieHeader)

            migratedDb.mediaStreamCacheDao().upsert(restoredMedia.copy(cookieHeader = "signCookie=abc123"))
            assertEquals(
                "signCookie=abc123",
                migratedDb.mediaStreamCacheDao().getByKey("movie:tt29383379")?.cookieHeader,
            )

            val restoredAnime = migratedDb.animeStreamCacheDao().getValidStream("16498:ep1:SUB", nowMs = 2000L)
            assertNotNull(restoredAnime)
            assertNull(restoredAnime!!.cookieHeader)

            // Verify new offline_downloads table supports full insert & query
            val dlEntity = OfflineDownloadEntity(
                downloadId = "dl_movie_tt29383379_main_hindi",
                mediaId = "tt29383379",
                mediaType = DownloadMediaType.MOVIE.name,
                mediaSource = MediaSource.CINEMETA_MOVIE.name,
                title = "Marco",
                posterUrl = "https://cdn.example.com/marco.jpg",
                streamUrl = "https://cdn.example.com/marco/720p.mp4",
                mimeType = "video/mp4",
                qualityLabel = "720p HD",
                audioLanguage = "Hindi Dub",
                cookieHeader = "signCookie=abc123",
                bytesDownloaded = 150_000_000L,
                totalBytes = 450_000_000L,
                status = DownloadStatus.DOWNLOADING.name,
                createdAt = 1_700_000_000L,
            )
            migratedDb.offlineDownloadDao().upsert(dlEntity)
            val savedDl = migratedDb.offlineDownloadDao().getById("dl_movie_tt29383379_main_hindi")
            assertNotNull(savedDl)
            assertEquals("Marco", savedDl!!.title)
            assertEquals("signCookie=abc123", savedDl.cookieHeader)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    // -------------------------------------------------------------------------
    // 2. MovieBoxStreamProvider JSON, Cookie, Multi-Quality & Captions Parsing
    // -------------------------------------------------------------------------

    @Test
    fun `moviebox provider parses episodes multi-quality mp4 dash hls streams signCookie and captions`() = runTest {
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (code, contentType, body) = when {
                    url.contains("/episodes/tt0903747") -> Triple(
                        200,
                        "application/json",
                        """
                        {
                          "subjectId": "tt0903747",
                          "seasons": [
                            {
                              "season": 1,
                              "episodes": [
                                {"episode": 1, "title": "Pilot", "durationMinutes": 58, "thumbnail": "https://cdn.mb.example/s1e1.jpg"},
                                {"episode": 2, "title": "Cat's in the Bag...", "durationMinutes": 48}
                              ]
                            }
                          ]
                        }
                        """.trimIndent(),
                    )

                    url.contains("/api/stream/tt0903747/captions") -> Triple(
                        200,
                        "application/json",
                        """
                        {
                          "captions": [
                            {"id": "c1", "lang": "en", "lanName": "English", "url": "https://cdn.mb.example/subs/en.vtt"},
                            {"id": "c2", "lang": "hi", "lanName": "Hindi", "url": "https://cdn.mb.example/subs/hi.srt"},
                            {"id": "c3", "lang": "bad", "lanName": "Insecure", "url": "http://insecure.example/bad.vtt"}
                          ]
                        }
                        """.trimIndent(),
                    )

                    url.contains("/api/stream/tt0903747") -> Triple(
                        200,
                        "application/json",
                        """
                        {
                          "subjectId": "tt0903747",
                          "stream_id": "str_987",
                          "title": "Breaking Bad S1E1",
                          "signCookie": "session_token_xyz",
                          "headers": {
                            "Referer": "https://moviebox.example.com/watch",
                            "Origin": "https://moviebox.example.com"
                          },
                          "streams": [
                            {"quality": "1080p", "url": "https://cdn.mb.example/bb/1080p.mp4", "sizeBytes": 620000000},
                            {"quality": "720p", "url": "https://cdn.mb.example/bb/720p.mpd", "sizeBytes": 310000000},
                            {"quality": "360p", "url": "https://cdn.mb.example/bb/360p.m3u8", "sizeBytes": 120000000}
                          ],
                          "dubs": [
                            {"id": "dub_en", "label": "English", "lang": "en", "url": "https://cdn.mb.example/bb/en/1080p.mp4"},
                            {"id": "dub_hi", "label": "Hindi Dub", "lang": "hi", "url": "https://cdn.mb.example/bb/hi/1080p.mp4"}
                          ]
                        }
                        """.trimIndent(),
                    )

                    else -> Triple(404, "application/json", """{"error":"not found"}""")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(contentType.toMediaType()))
                    .build()
            }
            .build()

        val provider = MovieBoxStreamProvider(
            httpClient = mockClient,
            moshi = moshi,
            baseUrlProvider = { "https://moviebox.example.com" },
            providerId = "moviebox_primary",
        )

        val breakdown = provider.getEpisodesBreakdown("tt0903747")
        assertNotNull(breakdown)
        assertEquals(1, breakdown!!.seasons.size)
        assertEquals(2, breakdown.episodesBySeason[1]?.size)
        assertEquals("Pilot", breakdown.episodesBySeason[1]?.first()?.title)

        val res = provider.resolveEpisodeByExactId(
            exactId = "tt0903747",
            source = MediaSource.CINEMETA_SERIES,
            seasonNumber = 1,
            episodeNumber = 1,
        )
        assertTrue(res is PlaybackResolutionResult.Success)
        val playback = (res as PlaybackResolutionResult.Success).playback

        assertEquals("https://cdn.mb.example/bb/1080p.mp4", playback.streamUrl)
        assertEquals("video/mp4", playback.mimeType)
        assertEquals("signCookie=session_token_xyz", playback.headers.cookie)
        assertEquals("https://moviebox.example.com/watch", playback.headers.referer)
        assertEquals("https://moviebox.example.com", playback.headers.origin)

        // Multi-quality options including MP4, DASH (.mpd), and HLS (.m3u8)
        assertEquals(3, playback.availableQualities.size)
        assertEquals("application/dash+xml", playback.availableQualities[1].mimeType)
        assertEquals("application/x-mpegURL", playback.availableQualities[2].mimeType)
        assertEquals(620_000_000L, playback.availableQualities[0].sizeBytes)

        // Audio dub variants
        assertEquals(2, playback.availableAudioVariants.size)
        assertTrue(playback.availableAudioVariants.any { it.languageCode == "hi" })

        // Captions parsed from /captions endpoint and non-HTTPS filtered out
        assertEquals(2, playback.externalSubtitles.size)
        assertEquals("text/vtt", playback.externalSubtitles[0].mimeType)
        assertEquals("application/x-subrip", playback.externalSubtitles[1].mimeType)
    }

    // -------------------------------------------------------------------------
    // 3. Anti-Bot HTML Challenge & HTTP 403 Circuit-Breaker Failover
    // -------------------------------------------------------------------------

    @Test
    fun `anti-bot html block page and 403 immediately trip 5m circuit breaker and fail over to fallback`() = runTest {
        var nowMs = 5_000_000L
        val breaker = ProviderCircuitBreaker(
            circuitOpenDurationMs = 5L * 60L * 1000L,
            consecutiveFailureThreshold = 2,
            clock = { nowMs },
        )

        var blockedProviderCalls = 0
        val antiBotClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                blockedProviderCalls++
                val htmlChallenge = """
                    <!DOCTYPE html>
                    <html><head><title>Just a moment...</title></head>
                    <body>Checking your browser before accessing moviebox — Cloudflare Ray ID</body></html>
                """.trimIndent()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html; charset=utf-8")
                    .body(htmlChallenge.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()

        val blockedMovieBox = MovieBoxStreamProvider(
            httpClient = antiBotClient,
            moshi = moshi,
            baseUrlProvider = { "https://blocked.moviebox.example" },
            providerId = "moviebox_blocked",
        )

        var fallbackCalls = 0
        val healthyFallback = object : MediaStreamProvider {
            override val providerId: String = "healthy_mirror"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) = resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                resolveEpisodeByExactId(tmdbId.toString(), MediaSource.TMDB_TV, seasonNumber, episodeNumber)

            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult {
                kotlinx.coroutines.delay(40L)
                fallbackCalls++
                return PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Marco",
                        streamUrl = "https://mirror.example.com/marco/master.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 8700L,
                        isLive = false,
                        providerId = providerId,
                    ),
                )
            }

            override suspend fun resolveEpisodeByExactId(
                exactId: String,
                source: MediaSource,
                seasonNumber: Int,
                episodeNumber: Int,
            ) = resolveMovieByExactId(exactId, source)
        }

        // First verify provider directly surfaces ANTI_BOT_OR_BLOCKED on HTML challenge
        val directResult = blockedMovieBox.resolveMovieByExactId("tt29383379", MediaSource.CINEMETA_MOVIE)
        assertTrue(directResult is PlaybackResolutionResult.Failure)
        assertEquals(
            PlaybackErrorReason.ANTI_BOT_OR_BLOCKED,
            (directResult as PlaybackResolutionResult.Failure).reason,
        )

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(blockedMovieBox, healthyFallback) },
            streamCacheDao = FakeMediaStreamCacheDao(),
            moshi = moshi,
            circuitBreaker = breaker,
            clock = { nowMs },
        )

        // Orchestrator hits anti-bot block on moviebox_blocked -> immediately trips 5m circuit & fails over to healthy_mirror
        val orchestrated = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt29383379",
        )
        assertTrue(orchestrated is PlaybackResolutionResult.Success)
        assertEquals("healthy_mirror", (orchestrated as PlaybackResolutionResult.Success).playback.providerId)
        assertTrue(breaker.isCircuitOpen("moviebox_blocked"))
        assertEquals(1, fallbackCalls)

        // Second request skips blocked provider entirely while circuit is open
        val callsBeforeSecond = blockedProviderCalls
        val second = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt15398776",
        )
        assertTrue(second is PlaybackResolutionResult.Success)
        assertEquals("healthy_mirror", (second as PlaybackResolutionResult.Success).playback.providerId)
        assertEquals(callsBeforeSecond, blockedProviderCalls)

        // Also verify HTTP 403 immediately trips circuit breaker
        breaker.recordFailure("http403_provider", httpStatus = 403)
        assertTrue(breaker.isCircuitOpen("http403_provider"))
        nowMs += (5L * 60L * 1000L) + 1_000L
        assertFalse(breaker.isCircuitOpen("http403_provider"))
    }

    // -------------------------------------------------------------------------
    // 4. Offline Download State Transitions (QUEUED -> DOWNLOADING -> PAUSED -> COMPLETED)
    // -------------------------------------------------------------------------

    @Test
    fun `offline download dao tracks queued downloading paused completed transitions subtitles and deletion`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = db.offlineDownloadDao()
            val downloadId = "dl_series_tt0903747_s1_e1_hindi"

            // 1. QUEUED
            dao.upsert(
                OfflineDownloadEntity(
                    downloadId = downloadId,
                    mediaId = "tt0903747",
                    mediaType = DownloadMediaType.SERIES.name,
                    mediaSource = MediaSource.CINEMETA_SERIES.name,
                    title = "Breaking Bad • S1E1",
                    season = 1,
                    episode = 1,
                    streamUrl = "https://cdn.mb.example/bb/s1e1_720p.mp4",
                    mimeType = "video/mp4",
                    qualityLabel = "720p HD",
                    audioLanguage = "Hindi Dub",
                    bytesDownloaded = 0L,
                    totalBytes = 200_000_000L,
                    status = DownloadStatus.QUEUED.name,
                    createdAt = 1000L,
                ),
            )
            assertEquals(DownloadStatus.QUEUED.name, dao.getById(downloadId)?.status)
            assertNull(dao.getCompletedForMedia("tt0903747", 1, 1))

            // 2. DOWNLOADING
            dao.updateProgress(
                downloadId = downloadId,
                bytesDownloaded = 80_000_000L,
                totalBytes = 200_000_000L,
                status = DownloadStatus.DOWNLOADING.name,
            )
            val downloading = dao.getById(downloadId)!!
            assertEquals(DownloadStatus.DOWNLOADING.name, downloading.status)
            assertEquals(80_000_000L, downloading.bytesDownloaded)
            assertEquals(80_000_000L, dao.observeTotalBytes().first())

            // 3. PAUSED
            dao.updateStatus(downloadId, DownloadStatus.PAUSED.name)
            assertEquals(DownloadStatus.PAUSED.name, dao.getById(downloadId)?.status)

            // 4. COMPLETED + local offline subtitle tracks attached
            dao.updateProgress(
                downloadId = downloadId,
                bytesDownloaded = 200_000_000L,
                totalBytes = 200_000_000L,
                status = DownloadStatus.COMPLETED.name,
            )
            val subListType = Types.newParameterizedType(List::class.java, DownloadedSubtitleTrack::class.java)
            val subsJson = moshi.adapter<List<DownloadedSubtitleTrack>>(subListType).toJson(
                listOf(
                    DownloadedSubtitleTrack(
                        label = "English",
                        localPath = "/data/user/0/com.example/files/offline_subtitles/en.vtt",
                        mimeType = "text/vtt",
                        language = "en",
                    ),
                ),
            )
            dao.updateLocalSubtitles(downloadId, subsJson)

            val completed = dao.getCompletedForMedia("tt0903747", 1, 1)
            assertNotNull(completed)
            assertEquals(DownloadStatus.COMPLETED.name, completed!!.status)
            assertEquals(200_000_000L, completed.bytesDownloaded)
            assertTrue(completed.localSubtitlePaths.contains("en.vtt"))

            // 5. Delete & verify empty
            dao.deleteById(downloadId)
            assertTrue(dao.observeAll().first().isEmpty())
            assertEquals(0L, dao.observeTotalBytes().first())
        } finally {
            db.close()
        }
    }

    private fun createV1CoreTables(db: SupportSQLiteDatabase) {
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

    private class FakeMediaStreamCacheDao : MediaStreamCacheDao {
        private val store = LinkedHashMap<String, MediaStreamCacheEntity>()
        override suspend fun getByKey(cacheKey: String): MediaStreamCacheEntity? = store[cacheKey]
        override suspend fun upsert(entity: MediaStreamCacheEntity) {
            store[entity.cacheKey] = entity
        }

        override suspend fun deleteByKey(cacheKey: String) {
            store.remove(cacheKey)
        }

        override suspend fun deleteExpired(nowMs: Long) {
            store.values.filter { it.expiresAt <= nowMs }.map { it.cacheKey }.forEach { store.remove(it) }
        }

        override suspend fun clearAll() {
            store.clear()
        }
    }
}
