package com.example

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.data.download.DownloadEnqueueResult
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.DownloadStatus
import com.example.data.download.DownloadStreamKeySpec
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.OmniDownloadEngine
import com.example.data.local.OmniDatabase
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.StreamQualityOption
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.io.File

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineDownloadsFullTest {

    private lateinit var context: Context
    private lateinit var database: OmniDatabase
    private lateinit var moshi: Moshi
    private lateinit var engine: OmniDownloadEngine
    private lateinit var repository: OfflineDownloadRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        database = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        engine = OmniDownloadEngine(
            context = context,
            offlineDownloadDao = database.offlineDownloadDao(),
            moshi = moshi,
            httpClient = OkHttpClient.Builder().build(),
        )
        repository = OfflineDownloadRepository(
            offlineDownloadDao = database.offlineDownloadDao(),
            downloadEngine = engine,
            moshi = moshi,
            availableBytesProvider = { 8L * 1024L * 1024L * 1024L },
        )
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching { engine.deleteAllDownloads() }
        }
        database.close()
    }

    @Test
    fun `download request attaches stream keys, persists custom headers, and prioritizes Hindi audio`() = runBlocking {
        val playback = ResolvedPlayback(
            source = MediaSource.TMDB_TV,
            exactId = "tt0903747",
            title = "Breaking Bad • S1 E1",
            streamUrl = "https://cdn.example.com/hls/bb_s1e1/master.m3u8",
            mimeType = MimeTypes.APPLICATION_M3U8,
            durationSeconds = 3480L,
            isLive = false,
            headers = AnimeStreamHeaders(
                referer = "https://stream.example.com/",
                origin = "https://stream.example.com",
                userAgent = "OmniStream-Test/1.0",
                cookie = "session=abc123",
            ),
            requestHeaders = mapOf(
                "Referer" to "https://stream.example.com/",
                "Origin" to "https://stream.example.com",
                "User-Agent" to "OmniStream-Test/1.0",
                "Cookie" to "session=abc123",
                "X-Playback-Token" to "token-999",
            ),
            availableQualities = listOf(
                StreamQualityOption(
                    label = "1080p",
                    resolutionHeight = 1080,
                    streamUrl = "https://cdn.example.com/hls/bb_s1e1/1080p.m3u8",
                    mimeType = MimeTypes.APPLICATION_M3U8,
                ),
                StreamQualityOption(
                    label = "480p",
                    resolutionHeight = 480,
                    streamUrl = "https://cdn.example.com/hls/bb_s1e1/480p.m3u8",
                    mimeType = MimeTypes.APPLICATION_M3U8,
                ),
            ),
            availableAudioVariants = listOf(
                StreamAudioVariant(
                    id = "en",
                    label = "English",
                    languageCode = "en",
                    streamUrl = "https://cdn.example.com/hls/bb_s1e1/en.m3u8",
                ),
                StreamAudioVariant(
                    id = "hi",
                    label = "Hindi",
                    languageCode = "hi",
                    streamUrl = "https://cdn.example.com/hls/bb_s1e1/hi.m3u8",
                ),
            ),
            standaloneAudioUrl = "https://cdn.example.com/audio/bb_s1e1_hindi.aac",
            standaloneAudioLanguage = "Hindi",
            externalSubtitles = listOf(
                ExternalSubtitleTrack(
                    label = "English",
                    url = "https://subs.example.com/bb_s1e1.vtt",
                    mimeType = MimeTypes.TEXT_VTT,
                    language = "en",
                ),
            ),
        )

        val options = OfflineDownloadRepository.buildOptionsFromPlayback(
            playback = playback,
            title = "Breaking Bad • S1 E1",
            posterUrl = "https://img.example.com/bb.jpg",
            seriesTitle = "Breaking Bad",
            season = 1,
            episode = 1,
        )

        // Hindi audio track must be prioritized first by default
        assertTrue(options.audioChoices.isNotEmpty())
        assertTrue(options.audioChoices.first().isHindi)
        assertEquals("https://cdn.example.com/audio/bb_s1e1_hindi.aac", options.audioChoices.first().standaloneAudioUrl)
        assertTrue(options.qualities.any { it.isDataSaver && it.label.contains("Data Saver") })

        val spec = DownloadRequestSpec(
            mediaId = "tt0903747",
            mediaType = DownloadMediaType.SERIES,
            mediaSource = MediaSource.TMDB_TV,
            title = "Breaking Bad • S1 E1",
            seriesTitle = "Breaking Bad",
            season = 1,
            episode = 1,
            posterUrl = "https://img.example.com/bb.jpg",
            streamUrl = "https://cdn.example.com/hls/bb_s1e1/1080p.m3u8",
            mimeType = MimeTypes.APPLICATION_M3U8,
            qualityLabel = "1080p",
            audioLanguage = "Hindi",
            headers = playback.headers,
            customHeaders = playback.requestHeaders,
            streamKeys = listOf(
                DownloadStreamKeySpec(periodIndex = 0, groupIndex = 0, streamIndex = 1),
                DownloadStreamKeySpec(periodIndex = 0, groupIndex = 1, streamIndex = 0),
            ),
            standaloneAudioUrl = playback.standaloneAudioUrl,
            subtitles = playback.externalSubtitles,
        )

        val request = engine.buildMedia3DownloadRequest(spec)
        assertEquals(spec.buildDownloadId(), request.id)
        assertEquals(spec.streamUrl, request.uri.toString())
        assertEquals(MimeTypes.APPLICATION_M3U8, request.mimeType)
        assertEquals(2, request.streamKeys.size)
        assertEquals(1, request.streamKeys[0].streamIndex)
        assertEquals("Breaking Bad • S1 E1", request.data.decodeToString())

        val result = repository.enqueueDownloadChecked(spec)
        assertTrue(result is DownloadEnqueueResult.Enqueued)
        val saved = (result as DownloadEnqueueResult.Enqueued).item
        assertEquals("Breaking Bad", saved.seriesTitle)
        assertEquals("Hindi", saved.audioLanguage)
        assertEquals("https://cdn.example.com/audio/bb_s1e1_hindi.aac", saved.standaloneAudioUrl)

        val resolvedHeaders = engine.resolveHeadersForUri(Uri.parse(spec.streamUrl))
        assertEquals("https://stream.example.com/", resolvedHeaders["Referer"])
        assertEquals("https://stream.example.com", resolvedHeaders["Origin"])
        assertEquals("OmniStream-Test/1.0", resolvedHeaders["User-Agent"])
        assertEquals("session=abc123", resolvedHeaders["Cookie"])
        assertEquals("token-999", resolvedHeaders["X-Playback-Token"])
    }

    @Test
    fun `wifi only toggle updates Media3 Requirements between unmetered and any network`() {
        engine.setWifiOnlyDownloads(true)
        assertTrue(engine.isWifiOnlyEnabled())
        assertEquals(
            Requirements(Requirements.NETWORK_UNMETERED).requirements,
            OmniDownloadEngine.buildRequirements(engine.isWifiOnlyEnabled()).requirements,
        )
        assertEquals(
            Requirements(Requirements.NETWORK_UNMETERED).requirements,
            engine.downloadManager.requirements.requirements,
        )

        engine.setWifiOnlyDownloads(false)
        assertFalse(engine.isWifiOnlyEnabled())
        assertEquals(
            Requirements(Requirements.NETWORK).requirements,
            OmniDownloadEngine.buildRequirements(engine.isWifiOnlyEnabled()).requirements,
        )
        assertEquals(
            Requirements(Requirements.NETWORK).requirements,
            engine.downloadManager.requirements.requirements,
        )
    }

    @Test
    fun `single item delete and deleteAll remove Room rows and all local subtitle, audio, and poster files`() = runBlocking {
        val spec1 = DownloadRequestSpec(
            mediaId = "one_piece",
            mediaType = DownloadMediaType.ANIME,
            mediaSource = MediaSource.ANIME,
            title = "One Piece • Ep 1",
            seriesTitle = "One Piece",
            episode = 1,
            episodeId = "ep-1",
            streamUrl = "https://cdn.example.com/onepiece/ep1.m3u8",
            mimeType = MimeTypes.APPLICATION_M3U8,
            qualityLabel = "720p",
            audioLanguage = "Hindi",
        )
        val spec2 = spec1.copy(
            title = "One Piece • Ep 2",
            episode = 2,
            episodeId = "ep-2",
            streamUrl = "https://cdn.example.com/onepiece/ep2.m3u8",
        )

        val item1 = repository.enqueueDownload(spec1)
        val item2 = repository.enqueueDownload(spec2)
        assertNotNull(item1)
        assertNotNull(item2)
        val id1 = item1!!.downloadId
        val id2 = item2!!.downloadId

        // Create realistic local companion files (subtitles, standalone Hindi audio, offline posters)
        val subFile1 = File(AnimeHttpDataSourceBuilder.trustedSubtitlesDir(context), "$id1/en.vtt").apply {
            parentFile?.mkdirs()
            writeText("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello")
        }
        val audioFile1 = File(AnimeHttpDataSourceBuilder.trustedAudioDir(context), "$id1/hindi.aac").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(1024) { 1 })
        }
        val posterFile1 = File(AnimeHttpDataSourceBuilder.trustedPostersDir(context), "$id1.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512) { 2 })
        }

        val subFile2 = File(AnimeHttpDataSourceBuilder.trustedSubtitlesDir(context), "$id2/en.ass").apply {
            parentFile?.mkdirs()
            writeText("[Script Info]\nTitle: Ep2")
        }
        val audioFile2 = File(AnimeHttpDataSourceBuilder.trustedAudioDir(context), "$id2/hindi.aac").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2048) { 3 })
        }
        val posterFile2 = File(AnimeHttpDataSourceBuilder.trustedPostersDir(context), "$id2.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512) { 4 })
        }

        database.offlineDownloadDao().updateLocalAudioPath(id1, audioFile1.absolutePath)
        database.offlineDownloadDao().updateLocalPosterPath(id1, posterFile1.absolutePath)
        database.offlineDownloadDao().updateLocalAudioPath(id2, audioFile2.absolutePath)
        database.offlineDownloadDao().updateLocalPosterPath(id2, posterFile2.absolutePath)

        // 1. Delete single item -> only item1's files & Room row disappear; item2 remains intact
        repository.deleteDownload(id1)
        assertNull(database.offlineDownloadDao().getById(id1))
        assertFalse(subFile1.exists())
        assertFalse(audioFile1.exists())
        assertFalse(posterFile1.exists())

        assertNotNull(database.offlineDownloadDao().getById(id2))
        assertTrue(subFile2.exists())
        assertTrue(audioFile2.exists())
        assertTrue(posterFile2.exists())

        // 2. Delete All -> zero Room rows and zero orphaned companion files remain
        repository.deleteAllDownloads()
        assertTrue(database.offlineDownloadDao().observeAll().first().isEmpty())
        assertFalse(subFile2.exists())
        assertFalse(audioFile2.exists())
        assertFalse(posterFile2.exists())
        assertEquals(0L, repository.observeTotalBytes().first())
    }

    @Test
    fun `blocked login wall streams are rejected cleanly and offline cache factory initializes read-only`() = runBlocking {
        val blockedSpec = DownloadRequestSpec(
            mediaId = "blocked_1",
            mediaType = DownloadMediaType.MOVIE,
            mediaSource = MediaSource.TMDB_MOVIE,
            title = "Login Required Stream",
            streamUrl = "https://accounts.google.com/login/video.mp4",
            mimeType = MimeTypes.VIDEO_MP4,
            qualityLabel = "1080p",
            audioLanguage = "Hindi",
        )
        val youtubeSpec = blockedSpec.copy(
            mediaId = "yt_1",
            title = "Trailer",
            streamUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        )

        val blockedResult = repository.enqueueDownloadChecked(blockedSpec)
        assertTrue(blockedResult is DownloadEnqueueResult.BlockedStream)
        assertEquals(
            OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE,
            (blockedResult as DownloadEnqueueResult.BlockedStream).message,
        )

        val ytResult = repository.enqueueDownloadChecked(youtubeSpec)
        assertTrue(ytResult is DownloadEnqueueResult.BlockedStream)
        assertTrue(database.offlineDownloadDao().observeAll().first().isEmpty())

        // Airplane mode read-only CacheDataSource factory builds cleanly without network upstream
        val offlineFactory = AnimeHttpDataSourceBuilder.createOfflineOnlyMediaDataSourceFactory(
            appContext = context,
            offlineCache = engine.downloadCache,
        )
        assertNotNull(offlineFactory.createDataSource())
    }

    @Test
    fun `Room MIGRATION_11_12 preserves existing offline_downloads rows with new columns`() {
        val dbName = "test_migration_11_12.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS offline_downloads (
                                downloadId TEXT NOT NULL PRIMARY KEY,
                                mediaId TEXT NOT NULL,
                                mediaType TEXT NOT NULL,
                                mediaSource TEXT NOT NULL,
                                title TEXT NOT NULL,
                                season INTEGER,
                                episode INTEGER,
                                episodeId TEXT,
                                posterUrl TEXT,
                                streamUrl TEXT NOT NULL,
                                mimeType TEXT NOT NULL,
                                qualityLabel TEXT NOT NULL,
                                audioLanguage TEXT NOT NULL,
                                refererHeader TEXT,
                                originHeader TEXT,
                                userAgentHeader TEXT,
                                cookieHeader TEXT,
                                localSubtitlePaths TEXT NOT NULL DEFAULT '[]',
                                bytesDownloaded INTEGER NOT NULL DEFAULT 0,
                                totalBytes INTEGER NOT NULL DEFAULT 0,
                                status TEXT NOT NULL DEFAULT 'QUEUED',
                                createdAt INTEGER NOT NULL
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            """
                            INSERT INTO offline_downloads (
                                downloadId, mediaId, mediaType, mediaSource, title,
                                streamUrl, mimeType, qualityLabel, audioLanguage,
                                bytesDownloaded, totalBytes, status, createdAt
                            ) VALUES (
                                'legacy_1', 'tt1375666', 'MOVIE', 'TMDB_MOVIE', 'Inception',
                                'https://cdn.example.com/inception.mp4', 'video/mp4', '1080p', 'Hindi',
                                5000, 10000, '${DownloadStatus.COMPLETED.name}', 1700000000000
                            )
                            """.trimIndent(),
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val sqliteDb = helper.writableDatabase
        OmniDatabase.MIGRATION_11_12.migrate(sqliteDb)
        sqliteDb.query(
            "SELECT downloadId, title, seriesTitle, localPosterPath, standaloneAudioUrl, localAudioPath, audioDownloadedBytes, audioTotalBytes, customHeadersJson FROM offline_downloads WHERE downloadId = 'legacy_1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("legacy_1", cursor.getString(0))
            assertEquals("Inception", cursor.getString(1))
            assertNull(cursor.getString(2))
            assertNull(cursor.getString(3))
            assertNull(cursor.getString(4))
            assertNull(cursor.getString(5))
            assertEquals(0L, cursor.getLong(6))
            assertEquals(0L, cursor.getLong(7))
            assertEquals("{}", cursor.getString(8))
        }
        helper.close()
        context.deleteDatabase(dbName)
    }
}
