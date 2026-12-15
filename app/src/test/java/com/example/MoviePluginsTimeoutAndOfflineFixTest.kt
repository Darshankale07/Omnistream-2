package com.example

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamProvider
import com.example.domain.resolver.PlaybackResolver
import com.example.data.remote.provider.ProviderHealthCategory
import com.example.data.remote.provider.ProviderStreamResolutionRow
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.StreamResolutionDiagnosticReport
import com.example.data.remote.provider.jsplugin.JsPluginEngine
import com.example.data.remote.provider.jsplugin.JsPluginRepoEndpoint
import com.example.data.remote.provider.jsplugin.JsPluginRepository
import com.example.data.remote.provider.jsplugin.NuvioPluginDescriptor
import com.example.data.remote.provider.jsplugin.QuickJsPluginExecutor
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamQualityOption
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MoviePluginsTimeoutAndOfflineFixTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private lateinit var moshi: Moshi

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        moshi = Moshi.Builder()
            .add(KotlinJsonAdapterFactory())
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // -------------------------------------------------------------------------
    // 1. ConnectivityManager (offline) vs. Provider Timeout (online) in PlayerViewModel
    // -------------------------------------------------------------------------
    @Test
    fun playerViewModel_onlineProviderTimeoutShowsStreamUnavailable_andOnlyTrueOfflineShowsNoInternet() = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val activeNetwork = cm.activeNetwork
            assertNotNull("Expected Robolectric activeNetwork", activeNetwork)

            // Configure validated online network capabilities
            val onlineCaps = ShadowNetworkCapabilities.newInstance()
            shadowOf(onlineCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(onlineCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            shadowOf(cm).setNetworkCapabilities(activeNetwork, onlineCaps)

            assertTrue(
                "Device with INTERNET + VALIDATED capabilities must be detected as online",
                PlayerViewModel.isDeviceOnline(context),
            )

            // Provider that simulates a timeout / NETWORK_ERROR while device IS online
            val timeoutProvider = object : MediaStreamProvider {
                override val providerId: String = "timeout_movie_provider"
                override suspend fun isConfigured(): Boolean = true
                override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)

                override suspend fun resolveEpisodeStream(
                    tmdbId: Long,
                    seasonNumber: Int,
                    episodeNumber: Int,
                ): PlaybackResolutionResult =
                    PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
            }

            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(timeoutProvider) },
                streamCacheDao = db.mediaStreamCacheDao(),
                moshi = moshi,
                perProviderTimeoutMs = 2_000L,
                overallTimeoutMs = 3_000L,
            )
            val resolver = PlaybackResolver(
                archiveApi = dummyArchiveApi(),
                iptvApi = dummyIptvApi(),
                streamOrchestrator = orchestrator,
            )

            val onlineVm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.TMDB_MOVIE,
                    exactId = "603",
                    title = "The Matrix",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { PlayerViewModel.isDeviceOnline(context) },
            )

            awaitUntil { !onlineVm.uiState.value.isResolving && onlineVm.uiState.value.error != null }
            assertFalse(
                "Online provider timeout must NEVER set isOfflineError = true",
                onlineVm.uiState.value.isOfflineError,
            )
            assertEquals(
                "Online provider timeout must show STREAM_UNVERIFIED ('No playable streams found from active sources')",
                FriendlyError.STREAM_UNVERIFIED,
                onlineVm.uiState.value.error,
            )

            // Now remove NET_CAPABILITY_VALIDATED (device genuinely lacks validated internet)
            val unvalidatedCaps = ShadowNetworkCapabilities.newInstance()
            shadowOf(unvalidatedCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(cm).setNetworkCapabilities(activeNetwork, unvalidatedCaps)
            assertFalse(
                "Network without NET_CAPABILITY_VALIDATED must report offline",
                PlayerViewModel.isDeviceOnline(context),
            )

            val offlineVm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.TMDB_MOVIE,
                    exactId = "603",
                    title = "The Matrix",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { PlayerViewModel.isDeviceOnline(context) },
            )

            awaitUntil { !offlineVm.uiState.value.isResolving && offlineVm.uiState.value.error != null }
            assertTrue(
                "True offline device must set isOfflineError = true",
                offlineVm.uiState.value.isOfflineError,
            )
            assertEquals(FriendlyError.NETWORK, offlineVm.uiState.value.error)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 2. Nuvio Compatibility: axios, cheerio-without-node-native, crypto-js,
    //    mediaType = "tv" / "movie", AbortController/setTimeout, Call cancellation,
    //    and last-3 console log capture in diagnostics
    // -------------------------------------------------------------------------
    @Test
    fun jsPluginEngine_supportsAxiosCheerioCryptoJsMediaTypeTvAndRealSetTimeoutAbortController() = runBlocking {
        val mockHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("/search") -> {
                        val finalReq = req.newBuilder()
                            .url("https://mirror.example.org/watch/one-piece-s1e1")
                            .build()
                        buildResponse(
                            request = finalReq,
                            code = 200,
                            contentType = "text/html",
                            body = """
                                <html><body>
                                  <div class="list">
                                    <a class="ep" data-stream="https://cdn.example.org/onepiece/1080p.m3u8">1080p Hindi</a>
                                    <span class="note">Dual Audio</span>
                                  </div>
                                </body></html>
                            """.trimIndent(),
                        )
                    }
                    else -> buildResponse(req, 404, "text/plain", "Not Found")
                }
            }
            .build()

        val pluginScript = """
            const axios = require('axios');
            const cheerio = require('cheerio-without-node-native');
            const CryptoJS = require('crypto-js');

            async function getStreams(tmdbId, mediaType, season, episode) {
              if (mediaType !== 'tv') {
                throw new Error('Expected mediaType tv, got ' + mediaType);
              }
              if (typeof tmdbId !== 'string' || tmdbId !== '37854') {
                throw new Error('Expected string tmdbId 37854, got ' + tmdbId);
              }
              // Verify setTimeout does NOT immediately fire AbortController at 0ms
              const ac = new AbortController();
              const timer = setTimeout(() => ac.abort(), 5000);
              const api = axios.create({ headers: { 'X-Custom': 'NuvioTest' } });
              const res = await api.get('https://mirror.example.org/search?q=' + tmdbId, { signal: ac.signal });
              clearTimeout(timer);
              if (!res.request || !res.request.res || !res.request.res.responseUrl.includes('/watch/one-piece-s1e1')) {
                throw new Error('Missing axios request.res.responseUrl');
              }

              const $ = cheerio.load(res.data);
              const streamLink = $('div.list').find('a.ep').first().attr('data-stream');
              const label = $('a.ep').next().text().trim();

              // Verify CryptoJS AES round-trip + SHA256
              const encrypted = CryptoJS.AES.encrypt(streamLink, 'secret-key').toString();
              const decrypted = CryptoJS.AES.decrypt(encrypted, 'secret-key').toString(CryptoJS.enc.Utf8);
              const hash = CryptoJS.SHA256('ok').toString(CryptoJS.enc.Hex);
              if (!hash || hash.length !== 64) throw new Error('SHA256 failed');

              return [{
                name: 'OnePiece ' + label + ' S' + season + 'E' + episode,
                title: '1080p ' + label,
                url: decrypted,
                quality: '1080p'
              }];
            }
            module.exports = { getStreams };
        """.trimIndent()

        val manifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json"
        val scriptUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/providers/onepiece_test.js"
        val repoClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val u = chain.request().url.toString()
                when (u) {
                    manifestUrl -> buildResponse(
                        chain.request(),
                        200,
                        "application/json",
                        """{"name":"CB","scrapers":[{"id":"op_test","name":"OP Test","filename":"providers/onepiece_test.js","supportedTypes":["tv"],"enabled":true}]}""",
                    )
                    scriptUrl -> buildResponse(chain.request(), 200, "application/javascript", pluginScript)
                    else -> buildResponse(chain.request(), 404, "text/plain", "Not Found")
                }
            }
            .build()

        val cacheDir = File(context.cacheDir, "nuvio_compat_test_${System.nanoTime()}")
        val repository = JsPluginRepository(
            cacheRootDir = cacheDir,
            baseHttpClient = repoClient,
            repoEndpointsProvider = { listOf(JsPluginRepoEndpoint("cb_providers", manifestUrl, priority = 1)) },
        )
        val executor = QuickJsPluginExecutor(mockHttpClient)
        val engine = JsPluginEngine(
            repository = repository,
            scriptExecutor = executor,
            perPluginTimeoutMs = 8_000L,
            overallTimeoutMs = 12_000L,
        )

        val streams = engine.resolveStreams(
            StreamQuery(
                exactId = "21",
                source = MediaSource.ANIME,
                title = "One Piece",
                tmdbId = "37854",
                seasonNumber = 1,
                episodeNumber = 1,
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )

        assertEquals(1, streams.size)
        assertEquals("https://cdn.example.org/onepiece/1080p.m3u8", streams.first().url)
        assertTrue(streams.first().quality.contains("1080p"))
    }

    @Test
    fun jsPluginExecutor_cancelsInFlightOkHttpCallsOnTimeout_andCapturesLast3ConsoleLogs() = runBlocking {
        val callStarted = CountDownLatch(1)
        val callCancelledLatch = CountDownLatch(1)

        val hangingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                callStarted.countDown()
                val call = chain.call()
                val deadline = System.currentTimeMillis() + 10_000L
                while (System.currentTimeMillis() < deadline) {
                    if (call.isCanceled()) {
                        callCancelledLatch.countDown()
                        throw IOException("Canceled")
                    }
                    try {
                        Thread.sleep(25L)
                    } catch (ie: InterruptedException) {
                        callCancelledLatch.countDown()
                        throw IOException("Interrupted", ie)
                    }
                }
                buildResponse(chain.request(), 200, "text/plain", "too late")
            }
            .build()

        val hangingScript = """
            async function getStreams(tmdbId, mediaType) {
              console.log('line-1-old');
              console.log('line-2-search');
              console.warn('line-3-host-slow');
              console.error('line-4-fetching-hang');
              await fetch('https://stalled.example.org/movie/' + tmdbId);
              return [];
            }
            module.exports = { getStreams };
        """.trimIndent()

        val plugin = NuvioPluginDescriptor(
            id = "stalled_movie_plugin",
            name = "StalledMovie",
            scriptUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/providers/stalled.js",
            repoId = "cb_providers",
            repoName = "CB Providers",
            repoManifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json",
            supportedTypes = listOf("movie"),
        )

        val executor = QuickJsPluginExecutor(hangingClient)
        val startedAt = System.currentTimeMillis()
        val outcome = executor.executeGetStreamsWithLogs(
            plugin = plugin,
            scriptSource = hangingScript,
            tmdbId = "603",
            mediaType = "movie",
            season = null,
            episode = null,
            timeoutMs = 700L,
        )
        val elapsedMs = System.currentTimeMillis() - startedAt

        assertTrue("HTTP call must have started", callStarted.await(2, TimeUnit.SECONDS))
        assertNull("Timed-out plugin must return null rawOutput", outcome.rawOutput)
        assertNull("Watchdog timeout must report clean Timeout, not JS Error", outcome.errorMessage)
        assertTrue("Timed-out plugin must finish promptly instead of hanging (took ${elapsedMs}ms)", elapsedMs < 4_000L)
        assertTrue("In-flight OkHttp call must be cancelled when plugin times out", callCancelledLatch.await(2, TimeUnit.SECONDS))

        // Verify only last 3 console log lines are retained
        assertEquals(3, outcome.consoleLogs.size)
        assertEquals("line-2-search", outcome.consoleLogs[0])
        assertEquals("[WARN] line-3-host-slow", outcome.consoleLogs[1])
        assertEquals("[ERR] line-4-fetching-hang", outcome.consoleLogs[2])

        // Verify diagnostic plain-text report includes console logs when verifiedPlayableCount == 0
        val report = StreamResolutionDiagnosticReport(
            testQuerySummary = "The Matrix (tt0133093)",
            testedAtMs = 1_000L,
            rows = listOf(
                ProviderStreamResolutionRow(
                    providerId = "js_stalled_movie_plugin",
                    providerName = "StalledMovie (JS • CB Providers)",
                    category = ProviderHealthCategory.JS_PLUGIN_REPO,
                    queriedTargets = listOf("movie/tmdb:603"),
                    rawCandidatesCount = 0,
                    verifiedPlayableCount = 0,
                    latencyMs = elapsedMs,
                    failureReason = "Timed out after 15s",
                    consoleLogs = outcome.consoleLogs,
                ),
            ),
        )
        val logText = report.toPlainTextLog()
        assertTrue(logText.contains("console: line-2-search"))
        assertTrue(logText.contains("console: [WARN] line-3-host-slow"))
        assertTrue(logText.contains("console: [ERR] line-4-fetching-hang"))
    }

    // -------------------------------------------------------------------------
    // 3. Cross-Repo Plugin Deduplication & Updated providers.json
    // -------------------------------------------------------------------------
    @Test
    fun jsPluginRepository_deduplicatesByNormalizedIdAndName_keepingHigherPriorityRepo() = runBlocking {
        val cbManifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json"
        val aioManifestUrl = "https://raw.githubusercontent.com/NuvioPlugin/All-in-One-Nuvio/refs/heads/main/manifest.json"

        val cbJson = """
            {
              "name": "CB Providers",
              "scrapers": [
                { "id": "vegamovies", "name": "VegaMovies", "filename": "providers/vegamovies.js", "enabled": true },
                { "id": "hdhub4u", "name": "HDHub4u", "filename": "providers/hdhub4u.js", "enabled": true }
              ]
            }
        """.trimIndent()
        val aioJson = """
            {
              "name": "All-in-One Nuvio",
              "scrapers": [
                { "id": "vega-movies", "name": "Vega Movies", "filename": "providers/vega_dup.js", "enabled": true },
                { "id": "hdhub_alt", "name": "HDHub 4U", "filename": "providers/hdhub_dup.js", "enabled": true },
                { "id": "moviesmod", "name": "MoviesMod", "filename": "providers/moviesmod.js", "enabled": true }
              ]
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                when (chain.request().url.toString()) {
                    cbManifestUrl -> buildResponse(chain.request(), 200, "application/json", cbJson)
                    aioManifestUrl -> buildResponse(chain.request(), 200, "application/json", aioJson)
                    else -> buildResponse(chain.request(), 404, "text/plain", "Not Found")
                }
            }
            .build()

        val repo = JsPluginRepository(
            cacheRootDir = File(context.cacheDir, "dedupe_test_${System.nanoTime()}"),
            baseHttpClient = client,
            repoEndpointsProvider = {
                listOf(
                    JsPluginRepoEndpoint("all_in_one_nuvio", aioManifestUrl, priority = 2),
                    JsPluginRepoEndpoint("cb_providers", cbManifestUrl, priority = 1),
                )
            },
        )

        val snapshot = repo.loadCatalog(forceRefresh = true)
        val ids = snapshot.plugins.map { it.descriptor.id }
        assertEquals(3, snapshot.plugins.size)
        assertTrue(ids.contains("vegamovies"))
        assertTrue(ids.contains("hdhub4u"))
        assertTrue(ids.contains("moviesmod"))
        assertFalse("Duplicate VegaMovies from priority 2 repo must be skipped", ids.contains("vega-movies"))
        assertFalse("Duplicate HDHub4u from priority 2 repo must be skipped", ids.contains("hdhub_alt"))
        assertEquals("cb_providers", snapshot.plugins.first { it.descriptor.id == "vegamovies" }.descriptor.repoId)
    }

    // -------------------------------------------------------------------------
    // 4. Batched Probing (Batches of 6) & Early Stop at 3 Verified Streams
    // -------------------------------------------------------------------------
    @Test
    fun streamOrchestrator_probesInBatchesOf6_andStopsEarlyAfter3VerifiedStreams() = runBlocking {
        val probeCount = AtomicInteger(0)
        val qualities = (1..24).map { idx ->
            StreamQualityOption(
                label = if (idx <= 10) "1080p • Hindi Mirror $idx" else "720p Mirror $idx",
                resolutionHeight = if (idx <= 10) 1080 else 720,
                streamUrl = "https://cdn.example.org/stream_$idx.m3u8",
                mimeType = "application/x-mpegURL",
            )
        }
        val provider = object : MediaStreamProvider {
            override val providerId: String = "animesalt_like_provider"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = tmdbId.toString(),
                        source = MediaSource.TMDB_MOVIE,
                        title = "Test Movie",
                        streamUrl = qualities.first().streamUrl,
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 7_200L,
                        isLive = false,
                        providerId = providerId,
                        availableQualities = qualities,
                    ),
                )

            override suspend fun resolveEpisodeStream(
                tmdbId: Long,
                seasonNumber: Int,
                episodeNumber: Int,
            ): PlaybackResolutionResult = resolveMovieStream(tmdbId)
        }

        // First 6 links: 3 pass verification, 3 fail -> should stop after batch 1 (6 probes) and NEVER probe links 7..24!
        val verifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult {
                probeCount.incrementAndGet()
                val idx = Regex("""stream_(\d+)\.m3u8""").find(streamUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 99
                return if (idx in setOf(1, 2, 3)) {
                    StreamProbeResult.Verified(latencyMs = 40L + idx, resolvedUrl = streamUrl, detectedMimeType = "application/x-mpegURL")
                } else {
                    StreamProbeResult.Rejected("HTTP 404", httpStatus = 404)
                }
            }
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(provider) },
            streamCacheDao = db.mediaStreamCacheDao(),
            moshi = moshi,
            streamVerifier = verifier,
        )

        val result = orchestrator.resolveStream(
            source = MediaSource.TMDB_MOVIE,
            exactId = "603",
            preferredAudioLanguage = AudioLanguagePreference.HINDI,
        )

        assertTrue("Expected Success", result is PlaybackResolutionResult.Success)
        assertEquals(
            "Probing must stop after batch 1 (6 candidates) once 3 verified streams pass, instead of probing all 24",
            6,
            probeCount.get(),
        )
    }

    // -------------------------------------------------------------------------
    // 5. Reject JSON/HTML Error Payloads from HTTP 403 Soft-Fallback Queue
    // -------------------------------------------------------------------------
    @Test
    fun streamProbeVerifier_rejectsJsonAndErrorBodiesFromSoftFallback403_whileAllowingPlainCdn403() = runBlocking {
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("/expired-json") -> buildResponse(
                        chain.request(),
                        403,
                        "application/json",
                        """{"error":"Invalid or expired token"}""",
                    )
                    url.contains("/plain-json-body") -> buildResponse(
                        chain.request(),
                        403,
                        "text/plain",
                        """{"message":"Invalid or expired stream link"}""",
                    )
                    url.contains("/html-cf") -> buildResponse(
                        chain.request(),
                        403,
                        "text/html",
                        "<!doctype html><html><title>Just a moment...</title></html>",
                    )
                    url.contains("/cdn-protected") -> buildResponse(
                        chain.request(),
                        403,
                        "text/plain",
                        "Forbidden",
                    )
                    else -> buildResponse(chain.request(), 404, "text/plain", "Not Found")
                }
            }
            .build()

        val verifier = HttpStreamProbeVerifier(mockClient, probeTimeoutMs = 3_000L)

        val jsonRes = verifier.verify("https://proxy.example.org/expired-json.m3u8") as StreamProbeResult.Rejected
        assertEquals(403, jsonRes.httpStatus)
        assertTrue(jsonRes.isJsonOrErrorPayload)
        assertFalse("JSON 403 error payload must NOT enter soft-fallback queue", jsonRes.isSoftFallback403Eligible)

        val plainJsonRes = verifier.verify("https://proxy.example.org/plain-json-body.m3u8") as StreamProbeResult.Rejected
        assertEquals(403, plainJsonRes.httpStatus)
        assertTrue(plainJsonRes.isJsonOrErrorPayload)
        assertFalse("Text body starting with { or containing 'Invalid or expired' must NOT enter soft-fallback", plainJsonRes.isSoftFallback403Eligible)

        val htmlRes = verifier.verify("https://proxy.example.org/html-cf.m3u8") as StreamProbeResult.Rejected
        assertEquals(403, htmlRes.httpStatus)
        assertTrue(htmlRes.isHtmlErrorPage)
        assertFalse("HTML 403 challenge page must NOT enter soft-fallback", htmlRes.isSoftFallback403Eligible)

        val cdnRes = verifier.verify("https://proxy.example.org/cdn-protected.m3u8") as StreamProbeResult.Rejected
        assertEquals(403, cdnRes.httpStatus)
        assertFalse(cdnRes.isHtmlErrorPage)
        assertFalse(cdnRes.isJsonOrErrorPayload)
        assertTrue("Clean CDN 403 rejection should stay eligible for soft-fallback", cdnRes.isSoftFallback403Eligible)
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(25L)
        }
    }

    private fun buildResponse(
        request: Request,
        code: Int,
        contentType: String,
        body: String,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "Error")
        .header("Content-Type", contentType)
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    private fun dummyArchiveApi(): ArchiveApi = object : ArchiveApi {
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

    private fun dummyIptvApi(): IptvApi = object : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
        override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
    }
}
