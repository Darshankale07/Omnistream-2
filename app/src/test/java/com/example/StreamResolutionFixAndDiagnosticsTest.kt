package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.data.remote.config.ResolvedProviderEndpoint
import com.example.data.local.OmniDatabase
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.StremioAddonProvider
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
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
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamResolutionFixAndDiagnosticsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun makeResponse(
        request: Request,
        code: Int,
        body: String = "",
        contentType: String = "application/json",
        headers: Map<String, String> = emptyMap(),
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "Status $code")
        .apply {
            header("Content-Type", contentType)
            headers.forEach { (k, v) -> header(k, v) }
        }
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    @Test
    fun streamOrchestrator_returnsCleanFailureWithZeroDummyFallbackUrls_whenAllProvidersReturnEmpty() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val emptyProvider = object : MediaStreamProvider {
            override val providerId: String = "empty_addon"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) = PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(emptyProvider) },
            streamCacheDao = db.mediaStreamCacheDao(),
            moshi = moshi,
        )

        val result = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt9999999",
            preferredAudioLanguage = AudioLanguagePreference.AUTO,
        )
        assertTrue("Must return Failure with no synthetic/dummy fallback URL", result is PlaybackResolutionResult.Failure)
        assertEquals(PlaybackErrorReason.NO_PLAYABLE_STREAM, (result as PlaybackResolutionResult.Failure).reason)
        db.close()
    }

    @Test
    fun stremioAddonProvider_queriesMultiIdFormats_andPreservesProxyRequestHeaders() = runBlocking {
        val requestedPaths = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                requestedPaths += chain.request().url.encodedPath
                when {
                    url.endsWith("/manifest.json") -> makeResponse(
                        chain.request(),
                        200,
                        """
                        {
                          "id": "org.test.multiid",
                          "name": "MultiID Addon",
                          "version": "1.0.0",
                          "types": ["movie", "series", "anime"],
                          "idPrefixes": ["tt", "tmdb:", "kitsu:", "mal:"]
                        }
                        """.trimIndent(),
                    )
                    url.contains("/stream/movie/tmdb") -> makeResponse(
                        chain.request(),
                        200,
                        """
                        {
                          "streams": [
                            {
                              "name": "Nuvio 1080p",
                              "title": "Hindi + English Dual Audio 1080p",
                              "url": "https://cdn.example.net/matrix/master.m3u8",
                              "behaviorHints": {
                                "proxyHeaders": {
                                  "request": {
                                    "Referer": "https://embed.example.net/watch/603",
                                    "Origin": "https://embed.example.net",
                                    "User-Agent": "OmniTestUA/1.0",
                                    "X-Custom-Token": "tok_abc123"
                                  }
                                }
                              }
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    url.contains("/stream/anime/kitsu") || url.contains("/stream/series/kitsu") -> makeResponse(
                        chain.request(),
                        200,
                        """
                        {
                          "streams": [
                            {
                              "name": "Anime Kitsu 1080p",
                              "title": "Japanese Sub 1080p",
                              "url": "https://cdn.example.net/aot/ep1.m3u8"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> makeResponse(chain.request(), 200, """{"streams":[]}""")
                }
            }
            .build()

        val addon = StremioAddonProvider(
            httpClient = client,
            moshi = moshi,
            manifestUrlProvider = { "https://addon.example.net/manifest.json" },
            providerId = "multi_id_test",
        )

        // 1. Movie with both IMDb & TMDB IDs queries tt AND tmdb:
        val movieRes = addon.resolveByQuery(
            StreamQuery(
                exactId = "tt0133093",
                source = MediaSource.CINEMETA_MOVIE,
                title = "The Matrix",
                imdbId = "tt0133093",
                tmdbId = "603",
            ),
        )
        assertTrue(movieRes is PlaybackResolutionResult.Success)
        val playback = (movieRes as PlaybackResolutionResult.Success).playback
        assertEquals("https://cdn.example.net/matrix/master.m3u8", playback.streamUrl)
        val headersMap = playback.effectiveHeadersMap()
        assertEquals("https://embed.example.net/watch/603", headersMap["Referer"])
        assertEquals("https://embed.example.net", headersMap["Origin"])
        assertEquals("OmniTestUA/1.0", headersMap["User-Agent"])
        assertEquals("tok_abc123", headersMap["X-Custom-Token"])
        assertTrue(requestedPaths.any { it.contains("/stream/movie/tt0133093.json") })
        assertTrue(requestedPaths.any { it.contains("/stream/movie/tmdb") })

        // 2. Anime queries tt{imdb}:{s}:{e}, kitsu:{kitsuId}:{e}, and mal:{malId}:{e}
        requestedPaths.clear()
        val animeRes = addon.resolveByQuery(
            StreamQuery(
                exactId = "16498",
                source = MediaSource.ANIME,
                title = "Attack on Titan",
                imdbId = "tt2560140",
                anilistId = 16498,
                malId = 16498,
                kitsuId = 7442,
                seasonNumber = 1,
                episodeNumber = 1,
            ),
        )
        assertTrue(animeRes is PlaybackResolutionResult.Success)
        assertEquals("https://cdn.example.net/aot/ep1.m3u8", (animeRes as PlaybackResolutionResult.Success).playback.streamUrl)
        assertTrue(requestedPaths.any { it.contains("tt2560140") })
        assertTrue(requestedPaths.any { it.contains("kitsu") })
    }

    @Test
    fun httpStreamProbeVerifier_retriesHead403WithRangeGet_followsRedirects_andAcceptsTextPlainM3u8() = runBlocking {
        var sawRangeGetAfter403 = false
        val client = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    // 1. Progressive MP4 host that blocks HEAD with 403 but succeeds on Range GET with MP4 ftyp header
                    url == "https://cdn.example.net/protected.mp4" && req.method == "HEAD" ->
                        makeResponse(req, 403, "Forbidden", "text/plain")
                    url == "https://cdn.example.net/protected.mp4" && req.method == "GET" -> {
                        if (req.header("Range") == "bytes=0-1023") sawRangeGetAfter403 = true
                        val mp4Bytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte())
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(206)
                            .message("Partial Content")
                            .header("Content-Type", "application/octet-stream")
                            .body(mp4Bytes.toResponseBody("application/octet-stream".toMediaType()))
                            .build()
                    }
                    // 2. Redirecting HLS URL returning text/plain with short EXT-X-TARGETDURATION
                    url == "https://redirect.example.net/go/stream" ->
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(302)
                            .message("Found")
                            .header("Location", "https://edge.example.net/hls/master.m3u8")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    url == "https://edge.example.net/hls/master.m3u8" ->
                        makeResponse(
                            req,
                            200,
                            """
                            #EXTM3U
                            #EXT-X-VERSION:3
                            #EXT-X-TARGETDURATION:2
                            #EXTINF:2.0,
                            seg001.ts
                            """.trimIndent(),
                            contentType = "text/plain",
                        )
                    else -> makeResponse(req, 404, "Not found", "text/plain")
                }
            }
            .build()

        val verifier = HttpStreamProbeVerifier(baseHttpClient = client)

        val mp4Result = verifier.verify("https://cdn.example.net/protected.mp4")
        assertTrue("HEAD 403 must retry with Range GET and verify MP4 magic bytes", mp4Result is StreamProbeResult.Verified)
        assertTrue("Must send Range: bytes=0-1023 on fallback GET", sawRangeGetAfter403)

        val hlsResult = verifier.verify("https://redirect.example.net/go/stream")
        assertTrue("Redirected text/plain #EXTM3U with short EXT-X-TARGETDURATION must pass", hlsResult is StreamProbeResult.Verified)
        val verifiedHls = hlsResult as StreamProbeResult.Verified
        assertEquals("https://edge.example.net/hls/master.m3u8", verifiedHls.resolvedUrl)
        assertEquals("application/x-mpegURL", verifiedHls.detectedMimeType)
    }

    @Test
    fun animeIdMappingRepository_parsesFribbCrossIdEntries() {
        val parsedFribb = AnimeIdMappingRepository.parseFribbCrossIdEntries(
            """[{"anilist_id":16498,"mal_id":16498,"kitsu_id":7442,"imdb_id":"tt2560140"}]""",
        )
        assertEquals(1, parsedFribb.size)
        assertEquals(7442, parsedFribb.first().kitsuId)
        assertEquals("tt2560140", parsedFribb.first().imdbId)
    }

    @Test
    fun providerHealthDiagnostics_streamResolutionTest_reportsRawVsVerifiedAndFailureReasons() = runBlocking {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            produceFile = { File(context.cacheDir, "diag_stream_test_${UUID.randomUUID()}.preferences_pb") },
        )
        val assetJson = context.assets.open("providers.json").bufferedReader().use { it.readText() }
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("goodaddon.example/manifest.json") -> makeResponse(
                        chain.request(),
                        200,
                        """{"id":"org.good","name":"Good Stream Addon","version":"1.0","types":["movie"],"idPrefixes":["tt"]}""",
                    )
                    url.contains("goodaddon.example/stream/movie/tt0133093.json") -> makeResponse(
                        chain.request(),
                        200,
                        """{"streams":[{"name":"HD","url":"https://goodcdn.example/movie.m3u8"},{"name":"Broken","url":"https://badcdn.example/dead.m3u8"}]}""",
                    )
                    url.contains("emptyaddon.example/manifest.json") -> makeResponse(
                        chain.request(),
                        200,
                        """{"id":"org.empty","name":"Empty Addon","version":"1.0","types":["movie"],"idPrefixes":["tt"]}""",
                    )
                    url.contains("emptyaddon.example/stream/movie/") -> makeResponse(
                        chain.request(),
                        200,
                        """{"streams":[]}""",
                    )
                    url == "https://goodcdn.example/movie.m3u8" -> makeResponse(
                        chain.request(),
                        200,
                        "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:6.0,\nseg0.ts\n",
                        contentType = "application/vnd.apple.mpegurl",
                    )
                    url == "https://badcdn.example/dead.m3u8" -> makeResponse(chain.request(), 403, "Forbidden", "text/plain")
                    else -> makeResponse(chain.request(), 404, "", "text/plain")
                }
            }
            .build()

        val repo = RemoteProviderConfigRepository(
            dataStore = dataStore,
            httpClient = mockClient,
            moshi = moshi,
            bundledAssetJsonLoader = { assetJson },
        )
        val diagnostics = ProviderHealthDiagnosticsService(
            remoteProviderConfigRepository = repo,
            baseHttpClient = mockClient,
        )
        val verifier = HttpStreamProbeVerifier(baseHttpClient = mockClient)

        val goodAddon = StremioAddonProvider(
            httpClient = mockClient,
            moshi = moshi,
            manifestUrlProvider = { "https://goodaddon.example/manifest.json" },
            providerId = "good_addon",
        )
        val emptyAddon = StremioAddonProvider(
            httpClient = mockClient,
            moshi = moshi,
            manifestUrlProvider = { "https://emptyaddon.example/manifest.json" },
            providerId = "empty_addon",
        )
        val deadAddon = StremioAddonProvider(
            httpClient = mockClient,
            moshi = moshi,
            manifestUrlProvider = { "https://badaddon.example/manifest.json" },
            providerId = "dead_addon",
        )

        val report = diagnostics.runStreamResolutionDiagnostic(
            stremioAddons = listOf(goodAddon, emptyAddon, deadAddon),
            streamVerifier = verifier,
        )

        assertTrue(report.rows.size >= 2)
        val goodRow = report.rows.first { it.providerId == "good_addon" }
        assertEquals(2, goodRow.rawCandidatesCount)
        assertEquals(1, goodRow.verifiedPlayableCount)
        assertNull(goodRow.failureReason)
        assertNotNull(goodRow.sampleStreamSummary)

        val emptyRow = report.rows.first { it.providerId == "empty_addon" }
        assertEquals(0, emptyRow.rawCandidatesCount)
        assertEquals(0, emptyRow.verifiedPlayableCount)
        assertNotNull(emptyRow.failureReason)

        val deadRow = report.rows.first { it.providerId == "dead_addon" }
        assertEquals(0, deadRow.verifiedPlayableCount)
        assertNotNull(deadRow.failureReason)
        assertTrue(deadRow.latencyMs >= 1L)
    }
}
