package com.example.data

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.remote.subtitles.OpenSubtitlesV3Client
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.StreamQualityOption
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.player.PlayerViewModel
import com.example.ui.player.SubtitleTimestampShifter
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import java.io.IOException

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StremioAndUnifiedPlayerTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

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

    @Test
    fun `per-stream headers sanitize Referer Origin User-Agent Cookie and proxy headers while blocking CRLF and cleartext`() {
        val headers = AnimeStreamHeaders.fromRawMap(
            mapOf(
                "referer" to "https://player.example.com/embed/42",
                "origin" to "https://player.example.com",
                "user-agent" to "OmniStreamTest/3.0",
                "cookie" to "session=abc123; cf_clearance=xyz",
                "X-Proxy-Token" to "tok_999",
                "X-Injected" to "bad\r\nEvil: 1",
                "Host" to "spoofed.example.com",
                "Transfer-Encoding" to "chunked",
            ),
        )

        val requestProps = AnimeHttpDataSourceBuilder.buildRequestHeaders(headers)
        assertEquals("https://player.example.com/embed/42", requestProps["Referer"])
        assertEquals("https://player.example.com", requestProps["Origin"])
        assertEquals("OmniStreamTest/3.0", requestProps["User-Agent"])
        assertEquals("session=abc123; cf_clearance=xyz", requestProps["Cookie"])
        assertEquals("tok_999", requestProps["X-Proxy-Token"])
        assertNull("CRLF header must be dropped", requestProps["X-Injected"])
        assertNull("Forbidden Host header must be dropped", requestProps["Host"])
        assertNull("Forbidden Transfer-Encoding header must be dropped", requestProps["Transfer-Encoding"])

        // Dynamic Media3 HTTP DataSource must reject cleartext http:// URIs before opening network socket
        val dynamicFactory = AnimeHttpDataSourceBuilder.createDynamicHttpDataSourceFactory(
            headersProvider = { requestProps },
        )
        val ds = dynamicFactory.createDataSource()
        var thrown: IOException? = null
        try {
            ds.open(DataSpec(Uri.parse("http://insecure.example.com/stream.m3u8")))
        } catch (e: IOException) {
            thrown = e
        } finally {
            ds.close()
        }
        assertNotNull("Expected IOException for non-HTTPS URI", thrown)
    }

    @Test
    fun `subtitle timestamp shifter shifts WebVTT and SRT cues preserving styling and clamping to zero`() {
        val vtt = """
            WEBVTT

            00:00:01.000 --> 00:00:03.500 align:start position:10%
            Hello world!

            01:02:03.250 --> 01:02:06.750
            Second line
        """.trimIndent()

        val delayed = SubtitleTimestampShifter.shiftSubtitleText(vtt, +1_500L)
        assertTrue(delayed.contains("00:00:02.500 --> 00:00:05.000 align:start position:10%"))
        assertTrue(delayed.contains("01:02:04.750 --> 01:02:08.250"))

        val earlier = SubtitleTimestampShifter.shiftSubtitleText(vtt, -2_000L)
        assertTrue("Start timestamp must clamp at 00:00:00.000", earlier.contains("00:00:00.000 --> 00:00:01.500"))
        assertTrue(earlier.contains("01:02:01.250 --> 01:02:04.750"))

        val srt = """
            1
            00:00:10,500 --> 00:00:13,000
            Namaste
        """.trimIndent()
        val shiftedSrt = SubtitleTimestampShifter.shiftSubtitleText(srt, -500L)
        assertTrue(shiftedSrt.contains("00:00:10,000 --> 00:00:12,500"))

        assertEquals(-5_000L, SubtitleTimestampShifter.clampOffsetMs(-9_000L))
        assertEquals(5_000L, SubtitleTimestampShifter.clampOffsetMs(8_500L))
        assertEquals("+1.5s", SubtitleTimestampShifter.formatOffsetLabel(1_500L))
        assertEquals("-0.5s", SubtitleTimestampShifter.formatOffsetLabel(-500L))
        assertEquals("0.0s", SubtitleTimestampShifter.formatOffsetLabel(0L))
    }

    @Test
    fun `unified media DataSource shifts app-private offline VTT file live when subtitle offset is non-zero`() {
        val subsDir = AnimeHttpDataSourceBuilder.trustedSubtitlesDir(context).apply { mkdirs() }
        val vttFile = File(subsDir, "sync_test.vtt")
        vttFile.writeText(
            """
            WEBVTT

            00:00:05.000 --> 00:00:08.000
            Synced caption
            """.trimIndent(),
        )
        try {
            var currentOffset = 2_000L
            val factory = AnimeHttpDataSourceBuilder.createUnifiedMediaDataSourceFactory(
                appContext = context,
                headersProvider = { emptyMap() },
                offlineCache = null,
                subtitleOffsetMsProvider = { currentOffset },
            )
            val ds = factory.createDataSource()
            val bytes = ByteArray(1024)
            val readLen: Int
            try {
                ds.open(DataSpec(Uri.fromFile(vttFile)))
                readLen = ds.read(bytes, 0, bytes.size)
            } finally {
                ds.close()
            }
            val resultText = String(bytes, 0, readLen, Charsets.UTF_8)
            assertTrue(resultText.contains("00:00:07.000 --> 00:00:10.000"))
            assertTrue(resultText.contains("Synced caption"))
        } finally {
            vttFile.delete()
        }
    }

    @Test
    fun `stremio addon provider parses manifest catalog meta proxyHeaders streams quality dub variants and subtitles`() =
        runTest {
            val manifestJson = """
                {
                  "id": "org.community.streams",
                  "name": "Community Direct Streams",
                  "version": "2.1.0",
                  "description": "Direct HTTPS streams and subtitles",
                  "resources": [
                    "catalog",
                    "meta",
                    { "name": "stream", "types": ["movie", "series"], "idPrefixes": ["tt"] },
                    "subtitles"
                  ],
                  "types": ["movie", "series"],
                  "catalogs": [{ "type": "movie", "id": "top", "name": "Top Movies" }]
                }
            """.trimIndent()

            val catalogJson = """
                {
                  "metas": [
                    {
                      "id": "tt1375666",
                      "type": "movie",
                      "name": "Inception",
                      "poster": "https://img.example.com/inception.jpg",
                      "releaseInfo": "2010",
                      "imdbRating": "8.8"
                    }
                  ]
                }
            """.trimIndent()

            val metaJson = """
                {
                  "meta": {
                    "id": "tt1375666",
                    "type": "movie",
                    "name": "Inception",
                    "description": "A thief steals secrets through dreams.",
                    "imdbRating": "8.8"
                  }
                }
            """.trimIndent()

            val streamsJson = """
                {
                  "streams": [
                    {
                      "name": "TorrentOnly",
                      "infoHash": "abcdef1234567890"
                    },
                    {
                      "name": "InsecureHttp",
                      "url": "http://bad.example.com/movie.mp4"
                    },
                    {
                      "name": "Addon 1080p",
                      "title": "Inception 1080p English HLS",
                      "url": "https://cdn.addon.example/tt1375666/1080p/master.m3u8",
                      "behaviorHints": {
                        "videoSize": 2400000000,
                        "proxyHeaders": {
                          "request": {
                            "Referer": "https://addon.example/watch",
                            "Origin": "https://addon.example",
                            "Cookie": "edge_auth=ok123",
                            "X-Addon-Key": "k_42"
                          }
                        }
                      }
                    },
                    {
                      "name": "Addon 720p",
                      "title": "Inception 720p Hindi Dub MP4",
                      "url": "https://cdn.addon.example/tt1375666/720p/hindi.mp4",
                      "behaviorHints": {
                        "videoSize": 1100000000,
                        "proxyHeaders": {
                          "request": {
                            "Referer": "https://addon.example/hindi"
                          }
                        }
                      }
                    }
                  ]
                }
            """.trimIndent()

            val subtitlesJson = """
                {
                  "subtitles": [
                    { "id": "s1", "url": "https://subs.addon.example/en.vtt", "lang": "eng" },
                    { "id": "s2", "url": "http://insecure.addon.example/bad.srt", "lang": "hin" }
                  ]
                }
            """.trimIndent()

            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.toString()
                    val body = when {
                        url.endsWith("/manifest.json") -> manifestJson
                        url.contains("/catalog/movie/top.json") -> catalogJson
                        url.contains("/meta/movie/tt1375666.json") -> metaJson
                        url.contains("/stream/movie/tt1375666.json") -> streamsJson
                        url.contains("/subtitles/movie/tt1375666.json") -> subtitlesJson
                        else -> "{}"
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()

            val provider = StremioAddonProvider(
                httpClient = mockClient,
                moshi = moshi,
                manifestUrlProvider = { "https://addon.example/stremio/manifest.json" },
            )

            // 1. Manifest parsing (string + object resources)
            val manifest = provider.fetchManifest()
            assertNotNull(manifest)
            assertEquals("org.community.streams", manifest!!.id)
            assertEquals("Community Direct Streams", manifest.name)
            assertTrue(manifest.resources.containsAll(setOf("catalog", "meta", "stream", "subtitles")))

            // 2. Catalog & Meta parsing
            val catalog = provider.fetchCatalog(type = "movie", catalogId = "top")
            assertEquals(1, catalog.size)
            assertEquals("Inception", catalog.first().title)
            val meta = provider.fetchMeta(type = "movie", id = "tt1375666")
            assertEquals("A thief steals secrets through dreams.", meta?.description)

            // 3. Stream resolution: skips torrent & http://, preserves proxyHeaders, extracts qualities & Hindi dub variant
            val resolved = provider.resolveMovieByExactId(
                exactId = "tt1375666",
                source = MediaSource.CINEMETA_MOVIE,
            )
            assertTrue(resolved is PlaybackResolutionResult.Success)
            val playback = (resolved as PlaybackResolutionResult.Success).playback
            assertEquals("https://cdn.addon.example/tt1375666/1080p/master.m3u8", playback.streamUrl)
            assertEquals("https://addon.example/watch", playback.effectiveHeadersMap()["Referer"])
            assertEquals("edge_auth=ok123", playback.effectiveHeadersMap()["Cookie"])
            assertEquals("k_42", playback.effectiveHeadersMap()["X-Addon-Key"])
            assertEquals(2, playback.availableQualities.size)
            assertTrue(playback.availableQualities.any { it.resolutionHeight == 1080 })
            assertTrue(playback.availableQualities.any { it.resolutionHeight == 720 })
            assertTrue(playback.availableAudioVariants.any { it.languageCode == "hi" })

            // 4. Addon subtitles: keeps HTTPS, filters out HTTP
            val addonSubs = provider.fetchSubtitles(isSeries = false, imdbOrContentId = "tt1375666")
            assertEquals(1, addonSubs.size)
            assertEquals("English", addonSubs.first().label)
            assertEquals("en", addonSubs.first().language)
            assertEquals("text/vtt", addonSubs.first().mimeType)
        }

    @Test
    fun `openSubtitles v3 client builds movie and series URLs normalizes ISO-639-2 codes and degrades offline`() =
        runTest {
            val requestedUrls = mutableListOf<String>()
            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.toString()
                    requestedUrls.add(url)
                    if (url.contains("tt9999999")) {
                        throw IOException("Network offline")
                    }
                    val body = """
                        {
                          "subtitles": [
                            { "id": "1", "url": "https://subs.strem.io/en1.srt", "lang": "eng" },
                            { "id": "2", "url": "https://subs.strem.io/en2.vtt", "lang": "eng" },
                            { "id": "3", "url": "https://subs.strem.io/hi1.srt", "lang": "hin" },
                            { "id": "4", "url": "http://insecure.strem.io/bad.srt", "lang": "tam" }
                          ]
                        }
                    """.trimIndent()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()

            val client = OpenSubtitlesV3Client(httpClient = mockClient, moshi = moshi)

            val seriesSubs = client.fetchSubtitles(
                isSeries = true,
                imdbId = "tt0903747",
                seasonNumber = 2,
                episodeNumber = 5,
            )
            assertTrue(requestedUrls.any { it.endsWith("/subtitles/series/tt0903747:2:5.json") })
            assertEquals(3, seriesSubs.size)
            assertEquals("English", seriesSubs[0].label)
            assertEquals("en", seriesSubs[0].language)
            assertEquals("application/x-subrip", seriesSubs[0].mimeType)
            assertEquals("English (2)", seriesSubs[1].label)
            assertEquals("text/vtt", seriesSubs[1].mimeType)
            assertEquals("Hindi", seriesSubs[2].label)
            assertEquals("hi", seriesSubs[2].language)

            // Offline error degrades cleanly to emptyList()
            val offlineSubs = client.fetchSubtitles(isSeries = false, imdbId = "tt9999999")
            assertTrue(offlineSubs.isEmpty())
        }

    @Test
    fun `unified PlayerViewModel switches provider quality dub variant sync offset and loads OpenSubtitles v3 fallback`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val openSubsClient = OpenSubtitlesV3Client(
                httpClient = OkHttpClient.Builder()
                    .addInterceptor { chain ->
                        val body = """
                            {
                              "subtitles": [
                                { "id": "os1", "url": "https://subs.opensubs.example/tt1375666-en.vtt", "lang": "eng" },
                                { "id": "os2", "url": "https://subs.opensubs.example/tt1375666-hi.srt", "lang": "hin" }
                              ]
                            }
                        """.trimIndent()
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(body.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    .build(),
                moshi = moshi,
            )

            val quality1080 = StreamQualityOption(
                label = "1080p Full HD",
                resolutionHeight = 1080,
                streamUrl = "https://cdn.stream.example/movie/1080p.m3u8",
                mimeType = "application/x-mpegURL",
                headers = AnimeStreamHeaders(referer = "https://cdn.stream.example/1080"),
            )
            val quality480 = StreamQualityOption(
                label = "480p SD",
                resolutionHeight = 480,
                streamUrl = "https://cdn.stream.example/movie/480p.mp4",
                mimeType = "video/mp4",
                headers = AnimeStreamHeaders(
                    referer = "https://cdn.stream.example/480",
                    cookie = "q=480",
                ),
            )
            val hindiDub = StreamAudioVariant(
                id = "dub-hi",
                label = "Hindi (Dubbed)",
                languageCode = "hi",
                streamUrl = "https://cdn.stream.example/movie/hindi-dub.m3u8",
                mimeType = "application/x-mpegURL",
                headers = AnimeStreamHeaders(
                    referer = "https://cdn.stream.example/hindi-dub",
                    cookie = "lang=hi",
                ),
            )

            val stubPlayback = ResolvedPlayback(
                exactId = "tt1375666",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Inception",
                streamUrl = quality1080.streamUrl,
                mimeType = quality1080.mimeType,
                durationSeconds = 8880L,
                isLive = false,
                providerId = "stremio-addon",
                headers = quality1080.headers,
                requestHeaders = quality1080.effectiveHeadersMap(),
                externalSubtitles = emptyList(), // Intentionally empty -> triggers OpenSubtitles v3 fallback!
                availableAudioVariants = listOf(
                    StreamAudioVariant(
                        id = "orig-en",
                        label = "English (Original)",
                        languageCode = "en",
                        streamUrl = quality1080.streamUrl,
                        mimeType = quality1080.mimeType,
                        headers = quality1080.headers,
                    ),
                    hindiDub,
                ),
                activeAudioVariantId = "orig-en",
                availableQualities = listOf(quality1080, quality480),
            )

            val stubProvider = object : MediaStreamProvider {
                override val providerId: String = "stremio-addon"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                    PlaybackResolutionResult.Success(stubPlayback)

                override suspend fun resolveEpisodeStream(
                    tmdbId: Long,
                    seasonNumber: Int,
                    episodeNumber: Int,
                ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)

                override suspend fun resolveMovieByExactId(
                    exactId: String,
                    source: MediaSource,
                ): PlaybackResolutionResult = PlaybackResolutionResult.Success(stubPlayback)
            }

            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(stubProvider) },
                streamCacheDao = db.mediaStreamCacheDao(),
                moshi = moshi,
            )
            val dummyArchiveApi = object : ArchiveApi {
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
            val dummyIptvApi = object : IptvApi {
                override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
                override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
            }
            val resolver = PlaybackResolver(
                archiveApi = dummyArchiveApi,
                iptvApi = dummyIptvApi,
                streamOrchestrator = orchestrator,
            )

            val viewModel = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.CINEMETA_MOVIE,
                    exactId = "tt1375666",
                    title = "Inception",
                ),
                openSubtitlesClient = openSubsClient,
                exoPlayerCreator = { null },
            )

            // Wait for stream resolution + automatic OpenSubtitles v3 fallback subtitles
            awaitCondition {
                !viewModel.uiState.value.isResolving && viewModel.uiState.value.externalSubtitles.size == 2
            }
            assertEquals("https://cdn.stream.example/1080", viewModel.lastPreparedHeaders["Referer"])
            assertEquals(2, viewModel.uiState.value.providerQualities.size)
            assertTrue(viewModel.uiState.value.externalSubtitles.any { it.language == "en" })
            assertTrue(viewModel.uiState.value.externalSubtitles.any { it.language == "hi" })

            // Seek to 12:30 (750,000 ms) and switch provider quality to 480p -> preserves position & swaps headers
            viewModel.seekTo(750_000L)
            viewModel.selectProviderQuality(quality480)
            assertEquals(750_000L, viewModel.lastPreparedStartPositionMs)
            assertEquals("480p", viewModel.uiState.value.selectedQualityLabel)
            assertEquals("https://cdn.stream.example/480", viewModel.lastPreparedHeaders["Referer"])
            assertEquals("q=480", viewModel.lastPreparedHeaders["Cookie"])

            // Switch to Hindi Dub variant -> preserves position & swaps headers
            viewModel.selectAudioVariant(hindiDub)
            assertEquals(750_000L, viewModel.lastPreparedStartPositionMs)
            assertEquals("dub-hi", viewModel.uiState.value.activeAudioVariantId)
            assertEquals("https://cdn.stream.example/hindi-dub", viewModel.lastPreparedHeaders["Referer"])
            assertEquals("lang=hi", viewModel.lastPreparedHeaders["Cookie"])

            // Adjust subtitle timing sync (+0.5s steps, clamped to +5.0s / -5.0s, reset to 0)
            viewModel.adjustSubtitleOffset(+500L)
            viewModel.adjustSubtitleOffset(+500L)
            assertEquals(1_000L, viewModel.uiState.value.subtitleOffsetMs)
            viewModel.adjustSubtitleOffset(+10_000L)
            assertEquals(5_000L, viewModel.uiState.value.subtitleOffsetMs)
            viewModel.resetSubtitleOffset()
            assertEquals(0L, viewModel.uiState.value.subtitleOffsetMs)
            viewModel.adjustSubtitleOffset(-10_000L)
            assertEquals(-5_000L, viewModel.uiState.value.subtitleOffsetMs)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
