package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.data.local.OmniDatabase
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.StreamCandidate
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamProvider
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.awaitCancellable
import com.example.data.remote.provider.jsplugin.JsPluginBootstrapScript
import com.example.data.remote.provider.jsplugin.JsPluginEngine
import com.example.data.remote.provider.jsplugin.JsPluginHttpBridge
import com.example.data.remote.provider.jsplugin.JsoupDomRegistry
import com.example.data.remote.provider.jsplugin.NuvioPluginDescriptor
import com.example.data.remote.provider.jsplugin.QuickJsPluginExecutor
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamQualityOption
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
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
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReleaseBridgeAndDiagnosticsFixesTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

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

    private fun makeResponse(
        request: Request,
        code: Int,
        body: String,
        contentType: String = "application/json",
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "ERR_$code")
        .header("Content-Type", contentType)
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    private fun createTempDataStore() = PreferenceDataStoreFactory.create {
        File(context.cacheDir, "release_fixes_${UUID.randomUUID()}.preferences_pb")
    }

    // -------------------------------------------------------------------------
    // 1. JSON-Only Kotlin <-> JS Bridge (R8-Safe Primitive String Returns)
    // -------------------------------------------------------------------------
    @Test
    fun jsonOnlyJsBridge_supportsFetchResponseHeadersUrlAndCheerioWithoutCustomJvmTypes() = runBlocking {
        var capturedUserAgent: String? = null
        var capturedAccept: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                capturedUserAgent = chain.request().header("User-Agent")
                capturedAccept = chain.request().header("Accept")
                val url = chain.request().url.toString()
                when {
                    url.contains("/page") -> makeResponse(
                        chain.request(),
                        200,
                        """
                        <html><body>
                          <div class="mirror" data-src="https://cdn.example.org/movie_1080p.m3u8">1080p Hindi</div>
                          <div class="mirror" data-src="https://cdn.example.org/movie_720p.m3u8">720p English</div>
                        </body></html>
                        """.trimIndent(),
                        "text/html",
                    )
                    else -> makeResponse(chain.request(), 404, "not found", "text/plain")
                }
            }
            .build()

        // Direct Kotlin bridge JSON checks (ensuring pure String JSON input/output)
        val rawFetchJson = JsPluginHttpBridge(client).fetchFromRequestJson(
            JSONObject().put("url", "https://example.org/page").put("method", "GET").toString(),
        )
        val parsedFetch = JSONObject(rawFetchJson)
        assertEquals(200, parsedFetch.getInt("status"))
        assertTrue(parsedFetch.getBoolean("ok"))
        assertTrue(capturedUserAgent?.contains("Chrome") == true)
        assertEquals("*/*", capturedAccept)

        val rawHtmlJson = JsoupDomRegistry().queryHtmlJson(
            html = """<div class="mirror" data-src="https://cdn.example.org/a.m3u8">1080p</div>""",
            selector = ".mirror",
            op = "attr",
            arg = "data-src",
        )
        assertEquals("https://cdn.example.org/a.m3u8", JSONObject(rawHtmlJson).getString("value"))

        // Verify bootstrap script uses __nativeFetch & exposes ResponseShim
        val bootstrap = JsPluginBootstrapScript.SOURCE
        assertTrue(bootstrap.contains("__nativeFetch"))
        assertTrue(bootstrap.contains("g.Response = ResponseShim"))

        // Verify QuickJsPluginExecutor runs a plugin end-to-end via JSON-only bridge when QuickJS native lib is available
        val descriptor = NuvioPluginDescriptor(
            id = "hdhub4u_test",
            name = "HDHub4u Test",
            repoId = "cb_providers",
            repoName = "CB Providers",
            repoManifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json",
            scriptUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/hdhub4u.js",
            supportedTypes = listOf("movie"),
            enabledInManifest = true,
        )
        val pluginJs = """
            async function getStreams(tmdbId, mediaType) {
              const u = new URL("https://example.org/page?id=" + tmdbId);
              const res = await fetch(u.toString());
              if (!res.ok) return [];
              const html = await res.text();
              const $ = cheerio.load(html);
              const out = [];
              $(".mirror").each(function(i, el) {
                const src = $(el).attr("data-src");
                const label = $(el).text().trim();
                if (src) out.push({ url: src, quality: label, name: "HDHub4u" });
              });
              return out;
            }
        """.trimIndent()

        val rawJson = try {
            QuickJsPluginExecutor(client).executeGetStreams(
                plugin = descriptor,
                scriptSource = pluginJs,
                tmdbId = "603",
                mediaType = "movie",
                season = null,
                episode = null,
                timeoutMs = 10_000L,
            )
        } catch (t: Throwable) {
            if (t is UnsatisfiedLinkError || t.message?.contains("quickjs", ignoreCase = true) == true) {
                null
            } else {
                throw t
            }
        }
        if (rawJson != null) {
            val arr = JSONArray(rawJson)
            assertEquals(2, arr.length())
            assertEquals("https://cdn.example.org/movie_1080p.m3u8", arr.getJSONObject(0).getString("url"))
        }
    }

    // -------------------------------------------------------------------------
    // 2. Real OkHttp Cancellation on Coroutine Timeout
    // -------------------------------------------------------------------------
    @Test
    fun okHttpAwaitCancellable_cancelsUnderlyingCallImmediatelyOnTimeout() = runBlocking {
        val startedLatch = CountDownLatch(1)
        val cancelledLatch = CountDownLatch(1)
        var capturedCall: Call? = null

        val slowClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val call = chain.call()
                capturedCall = call
                startedLatch.countDown()
                val deadline = System.currentTimeMillis() + 5_000L
                while (!call.isCanceled() && System.currentTimeMillis() < deadline) {
                    Thread.sleep(15L)
                }
                if (call.isCanceled()) {
                    cancelledLatch.countDown()
                    throw java.io.IOException("Canceled")
                }
                makeResponse(chain.request(), 200, "too late", "text/plain")
            }
            .build()

        val result = withTimeoutOrNull(180L) {
            val req = Request.Builder().url("https://slow.example.org/hang").get().build()
            slowClient.newCall(req).awaitCancellable().use { it.code }
        }

        assertNull("Slow call must time out promptly", result)
        assertTrue("Request should have started", startedLatch.await(1, TimeUnit.SECONDS))
        assertTrue("OkHttp Call.cancel() must fire when coroutine times out", cancelledLatch.await(1, TimeUnit.SECONDS))
        assertTrue(capturedCall?.isCanceled() == true)
    }

    // -------------------------------------------------------------------------
    // 3. Probe HEAD -> Range GET Fallback & Clean 403 Rejection (No Soft-Fallback)
    // -------------------------------------------------------------------------
    @Test
    fun probeVerifier_retriesHead403WithRangeGet_passesWhenGetSucceeds_andRejectsWhenGetReturns403() = runBlocking {
        val methods = mutableListOf<String>()
        var rangeHeaderSeen: String? = null
        var uaSeen: String? = null
        var acceptSeen: String? = null
        var refererSeen: String? = null

        // Progressive MP4 endpoint that blocks HEAD (403) but serves Range GET (206)
        val headBlockedGet206Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                methods += req.method
                if (req.method == "GET") {
                    rangeHeaderSeen = req.header("Range")
                    uaSeen = req.header("User-Agent")
                    acceptSeen = req.header("Accept")
                    refererSeen = req.header("Referer")
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .body(ByteArray(512) { 0x42 }.toResponseBody("video/mp4".toMediaType()))
                        .build()
                } else {
                    makeResponse(req, 403, "HEAD disabled", "text/plain")
                }
            }
            .build()

        val validRes = HttpStreamProbeVerifier(headBlockedGet206Client, probeTimeoutMs = 5_000L).verify(
            streamUrl = "https://valid-cdn.example.org/stream/movie_1080p.mp4",
            headers = mapOf("Referer" to "https://edge-origin.example.org/"),
        )
        assertTrue("Valid CDN blocking HEAD must still pass on Range GET 206, got $validRes", validRes is StreamProbeResult.Verified)
        assertEquals(listOf("HEAD", "GET"), methods)
        assertEquals("bytes=0-1023", rangeHeaderSeen)
        assertTrue(uaSeen?.contains("Chrome") == true)
        assertEquals("*/*", acceptSeen)
        assertEquals("https://edge-origin.example.org/", refererSeen)

        // Progressive MP4 returning 403 to BOTH HEAD and Range GET must be cleanly rejected
        val always403Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                makeResponse(chain.request(), 403, "Forbidden by edge token check", "text/plain")
            }
            .build()
        val rejRes = HttpStreamProbeVerifier(always403Client, probeTimeoutMs = 5_000L).verify(
            streamUrl = "https://expired-cdn.example.org/stream/movie_1080p.mp4",
            headers = mapOf("Referer" to "https://edge-origin.example.org/"),
        )
        assertTrue(rejRes is StreamProbeResult.Rejected)
        val rej = rejRes as StreamProbeResult.Rejected
        assertEquals(403, rej.httpStatus)
        assertTrue(rej.errorBodySnippet?.contains("Forbidden by edge token check") == true)
    }

    @Test
    fun streamOrchestrator_rejects403Providers_andFailsOverToVerifiedProvider() = runBlocking {
        val rejected403Provider = object : MediaStreamProvider {
            override val providerId: String = "rejected403_addon"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) = resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Jawan",
                        streamUrl = "https://expired-edge.example.org/jawan/master.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = null,
                        isLive = false,
                        headers = AnimeStreamHeaders(
                            referer = "https://edge-origin.example.org/",
                            origin = "https://edge-origin.example.org",
                            userAgent = "Mozilla/5.0 Chrome/131.0",
                        ),
                        requestHeaders = mapOf(
                            "Referer" to "https://edge-origin.example.org/",
                            "Origin" to "https://edge-origin.example.org",
                            "User-Agent" to "Mozilla/5.0 Chrome/131.0",
                        ),
                        providerId = "rejected403_addon",
                        availableQualities = listOf(
                            StreamQualityOption(
                                label = "1080p",
                                streamUrl = "https://expired-edge.example.org/jawan/master.m3u8",
                                mimeType = "application/x-mpegURL",
                                resolutionHeight = 1080,
                            ),
                        ),
                    ),
                )
            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val reject403Verifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = StreamProbeResult.Rejected(
                reason = "HTTP 403",
                httpStatus = 403,
                errorBodySnippet = "Signed header required by CDN",
            )
        }

        val orchestratorRejectOnly = StreamOrchestrator(
            providersSupplier = { listOf(rejected403Provider) },
            streamVerifier = reject403Verifier,
            perProviderTimeoutMs = 5_000L,
            overallTimeoutMs = 8_000L,
        )

        val failResult = orchestratorRejectOnly.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt15354916",
        )
        assertTrue("403 streams must never be returned via soft-fallback queue, got $failResult", failResult is PlaybackResolutionResult.Failure)

        // Now add a strictly verified provider: verified wins cleanly
        val verifiedProvider = object : MediaStreamProvider {
            override val providerId: String = "cb_hdhub4u"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) = resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Jawan",
                        streamUrl = "https://verified-cdn.example.org/jawan/index.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = null,
                        isLive = false,
                        providerId = "cb_hdhub4u",
                    ),
                )
            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val mixedVerifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = if (streamUrl.contains("verified-cdn")) {
                delay(40L)
                StreamProbeResult.Verified(latencyMs = 40L, resolvedUrl = streamUrl, detectedMimeType = "application/x-mpegURL")
            } else {
                StreamProbeResult.Rejected("HTTP 403", httpStatus = 403)
            }
        }

        val orchestratorMixed = StreamOrchestrator(
            providersSupplier = { listOf(rejected403Provider, verifiedProvider) },
            streamVerifier = mixedVerifier,
            perProviderTimeoutMs = 5_000L,
            overallTimeoutMs = 8_000L,
        )
        val mixedResult = orchestratorMixed.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt15354916",
        ) as PlaybackResolutionResult.Success
        assertEquals("https://verified-cdn.example.org/jawan/index.m3u8", mixedResult.playback.streamUrl)
        assertEquals("cb_hdhub4u", mixedResult.playback.providerId)
    }

    // -------------------------------------------------------------------------
    // 4. providers.json Dead Extractor Cleanup & Diagnostics 200-Char Detail Logging
    // -------------------------------------------------------------------------
    @Test
    fun providersJsonAndDiagnostics_disableDeadExtractors_andLogErrorBodyAndSoftFallbackCount() = runBlocking {
        val assetJson = context.assets.open("providers.json").bufferedReader().use { it.readText() }
        val rootFile = File("../providers.json").takeIf { it.exists() } ?: File("providers.json")
        if (rootFile.exists()) {
            assertEquals(rootFile.readText().trim(), assetJson.trim())
        }

        val offlineClient = OkHttpClient.Builder()
            .addInterceptor { chain -> makeResponse(chain.request(), 503, "offline") }
            .build()
        val configRepo = RemoteProviderConfigRepository(
            dataStore = createTempDataStore(),
            httpClient = offlineClient,
            moshi = moshi,
            bundledAssetJsonLoader = { assetJson },
        )
        val config = configRepo.getResolvedConfig()
        assertEquals(2, config.schemaVersion)
        assertEquals(5_000L, config.defaults.probeTimeoutMs)
        assertEquals(12_000L, StreamOrchestrator.DEFAULT_PER_PROVIDER_TIMEOUT_MS)
        assertEquals(12_000L, StreamOrchestrator.DEFAULT_OVERALL_TIMEOUT_MS)
        assertEquals(12_000L, JsPluginEngine.DEFAULT_PLUGIN_TIMEOUT_MS)
        assertEquals(12_000L, JsPluginEngine.DEFAULT_OVERALL_TIMEOUT_MS)
        assertEquals(5, JsPluginEngine.MAX_PLUGINS_PER_QUERY)

        assertTrue(config.pluginRepositories.any { it.id == "cb_providers" })
        assertTrue(config.pluginRepositories.none { it.id == "all_in_one_nuvio" || it.id == "hindi_nuvio" })
        assertTrue(config.stremioAddons.any { it.id == "webstreamr_mbg" })
        assertTrue(config.stremioAddons.none { it.id == "desiflix" })
        assertTrue(config.filters.blockedAddonIds.contains("desiflix"))
        assertTrue(config.filters.blockedTitleKeywords.contains("expired"))

        // Verify diagnostics logs 200-char error body snippet cleanly without soft-fallback
        val failingAddonClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("softaddon.example/manifest.json") -> makeResponse(
                        chain.request(),
                        200,
                        """{"id":"org.soft","name":"FailingAddon","version":"1.0","types":["movie"],"idPrefixes":["tt"]}""",
                        "application/json",
                    )
                    url.contains("softaddon.example/stream/movie/tt0133093.json") -> makeResponse(
                        chain.request(),
                        200,
                        """{"streams":[{"name":"Broken 1080p","url":"https://cdn.softaddon.example/stream/master.m3u8","behaviorHints":{"proxyHeaders":{"request":{"Referer":"https://softaddon.example/"}}}}]}""",
                        "application/json",
                    )
                    else -> makeResponse(chain.request(), 404, "not found", "text/plain")
                }
            }
            .build()
        val failingAddon = com.example.data.remote.provider.StremioAddonProvider(
            httpClient = failingAddonClient,
            moshi = moshi,
            manifestUrlProvider = { "https://softaddon.example/manifest.json" },
            providerId = "soft_diag",
        )
        val snippetText = "Edge token mismatch on HEAD/Range probe — stream requires ExoPlayer playback session headers"
        val verifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = StreamProbeResult.Rejected(
                reason = "HTTP 403",
                httpStatus = 403,
                errorBodySnippet = snippetText,
            )
        }
        val diagnostics = ProviderHealthDiagnosticsService(
            remoteProviderConfigRepository = configRepo,
            baseHttpClient = offlineClient,
        )
        val report = diagnostics.runStreamResolutionDiagnostic(
            stremioAddons = listOf(failingAddon),
            streamVerifier = verifier,
        )
        val logText = report.toPlainTextLog()
        assertFalse("soft-fallback must not appear in diagnostic log:\n$logText", logText.contains("soft-fallback="))
        assertTrue("Expected 200-char error snippet in diagnostic log:\n$logText", logText.contains(snippetText))
    }
}
