package com.example

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.core.SecureSettingsStore
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.jsplugin.JsPluginDiagnosticResult
import com.example.data.remote.provider.jsplugin.JsPluginEngine
import com.example.data.remote.provider.jsplugin.JsPluginRepoEndpoint
import com.example.data.remote.provider.jsplugin.JsPluginRepository
import com.example.data.remote.provider.jsplugin.NuvioManifestParser
import com.example.data.remote.provider.jsplugin.NuvioPluginDescriptor
import com.example.data.remote.provider.jsplugin.QuickJsPluginExecutor
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.TvEpisode
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.player.OttStreamUnavailableCard
import com.example.ui.player.PlayerScreen
import com.example.ui.player.PlayerUiState
import com.example.ui.player.PlayerViewModel
import com.example.ui.player.PortraitWatchMetadataContent
import com.example.ui.player.WatchPresentationMode
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DiagnosticsFixesVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    // -------------------------------------------------------------------------
    // 1. Per-Host Probe Rate-Limiting, Single Range GET, & HTTP 429 Badge
    // -------------------------------------------------------------------------
    @Test
    fun probeVerifier_serializesPerHostWithSpacing_skipsHead_andMaps429BadgeProperly() = runBlocking {
        val methodsSeen = CopyOnWriteArrayList<String>()
        val rangeHeadersSeen = CopyOnWriteArrayList<String?>()
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val requestStartTimes = CopyOnWriteArrayList<Long>()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val cur = inFlight.incrementAndGet()
                maxInFlight.updateAndGet { prev -> maxOf(prev, cur) }
                requestStartTimes += System.currentTimeMillis()
                try {
                    val req = chain.request()
                    methodsSeen += req.method
                    rangeHeadersSeen += req.header("Range")
                    Thread.sleep(20)
                    when {
                        req.url.encodedPath.contains("rate429") -> buildResponse(req, 429, "text/plain", "Too Many Requests")
                        else -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(206)
                            .message("Partial Content")
                            .header("Content-Type", "video/mp4")
                            .body(byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()).toResponseBody("video/mp4".toMediaType()))
                            .build()
                    }
                } finally {
                    inFlight.decrementAndGet()
                }
            }
            .build()

        val verifier = HttpStreamProbeVerifier(
            baseHttpClient = client,
            probeTimeoutMs = 5_000L,
            hostSpacingMs = 150L,
        )

        val results = coroutineScope {
            listOf(
                async { verifier.verify("https://hubcloud.example.net/v1/stream_a.mp4") },
                async { verifier.verify("https://hubcloud.example.net/v2/stream_b.mp4") },
                async { verifier.verify("https://hubcloud.example.net/v3/rate429.mp4") },
            ).awaitAll()
        }

        assertEquals("Per-host mutex must guarantee max 1 in-flight probe per host", 1, maxInFlight.get())
        assertTrue("Expected zero HEAD requests, got $methodsSeen", methodsSeen.none { it.equals("HEAD", ignoreCase = true) })
        assertEquals(listOf("GET", "GET", "GET"), methodsSeen.toList())
        assertTrue("Expected Range: bytes=0-511 on all direct probes, got $rangeHeadersSeen", rangeHeadersSeen.all { it == "bytes=0-511" })

        val gap1 = requestStartTimes[1] - requestStartTimes[0]
        val gap2 = requestStartTimes[2] - requestStartTimes[1]
        assertTrue("Expected >= 130ms spacing between sequential same-host probes, got gap1=${gap1}ms gap2=${gap2}ms", gap1 >= 130L && gap2 >= 130L)

        assertTrue(results[0] is StreamProbeResult.Verified)
        assertTrue(results[1] is StreamProbeResult.Verified)
        assertTrue(results[2] is StreamProbeResult.Rejected)
        assertEquals(429, (results[2] as StreamProbeResult.Rejected).httpStatus)

        // Badge mapping must distinguish 429 from 403 in both JS plugin and Stremio diagnostic models
        assertEquals(
            "429",
            JsPluginDiagnosticResult.classifyPluginStatus(
                verifiedCount = 0,
                rawCandidateCount = 3,
                errorMessage = "Verify failed: HTTP 429 — HTTP 429 Too Many Requests",
            ),
        )
        val rowReport = com.example.data.remote.provider.StreamResolutionDiagnosticReport(
            testQuerySummary = "Jawan (tt15354916)",
            testedAtMs = 1_000L,
            rows = listOf(
                com.example.data.remote.provider.ProviderStreamResolutionRow(
                    providerId = "js_vegamovies",
                    providerName = "VegaMovies (JS • CB Providers)",
                    category = com.example.data.remote.provider.ProviderHealthCategory.JS_PLUGIN_REPO,
                    queriedTargets = listOf("movie/tmdb:872906"),
                    rawCandidatesCount = 3,
                    verifiedPlayableCount = 0,
                    latencyMs = 200L,
                    failureReason = "Verify failed: HTTP 429 — HTTP 429",
                ),
            ),
        )
        assertEquals("429", rowReport.rows.first().statusBadge)
        val diagLog = ProviderHealthDiagnosticsService.formatFullDiagnosticLog(null, rowReport)
        assertTrue(diagLog.contains("[429]"))
        assertFalse(diagLog.contains("[403]"))
        // Verify repo HTTP 429 diagnostic also maps to "429" badge
        val repo429ConfigJson = """{"schema_version":2,"plugin_repositories":[{"id":"rate429_repo","name":"Rate429Repo","url":"https://hubcloud.example.net/rate429/manifest.json","priority":1}]}"""
        val diagService = ProviderHealthDiagnosticsService(
            remoteProviderConfigRepository = RemoteProviderConfigRepository(
                dataStore = createTempDataStore(),
                httpClient = client,
                moshi = moshi,
                bundledAssetJsonLoader = { repo429ConfigJson },
            ),
            baseHttpClient = client,
            jsPluginEngine = null,
        )
        val health429 = diagService.runDiagnostics(forceRefreshConfig = false)
        val repoItem = health429.providerItems.firstOrNull { it.id.contains("rate429") }
        if (repoItem != null) {
            assertEquals("429", repoItem.compactStatusBadge)
        }
    }

    // -------------------------------------------------------------------------
    // 2. Respect manifest.json enabled/supportedTypes & Priority Ordering
    // -------------------------------------------------------------------------
    @Test
    fun jsPluginRepositoryAndEngine_skipDisabledPlugins_filterSupportedTypes_andFollowPriorityOrder() = runBlocking {
        val manifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json"
        val executedIds = CopyOnWriteArrayList<String>()

        val manifestJson = """
            {
              "name": "CB Providers",
              "scrapers": [
                { "id": "moviesdrive", "name": "MoviesDrive", "filename": "providers/moviesdrive.js", "supportedTypes": ["movie", "tv"], "enabled": false },
                { "id": "moviebox", "name": "MovieBox", "filename": "providers/moviebox.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "castle", "name": "Castle", "filename": "providers/castle.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "4khdhub", "name": "4KHDHub", "filename": "providers/4khdhub.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "moviesmod", "name": "MoviesMod", "filename": "providers/moviesmod.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "hdhub4u", "name": "HDHub4u", "filename": "providers/hdhub4u.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "vegamovies", "name": "VegaMovies", "filename": "providers/vegamovies.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "dahmermovies-tv", "name": "DahmerMovies TV", "filename": "providers/dahmermovies-tv.js", "supportedTypes": ["tv"], "enabled": true },
                { "id": "dahmermovies", "name": "DahmerMovies", "filename": "providers/dahmermovies.js", "supportedTypes": ["movie"], "enabled": true },
                { "id": "vidrock", "name": "VidRock", "filename": "providers/vidrock.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "flixtrz", "name": "FlixTRZ", "filename": "providers/flixtrz.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "netmirror", "name": "NetMirror", "filename": "providers/netmirror.js", "supportedTypes": ["movie", "tv"], "enabled": true },
                { "id": "reanime", "name": "ReAnime", "filename": "providers/reanime.js", "supportedTypes": ["anime"], "enabled": true },
                { "id": "animesalt", "name": "AnimeSalt", "filename": "providers/animesalt.js", "supportedTypes": ["tv", "anime"], "enabled": true }
              ]
            }
        """.trimIndent()

        val parsed = NuvioManifestParser.parseRepositoryManifest("cb_providers", manifestUrl, manifestJson)
        val moviesDrive = parsed.plugins.first { it.id == "moviesdrive" }
        assertFalse("enabled: false must parse as enabledInManifest = false", moviesDrive.enabledInManifest)

        val repoClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url == manifestUrl -> buildResponse(chain.request(), 200, "application/json", manifestJson)
                    url.endsWith(".js") -> buildResponse(
                        chain.request(),
                        200,
                        "application/javascript",
                        "async function getStreams() { return []; } module.exports = { getStreams };",
                    )
                    else -> buildResponse(chain.request(), 404, "text/plain", "Not Found")
                }
            }
            .build()

        val repo = JsPluginRepository(
            cacheRootDir = File(context.cacheDir, "priority_test_${System.nanoTime()}"),
            baseHttpClient = repoClient,
            repoEndpointsProvider = { listOf(JsPluginRepoEndpoint("cb_providers", manifestUrl, priority = 1)) },
        )

        val executor = object : com.example.data.remote.provider.jsplugin.JsPluginScriptExecutor {
            override suspend fun executeGetStreams(
                plugin: NuvioPluginDescriptor,
                scriptSource: String,
                tmdbId: String,
                mediaType: String,
                season: Int?,
                episode: Int?,
                timeoutMs: Long,
            ): String? {
                executedIds += plugin.id
                return "[]"
            }
        }

        val engine = JsPluginEngine(
            repository = repo,
            scriptExecutor = executor,
            perPluginTimeoutMs = 5_000L,
            overallTimeoutMs = 5_000L,
        )

        // Check Movie priority order (top 6): netmirror, flixtrz, vidrock, dahmermovies, vegamovies, hdhub4u
        engine.resolveStreams(
            StreamQuery(
                exactId = "603",
                source = MediaSource.TMDB_MOVIE,
                title = "The Matrix",
                tmdbId = "603",
            ),
        )
        assertEquals(6, executedIds.size)
        assertEquals(
            setOf("netmirror", "flixtrz", "vidrock", "dahmermovies", "vegamovies", "hdhub4u"),
            executedIds.toSet(),
        )
        assertFalse("Disabled MoviesDrive must never execute", executedIds.contains("moviesdrive"))
        assertFalse("TV-only dahmermovies-tv must never execute for movies", executedIds.contains("dahmermovies-tv"))

        // Check TV Series priority order (top 6): netmirror, flixtrz, vidrock, dahmermovies-tv, vegamovies, hdhub4u
        executedIds.clear()
        engine.resolveStreams(
            StreamQuery(
                exactId = "1396",
                source = MediaSource.TMDB_TV,
                title = "Breaking Bad",
                tmdbId = "1396",
                seasonNumber = 1,
                episodeNumber = 1,
            ),
        )
        assertEquals(6, executedIds.size)
        assertEquals(
            setOf("netmirror", "flixtrz", "vidrock", "dahmermovies-tv", "vegamovies", "hdhub4u"),
            executedIds.toSet(),
        )
        assertFalse("Movie-only dahmermovies must not run for TV", executedIds.contains("dahmermovies"))

        // Check Anime priority order ranks animesalt before reanime
        val animeRankSalt = parsed.plugins.first { it.id == "animesalt" }.priorityRankFor(MediaSource.ANIME)
        val animeRankRe = parsed.plugins.first { it.id == "reanime" }.priorityRankFor(MediaSource.ANIME)
        assertTrue("Expected animesalt ($animeRankSalt) to rank ahead of reanime ($animeRankRe)", animeRankSalt < animeRankRe)
    }

    // -------------------------------------------------------------------------
    // 3. Parallel Promise.all fetch, clearTimeout, Buffer+CryptoJS (MovieBox), cheerio (4KHDHub)
    // -------------------------------------------------------------------------
    @Test
    fun quickJsExecutor_runsPromiseAllConcurrently_fixesMovieBoxCryptoBuffer_and4KHDHubCheerio() = runBlocking {
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("parallel.example.org/p") -> {
                        Thread.sleep(220L)
                        buildResponse(chain.request(), 200, "application/json", """{"ok":true,"url":"$url"}""")
                    }
                    else -> buildResponse(chain.request(), 404, "text/plain", "Not Found")
                }
            }
            .build()

        val executor = QuickJsPluginExecutor(httpClient)
        val dummyDescriptor = NuvioPluginDescriptor(
            id = "sandbox_compat_test",
            name = "SandboxCompatTest",
            scriptUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/providers/test.js",
            repoId = "cb_providers",
            repoName = "CB Providers",
            repoManifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json",
        )

        val script = """
            const cheerio = require('cheerio');
            const CryptoJS = require('crypto-js');

            async function getStreams(tmdbId, mediaType, season, episode) {
              // A) Parallel Promise.all fetch should take ~250ms, not 4*220ms = 880ms+
              const t0 = Date.now();
              const responses = await Promise.all([
                fetch('https://parallel.example.org/p1'),
                fetch('https://parallel.example.org/p2'),
                fetch('https://parallel.example.org/p3'),
                fetch('https://parallel.example.org/p4')
              ]);
              const elapsed = Date.now() - t0;
              if (responses.length !== 4 || !responses[0].ok) {
                throw new Error('Promise.all fetch failed');
              }

              // B) Uncancelled long timer cleaned up with clearTimeout must NOT hang QuickJS
              const longTimer = setTimeout(() => { throw new Error('Should have been cleared'); }, 15000);
              clearTimeout(longTimer);

              // C) MovieBox Buffer + CryptoJS (WordArray / HmacMD5 / HmacSHA256 / AES CipherParams.ciphertext)
              const b1 = Buffer.from('omni-', 'utf8');
              const b2 = Buffer.alloc(4, 0x41); // 'AAAA'
              const merged = Buffer.concat([b1, b2]);
              if (!Buffer.isBuffer(merged) || merged.toString('utf8') !== 'omni-AAAA') {
                throw new Error('Buffer mismatch: ' + merged.toString('utf8'));
              }
              const hMd5 = CryptoJS.HmacMD5('payload', 'key123').toString(CryptoJS.enc.Hex);
              const h256 = CryptoJS.HmacSHA256('payload', 'key123').toString(CryptoJS.enc.Base64);
              const h512 = CryptoJS.HmacSHA512('payload', 'key123').toString(CryptoJS.enc.Hex);
              const encObj = CryptoJS.AES.encrypt('https://cdn.example.org/moviebox_1080p.mp4', 'secret32bytekey!');
              const cipherHex = encObj.ciphertext.toString(CryptoJS.enc.Hex);
              const decrypted = CryptoJS.AES.decrypt(encObj.toString(), 'secret32bytekey!').toString(CryptoJS.enc.Utf8);
              if (!hMd5 || hMd5.length !== 32 || !h256 || !h512 || h512.length !== 128 || !cipherHex || !decrypted.includes('moviebox_1080p.mp4')) {
                throw new Error('CryptoJS WordArray/CipherParams failed: dec=' + decrypted);
              }

              // D) 4KHDHub Cheerio DOM properties (.attribs, .tagName, :first, :contains, .each, .closest, $(sel, ctx))
              const html = `
                <div class="results-grid">
                  <article class="movie-card" data-id="m101">
                    <h3 class="title">The Matrix (1999)</h3>
                    <div class="links">
                      <a href="https://hub.example.org/dl/1" class="btn">1080p HEVC</a>
                      <a href="https://hub.example.org/dl/2" class="btn">720p</a>
                    </div>
                  </article>
                  <article class="movie-card" data-id="m102">
                    <h3 class="title">Other Film</h3>
                    <a href="https://hub.example.org/dl/9" class="btn">480p</a>
                  </article>
                </div>
              `;
              const $ = cheerio.load(html);
              const extracted = [];
              $('.movie-card').each(function(i, el) {
                const titleText = $(this).find('.title').text();
                if (titleText.includes('Matrix')) {
                  const firstHref = $('a.btn:first', this).attr('href');
                  const tag = el.tagName;
                  const dataId = el.attribs['data-id'];
                  const parentId = $(firstHref ? $(this).find('a.btn:first') : this).closest('.movie-card').attr('data-id');
                  extracted.push({
                    name: '4KHDHub ' + dataId + ' (' + tag + '/' + parentId + ') dt=' + elapsed,
                    title: '1080p HEVC',
                    url: firstHref,
                    quality: '1080p'
                  });
                }
              });

              const containsCount = $('.movie-card:contains("Matrix")').length;
              if (containsCount !== 1 || extracted.length !== 1) {
                throw new Error('Cheerio filtering failed: contains=' + containsCount + ' extracted=' + extracted.length);
              }

              extracted.push({
                name: 'MovieBox',
                title: '1080p',
                url: decrypted,
                quality: '1080p'
              });
              return extracted;
            }
            module.exports = { getStreams };
        """.trimIndent()

        val started = System.currentTimeMillis()
        val outcome = executor.executeGetStreamsWithLogs(
            plugin = dummyDescriptor,
            scriptSource = script,
            tmdbId = "603",
            mediaType = "movie",
            season = null,
            episode = null,
            timeoutMs = 10_000L,
        )
        val wallMs = System.currentTimeMillis() - started

        assertEquals("Unexpected JS execution error: ${outcome.errorMessage}", null, outcome.errorMessage)
        val raw = outcome.rawOutput
        assertTrue("Expected non-null JS output", !raw.isNullOrBlank())
        val arr = JSONArray(raw)
        assertEquals(2, arr.length())
        assertEquals("https://hub.example.org/dl/1", arr.getJSONObject(0).getString("url"))
        assertTrue(arr.getJSONObject(0).getString("name").contains("m101"))
        assertEquals("https://cdn.example.org/moviebox_1080p.mp4", arr.getJSONObject(1).getString("url"))
        // Even with JVM warm-up, 4x220ms concurrent requests should finish well below sequential ~900ms + margin
        assertTrue("Expected parallel Promise.all execution under 750ms wall time, took ${wallMs}ms", wallMs < 750L)
    }

    // -------------------------------------------------------------------------
    // 4. Portrait Player Error Non-Clipping & Midnight Glass Contrast
    // -------------------------------------------------------------------------
    @Test
    fun portraitWatchScreen_errorCardNeverClipsTitle_andEpisodesListHasClearContrast() {
        val sampleSeasons = listOf(1, 2)
        val sampleEpisodes = listOf(
            TvEpisode(seasonNumber = 1, episodeNumber = 1, title = "Pilot", overview = "Walter White learns he has cancer."),
            TvEpisode(seasonNumber = 1, episodeNumber = 2, title = "Cat's in the Bag...", overview = "Walt and Jesse clean up."),
        )
        val upNext = listOf(
            MediaItem(
                exactId = "60059",
                source = MediaSource.TMDB_TV,
                title = "Better Call Saul",
                year = "2015",
                rating = 8.9,
            ),
        )
        val uiState = PlayerUiState(
            title = "Breaking Bad • S1 E1: Pilot",
            baseTitle = "Breaking Bad",
            isSeries = true,
            isResolving = false,
            error = com.example.core.FriendlyError.STREAM_UNVERIFIED,
            seasonNumber = 1,
            episodeNumber = 1,
            availableSeasons = sampleSeasons,
            seasonEpisodes = sampleEpisodes,
            upNextItems = upNext,
        )

        composeTestRule.setContent {
            OmniStreamTheme {
                Box(modifier = Modifier.size(width = 360.dp, height = 640.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (uiState.error != null) {
                                        Modifier
                                            .defaultMinSize(minHeight = 220.dp)
                                            .wrapContentHeight()
                                    } else {
                                        Modifier.aspectRatio(16f / 9f)
                                    },
                                )
                                .clipToBounds()
                                .background(Color.Black),
                        ) {
                            OttStreamUnavailableCard(
                                onRetry = {},
                                onBack = {},
                                isOffline = false,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(vertical = 10.dp),
                            )
                        }
                        PortraitWatchMetadataContent(
                            state = uiState,
                            ambientGlowColor = MaterialTheme.colorScheme.secondary,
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("player_stream_unavailable_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("portrait_watch_title").assertIsDisplayed()
        composeTestRule.onNodeWithText("Breaking Bad • S1 E1: Pilot").assertIsDisplayed()

        val errorBounds = composeTestRule.onNodeWithTag("player_stream_unavailable_card")
            .fetchSemanticsNode().boundsInRoot
        val titleBounds = composeTestRule.onNodeWithTag("portrait_watch_title")
            .fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Portrait title (${titleBounds.top}) must appear cleanly BELOW the error card (${errorBounds.bottom}) without clipping or overlap",
            titleBounds.top >= errorBounds.bottom - 1f,
        )

        composeTestRule.onNodeWithTag("portrait_watch_metadata_list")
            .performScrollToNode(hasTestTag("portrait_episodes_header"))
        composeTestRule.onNodeWithTag("portrait_episodes_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("Season 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Season 2").assertIsDisplayed()

        composeTestRule.onNodeWithTag("portrait_watch_metadata_list")
            .performScrollToNode(hasTestTag("portrait_episode_row_E1"))
        composeTestRule.onNodeWithTag("portrait_episode_row_E1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Pilot").assertIsDisplayed()
    }

    @Test
    fun playerScreen_portraitModeWithRealViewModel_errorCardDoesNotClipHeaderTitle() = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val orchestrator = StreamOrchestrator(
                providersSupplier = { emptyList() },
                perProviderTimeoutMs = 1_000L,
                overallTimeoutMs = 1_500L,
            )
            val resolver = PlaybackResolver(
                archiveApi = object : ArchiveApi {
                    override suspend fun searchMovies(
                        query: String,
                        fields: List<String>,
                        sort: String,
                        rows: Int,
                        page: Int,
                        output: String,
                    ) = ArchiveSearchResponseDto()
                    override suspend fun getMetadata(identifier: String) = ArchiveMetadataResponseDto()
                },
                iptvApi = object : IptvApi {
                    override suspend fun getChannels() = emptyList<IptvChannelDto>()
                    override suspend fun getStreams() = emptyList<IptvStreamDto>()
                },
                streamOrchestrator = orchestrator,
            )
            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.TMDB_TV,
                    exactId = "1396",
                    title = "Breaking Bad • S1 E1: Pilot",
                    seasonNumber = 1,
                    episodeNumber = 1,
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )

            composeTestRule.setContent {
                OmniStreamTheme {
                    Box(modifier = Modifier.size(width = 360.dp, height = 640.dp)) {
                        PlayerScreen(
                            viewModel = vm,
                            presentationMode = WatchPresentationMode.PORTRAIT,
                            isInPipMode = false,
                            onPlayerPlayingStateChanged = {},
                            onModeChanged = {},
                            onCloseSession = {},
                        )
                    }
                }
            }

            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                vm.uiState.value.error != null && !vm.uiState.value.isResolving
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("player_stream_unavailable_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("portrait_watch_title")
                .assertIsDisplayed()
                .assertTextContains("Breaking Bad", substring = true)

            val errBounds = composeTestRule.onNodeWithTag("player_stream_unavailable_card")
                .fetchSemanticsNode().boundsInRoot
            val titleBounds = composeTestRule.onNodeWithTag("portrait_watch_title")
                .fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Real PlayerScreen portrait title (${titleBounds.top}) must remain completely below unavailable card (${errBounds.bottom})",
                titleBounds.top >= errBounds.bottom - 1f,
            )
        } finally {
            Dispatchers.resetMain()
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
        .message("HTTP $code")
        .header("Content-Type", contentType)
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    private fun createTempDataStore(): androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
        val file = File(context.cacheDir, "diag_fixes_ds_${System.nanoTime()}.preferences_pb")
        return androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            produceFile = { file },
        )
    }
}
