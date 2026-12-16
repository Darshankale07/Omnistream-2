package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.data.local.OmniDatabase
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderHealthCategory
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.ProviderHealthItemStatus
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.jsplugin.JsPluginEngine
import com.example.data.remote.provider.jsplugin.JsPluginRepoEndpoint
import com.example.data.remote.provider.jsplugin.JsPluginRepository
import com.example.data.remote.provider.jsplugin.NuvioManifestParser
import com.example.data.remote.provider.jsplugin.QuickJsPluginExecutor
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JsPluginEngineAndOrchestratorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun createTempDir(prefix: String): File =
        File(context.cacheDir, "${prefix}_${UUID.randomUUID()}").apply { mkdirs() }

    private fun createTempDataStore() = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        produceFile = { File(context.cacheDir, "js_plugin_cfg_${UUID.randomUUID()}.preferences_pb") },
    )

    private fun buildResponse(
        request: Request,
        code: Int,
        contentType: String,
        body: String,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "ERR")
        .header("Content-Type", contentType)
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    private fun buildBinaryResponse(
        request: Request,
        code: Int,
        contentType: String,
        bytes: ByteArray,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "ERR")
        .header("Content-Type", contentType)
        .header("Content-Length", bytes.size.toString())
        .body(bytes.toResponseBody(contentType.toMediaType()))
        .build()

    // -------------------------------------------------------------------------
    // 1. Nuvio Manifest Parsing (SA7ANI/cb-providers & D3adlyRocket/Hindi-Nuvio)
    // -------------------------------------------------------------------------
    @Test
    fun nuvioManifestParser_parsesCbProvidersAndHindiNuvio_resolvesRelativePaths_andBlocksPenguAndNoTorrent() {
        val cbManifestJson = """
            {
              "name": "CB Providers",
              "version": "2.1.0",
              "scrapers": [
                {
                  "id": "hdhub4u",
                  "name": "HDHub4u Hindi",
                  "description": "Hindi & Dual Audio movies and series",
                  "version": "1.3.0",
                  "filename": "providers/hdhub4u.js",
                  "supportedTypes": ["movie", "tv"],
                  "contentLanguage": ["hi", "en"],
                  "formats": ["mp4", "mkv", "m3u8"],
                  "enabled": true
                },
                {
                  "id": "penguplay",
                  "name": "PenguPlay Blocked",
                  "filename": "providers/penguplay.js",
                  "supportedTypes": ["movie"],
                  "enabled": true
                },
                {
                  "id": "notorrent_scraper",
                  "name": "NoTorrent",
                  "filename": "https://pengu.uk/notorrent.js",
                  "supportedTypes": ["movie"],
                  "enabled": true
                }
              ]
            }
        """.trimIndent()

        val cbManifest = NuvioManifestParser.parseRepositoryManifest(
            repoId = "cb_providers",
            manifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json",
            rawJson = cbManifestJson,
        )

        assertEquals("CB Providers", cbManifest.name)
        assertEquals(1, cbManifest.plugins.size)
        val hdhub = cbManifest.plugins.first()
        assertEquals("hdhub4u", hdhub.id)
        assertEquals(
            "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/providers/hdhub4u.js",
            hdhub.scriptUrl,
        )
        assertTrue(hdhub.supportsMediaSource(MediaSource.CINEMETA_MOVIE))
        assertTrue(hdhub.supportsMediaSource(MediaSource.CINEMETA_SERIES))
        assertTrue(hdhub.isHindiOrAnimePriority())

        val hindiNuvioJson = """
            {
              "name": "Hindi-Nuvio",
              "version": "1.0.4",
              "scrapers": [
                {
                  "id": "animesalt",
                  "name": "AnimeSalt Hindi",
                  "description": "Hindi Dub & Sub Anime",
                  "filename": "providers/animesalt.js",
                  "supportedTypes": ["anime", "tv"],
                  "contentLanguage": ["hi", "ja", "en"],
                  "enabled": true
                },
                {
                  "id": "generic_en",
                  "name": "Generic English",
                  "filename": "providers/generic.js",
                  "supportedTypes": ["movie"],
                  "contentLanguage": ["en"],
                  "enabled": true
                }
              ]
            }
        """.trimIndent()

        val hindiManifest = NuvioManifestParser.parseRepositoryManifest(
            repoId = "hindi_nuvio",
            manifestUrl = "https://raw.githubusercontent.com/D3adlyRocket/Hindi-Nuvio/refs/heads/main/manifest.json",
            rawJson = hindiNuvioJson,
        )
        assertEquals(2, hindiManifest.plugins.size)
        val animeSalt = hindiManifest.plugins.first { it.id == "animesalt" }
        val generic = hindiManifest.plugins.first { it.id == "generic_en" }
        assertEquals(
            "https://raw.githubusercontent.com/D3adlyRocket/Hindi-Nuvio/refs/heads/main/providers/animesalt.js",
            animeSalt.scriptUrl,
        )
        assertTrue(animeSalt.isAnimeFocusedPlugin())
        assertTrue(animeSalt.supportsMediaSource(MediaSource.ANIME))
        assertTrue(
            "AnimeSalt should rank ahead of generic English plugins",
            animeSalt.priorityRank() < generic.priorityRank(),
        )
    }

    // -------------------------------------------------------------------------
    // 2. JsPluginRepository Disk Caching (12h TTL), Toggle & Offline Fallback
    // -------------------------------------------------------------------------
    @Test
    fun jsPluginRepository_cachesManifestsAndScriptsFor12Hours_honorsDisabledToggle_andFallsBackOffline() = runBlocking {
        var nowMs = 1_000_000_000L
        var manifestFetches = 0
        var scriptFetches = 0
        var offline = false
        val disabledSet = mutableSetOf<String>()

        val manifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json"
        val scriptUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/providers/hdhub4u.js"

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (offline) {
                    return@addInterceptor buildResponse(chain.request(), 503, "text/plain", "offline")
                }
                when (url) {
                    manifestUrl -> {
                        manifestFetches++
                        buildResponse(
                            chain.request(),
                            200,
                            "application/json",
                            """
                                {
                                  "name": "CB Providers",
                                  "scrapers": [
                                    {
                                      "id": "hdhub4u",
                                      "name": "HDHub4u",
                                      "filename": "providers/hdhub4u.js",
                                      "supportedTypes": ["movie", "tv"],
                                      "enabled": true
                                    }
                                  ]
                                }
                            """.trimIndent(),
                        )
                    }
                    scriptUrl -> {
                        scriptFetches++
                        buildResponse(
                            chain.request(),
                            200,
                            "application/javascript",
                            "async function getStreams() { return []; } module.exports = { getStreams };",
                        )
                    }
                    else -> buildResponse(chain.request(), 404, "text/plain", "not found")
                }
            }
            .build()

        val cacheDir = createTempDir("js_plugin_repo_test")
        val repo = JsPluginRepository(
            cacheRootDir = cacheDir,
            baseHttpClient = client,
            repoEndpointsProvider = {
                listOf(JsPluginRepoEndpoint(id = "cb_providers", manifestUrl = manifestUrl, priority = 1))
            },
            disabledPluginIdsProvider = { disabledSet.toSet() },
            cacheTtlMs = JsPluginRepository.DEFAULT_CACHE_TTL_MS,
            clock = { nowMs },
        )

        val catalog1 = repo.loadCatalog(forceRefresh = false)
        assertEquals(1, manifestFetches)
        assertEquals(1, catalog1.plugins.size)
        assertTrue(catalog1.plugins.first().isActive)

        val script1 = repo.loadScriptSource(catalog1.plugins.first().descriptor)
        assertNotNull(script1)
        assertEquals(1, scriptFetches)

        // Within 12h TTL: memory cache serves without extra network calls
        nowMs += 6L * 60L * 60L * 1000L
        val catalog2 = repo.loadCatalog(forceRefresh = false)
        val script2 = repo.loadScriptSource(catalog2.plugins.first().descriptor)
        assertEquals(1, manifestFetches)
        assertEquals(1, scriptFetches)
        assertEquals(script1, script2)

        // User disables plugin via Settings switch
        disabledSet += catalog2.plugins.first().descriptor.qualifiedId
        assertTrue(repo.getActivePlugins().isEmpty())
        disabledSet.clear()
        assertEquals(1, repo.getActivePlugins().size)

        // Past 12h TTL while offline: serves stale cached manifest & script gracefully
        nowMs += 8L * 60L * 60L * 1000L
        offline = true
        val catalogOffline = repo.loadCatalog(forceRefresh = true)
        assertEquals(1, catalogOffline.plugins.size)
        val scriptOffline = repo.loadScriptSource(catalogOffline.plugins.first().descriptor, forceRefresh = true)
        assertEquals(script1, scriptOffline)
    }

    // -------------------------------------------------------------------------
    // 3. Real QuickJS Sandbox Execution (fetch, axios, cheerio, CryptoJS, atob/btoa, headers)
    // -------------------------------------------------------------------------
    @Test
    fun quickJsPluginExecutor_runsNuvioPluginWithFetchCheerioCryptoJsAndPreservesHeaders() = runBlocking {
        val manifestUrl = "https://raw.githubusercontent.com/D3adlyRocket/Hindi-Nuvio/refs/heads/main/manifest.json"
        val scriptUrl = "https://raw.githubusercontent.com/D3adlyRocket/Hindi-Nuvio/refs/heads/main/providers/jawan_hindi.js"
        val searchUrl = "https://mock-hindi-provider.example/search?tmdb=872906&type=movie"
        val apiUrl = "https://mock-hindi-provider.example/api/link"

        val pluginJs = """
            const cheerio = require('cheerio-without-node-native');
            const axios = require('axios');
            const CryptoJS = require('crypto-js');

            async function getStreams(tmdbId, mediaType, season, episode) {
              const params = new URLSearchParams({ tmdb: String(tmdbId), type: mediaType });
              const pageRes = await fetch('https://mock-hindi-provider.example/search?' + params.toString(), {
                headers: { 'Referer': 'https://mock-hindi-provider.example/' }
              });
              const html = await pageRes.text();
              const $ = cheerio.load(html);
              const encodedToken = $('.stream-item').first().attr('data-token');
              const decodedPath = atob(encodedToken);

              const cipher = CryptoJS.AES.encrypt('verified-ok', 'secret-key').toString();
              const roundTrip = CryptoJS.AES.decrypt(cipher, 'secret-key').toString(CryptoJS.enc.Utf8);
              const hash = CryptoJS.MD5(roundTrip).toString();

              const apiRes = await axios.get('https://mock-hindi-provider.example/api/link', {
                headers: { 'X-Check': hash }
              });

              return [
                {
                  name: 'Hindi-Nuvio • HDHub4u',
                  title: 'Jawan (2023) Hindi Dual Audio 1080p WEB-DL',
                  url: apiRes.data.base + decodedPath,
                  quality: '1080p',
                  headers: {
                    'Referer': 'https://mock-hindi-provider.example/watch/',
                    'Origin': 'https://mock-hindi-provider.example',
                    'User-Agent': 'OmniStream-Plugin-UA/1.0',
                    'Cookie': 'session=abc123'
                  },
                  subtitles: [
                    { url: 'https://cdn.mock-hindi.example/subs/en.vtt', lang: 'en', label: 'English' }
                  ]
                },
                {
                  name: 'PenguPlay',
                  title: 'NoTorrent Blocked',
                  url: 'https://pengu.uk/bad.mp4',
                  quality: '1080p'
                }
              ];
            }

            module.exports = { getStreams };
        """.trimIndent()

        // Base64 of "/streams/jawan_hindi_1080p.m3u8"
        val b64Path = "L3N0cmVhbXMvamF3YW5faGluZGlfMTA4MHAubTN1OA=="

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when (url) {
                    manifestUrl -> buildResponse(
                        chain.request(),
                        200,
                        "application/json",
                        """
                            {
                              "name": "Hindi-Nuvio",
                              "scrapers": [
                                {
                                  "id": "jawan_hindi",
                                  "name": "HDHub4u Hindi",
                                  "filename": "providers/jawan_hindi.js",
                                  "supportedTypes": ["movie", "tv"],
                                  "contentLanguage": ["hi", "en"],
                                  "enabled": true
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                    scriptUrl -> buildResponse(chain.request(), 200, "application/javascript", pluginJs)
                    searchUrl -> buildResponse(
                        chain.request(),
                        200,
                        "text/html",
                        """<html><body><div class="stream-item" data-token="$b64Path">Jawan</div></body></html>""",
                    )
                    apiUrl -> buildResponse(
                        chain.request(),
                        200,
                        "application/json",
                        """{"base":"https://cdn.mock-hindi.example"}""",
                    )
                    else -> buildResponse(chain.request(), 404, "text/plain", "Not found: $url")
                }
            }
            .build()

        val repo = JsPluginRepository(
            cacheRootDir = createTempDir("quickjs_exec_test"),
            baseHttpClient = mockClient,
            repoEndpointsProvider = {
                listOf(JsPluginRepoEndpoint(id = "hindi_nuvio", manifestUrl = manifestUrl, priority = 1))
            },
        )
        val engine = JsPluginEngine(
            repository = repo,
            scriptExecutor = QuickJsPluginExecutor(mockClient),
        )

        val activePlugins = repo.getActivePlugins(forceRefresh = false)
        assertEquals("Expected 1 active plugin", 1, activePlugins.size)
        val execCheck = engine.executeSinglePlugin(
            plugin = activePlugins.first(),
            tmdbId = "872906",
            mediaType = "movie",
            season = null,
            episode = null,
        )
        assertEquals("QuickJS plugin error: ${execCheck.errorMessage}", null, execCheck.errorMessage)

        val candidates = engine.resolveStreams(
            StreamQuery(
                exactId = "872906",
                source = MediaSource.TMDB_MOVIE,
                title = "Jawan",
                imdbId = "tt15354916",
                tmdbId = "872906",
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )

        assertEquals("Blocked PenguPlay entry should be filtered out, leaving 1 verified candidate", 1, candidates.size)
        val candidate = candidates.first()
        assertEquals("https://cdn.mock-hindi.example/streams/jawan_hindi_1080p.m3u8", candidate.url)
        assertEquals("1080p", candidate.quality)
        assertTrue("Hindi audio language should be detected", candidate.hasHindiAudio)
        assertEquals("https://mock-hindi-provider.example/watch/", candidate.headers["Referer"])
        assertEquals("https://mock-hindi-provider.example", candidate.headers["Origin"])
        assertEquals("OmniStream-Plugin-UA/1.0", candidate.headers["User-Agent"])
        assertEquals("session=abc123", candidate.headers["Cookie"])
        assertEquals(1, candidate.subtitles.size)
        assertEquals("https://cdn.mock-hindi.example/subs/en.vtt", candidate.subtitles.first().url)
    }

    // -------------------------------------------------------------------------
    // 4. Relaxed StreamProbeVerifier (MKV, Google CDN octet-stream, HEAD 403/405 -> Range GET)
    // -------------------------------------------------------------------------
    @Test
    fun streamProbeVerifier_acceptsMkvAndGoogleCdnWithRangeGetFallback_andRejectsHtmlAndBlockedHosts() = runBlocking {
        // EBML header bytes for Matroska (.mkv): 0x1A 0x45 0xDF 0xA3
        val ebmlHeaderBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00, 0x00, 0x00)
        // Generic non-HTML binary payload from Google CDN video-downloads.googleusercontent.com
        val googleCdnBinaryBytes = byteArrayOf(0x00, 0x00, 0x00, 0x20, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)

        val probeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("cdn.mkv-host.example/movie.mkv") -> {
                        if (req.method == "HEAD") {
                            buildResponse(req, 405, "text/plain", "Method Not Allowed")
                        } else {
                            assertEquals("bytes=0-1023", req.header("Range"))
                            buildBinaryResponse(req, 206, "application/octet-stream", ebmlHeaderBytes)
                        }
                    }
                    url.contains("video-downloads.googleusercontent.com/token123") -> {
                        if (req.method == "HEAD") {
                            buildResponse(req, 403, "text/plain", "HEAD Forbidden")
                        } else {
                            assertEquals("bytes=0-1023", req.header("Range"))
                            buildBinaryResponse(req, 206, "application/octet-stream", googleCdnBinaryBytes)
                        }
                    }
                    url.contains("broken.example/error.mp4") -> {
                        buildResponse(req, 200, "text/html", "<!DOCTYPE html><html><body>404 Error</body></html>")
                    }
                    else -> buildResponse(req, 404, "text/plain", "Not Found")
                }
            }
            .build()

        val verifier = HttpStreamProbeVerifier(probeClient)

        val mkvResult = verifier.verify(
            streamUrl = "https://cdn.mkv-host.example/movie.mkv",
            headers = mapOf("Referer" to "https://mkv-host.example/"),
        )
        assertTrue("MKV behind HEAD 405 should verify via Range GET", mkvResult is StreamProbeResult.Verified)
        assertEquals("video/x-matroska", (mkvResult as StreamProbeResult.Verified).detectedMimeType)

        val gcdnResult = verifier.verify(
            streamUrl = "https://video-downloads.googleusercontent.com/token123",
            headers = mapOf("User-Agent" to "OmniStream/1.0"),
        )
        assertTrue("Google CDN octet-stream behind HEAD 403 should verify via Range GET", gcdnResult is StreamProbeResult.Verified)

        val htmlResult = verifier.verify(streamUrl = "https://broken.example/error.mp4")
        assertTrue("HTML error page disguised as .mp4 must be rejected", htmlResult is StreamProbeResult.Rejected)

        val blockedResult = verifier.verify(streamUrl = "https://pengu.uk/fake.mp4")
        assertTrue("Blocked pengu.uk host must be rejected", blockedResult is StreamProbeResult.Rejected)
    }

    // -------------------------------------------------------------------------
    // 5. StreamOrchestrator Integration: Concurrent JS Plugins + Headers + Zero-Fake-URL Failure
    // -------------------------------------------------------------------------
    @Test
    fun streamOrchestrator_mergesJsPluginStreamsWithHeaders_andReturnsCleanFailureWhenNoStreamsFound() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val manifestUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json"
        val scriptUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/providers/matrix.js"
        val pluginJs = """
            async function getStreams(tmdbId, mediaType) {
              if (tmdbId === '603') {
                return [{
                  name: 'CB Providers • HDHub4u',
                  title: 'The Matrix (1999) Hindi + English 1080p',
                  url: 'https://cdn.cb-test.example/matrix_1080p.m3u8',
                  quality: '1080p',
                  headers: {
                    'Referer': 'https://cb-test.example/ref',
                    'Origin': 'https://cb-test.example',
                    'Cookie': 'cf_clearance=xyz'
                  }
                }];
              }
              return [];
            }
            module.exports = { getStreams };
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                when (chain.request().url.toString()) {
                    manifestUrl -> buildResponse(
                        chain.request(),
                        200,
                        "application/json",
                        """{"name":"CB Providers","scrapers":[{"id":"matrix_test","name":"HDHub4u","filename":"providers/matrix.js","supportedTypes":["movie"],"contentLanguage":["hi","en"],"enabled":true}]}""",
                    )
                    scriptUrl -> buildResponse(chain.request(), 200, "application/javascript", pluginJs)
                    else -> buildResponse(chain.request(), 404, "text/plain", "not found")
                }
            }
            .build()

        val repo = JsPluginRepository(
            cacheRootDir = createTempDir("orch_js_plugin_test"),
            baseHttpClient = mockClient,
            repoEndpointsProvider = {
                listOf(JsPluginRepoEndpoint(id = "cb_providers", manifestUrl = manifestUrl, priority = 1))
            },
        )
        val jsEngine = JsPluginEngine(
            repository = repo,
            scriptExecutor = QuickJsPluginExecutor(mockClient),
            tmdbIdLookup = { exactId, _ -> if (exactId == "tt0133093") "603" else null },
        )

        val emptyAddonProvider = object : MediaStreamProvider {
            override val providerId: String = "webstreamr_mbg"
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
            providersSupplier = { listOf(jsEngine.asMediaStreamProvider(), emptyAddonProvider) },
            streamCacheDao = db.mediaStreamCacheDao(),
            moshi = moshi,
        )

        // 1. Released movie resolves cleanly through JS plugin with full headers preserved
        val success = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt0133093",
            preferredAudioLanguage = AudioLanguagePreference.HINDI,
        )
        assertTrue("JS plugin should resolve The Matrix", success is PlaybackResolutionResult.Success)
        val playback: ResolvedPlayback = (success as PlaybackResolutionResult.Success).playback
        assertEquals("https://cdn.cb-test.example/matrix_1080p.m3u8", playback.streamUrl)
        val headers = playback.effectiveHeadersMap()
        assertEquals("https://cb-test.example/ref", headers["Referer"])
        assertEquals("https://cb-test.example", headers["Origin"])
        assertEquals("cf_clearance=xyz", headers["Cookie"])

        // 2. Unknown title returns clean NO_PLAYABLE_STREAM failure (never fabricates a fake URL)
        val failure = orchestrator.resolveStream(
            source = MediaSource.TMDB_MOVIE,
            exactId = "99999999",
            preferredAudioLanguage = AudioLanguagePreference.HINDI,
        )
        assertTrue("Zero streams must produce clean Failure", failure is PlaybackResolutionResult.Failure)
        assertEquals(PlaybackErrorReason.NO_PLAYABLE_STREAM, (failure as PlaybackResolutionResult.Failure).reason)

        db.close()
    }

    // -------------------------------------------------------------------------
    // 6. Provider Health Diagnostics: JS Plugin Repos + Released Test Stream Queries
    // -------------------------------------------------------------------------
    @Test
    fun providerHealthDiagnostics_verifiesDefaultTestTitlesAndJsPluginRepoHealth() = runBlocking {
        // Verify the 3 released test queries (The Matrix, Jawan, One Piece S1E1)
        val queries = ProviderHealthDiagnosticsService.DEFAULT_STREAM_TEST_QUERIES
        assertEquals(3, queries.size)
        assertTrue(queries.any { it.tmdbId == "603" && it.imdbId == "tt0133093" })
        assertTrue(queries.any { it.tmdbId == "872906" && it.imdbId == "tt15354916" })
        assertTrue(queries.any { it.tmdbId == "37854" && it.imdbId == "tt0388629" && it.seasonNumber == 1 && it.episodeNumber == 1 })

        val assetJson = context.assets.open("providers.json").bufferedReader().use { it.readText() }
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("raw.githubusercontent.com/SA7ANI/cb-providers") -> buildResponse(
                        chain.request(),
                        200,
                        "application/json",
                        """{"name":"CB Providers","scrapers":[{"id":"hdhub4u","name":"HDHub4u","filename":"providers/hdhub4u.js","enabled":true}]}""",
                    )
                    url.contains("cdn.jsdelivr.net/gh/SA7ANI/cb-providers") -> buildResponse(
                        chain.request(),
                        200,
                        "application/json",
                        """{"name":"CB Providers","scrapers":[{"id":"hdhub4u","name":"HDHub4u","filename":"providers/hdhub4u.js","enabled":true}]}""",
                    )
                    url.contains("manifest.json") -> buildResponse(
                        chain.request(),
                        200,
                        "application/json",
                        """{"id":"test.addon","name":"Test Addon","version":"1.0.0"}""",
                    )
                    url.contains("dns-query") -> buildResponse(chain.request(), 200, "application/json", """{"Status":0}""")
                    url.contains("graphql.anilist.co") -> buildResponse(chain.request(), 200, "application/json", """{"data":{}}""")
                    url.contains("anime-list-full.json") -> buildResponse(chain.request(), 200, "application/json", "[]")
                    else -> buildResponse(chain.request(), 200, "text/html", "<html>OK</html>")
                }
            }
            .build()

        val configRepo = RemoteProviderConfigRepository(
            dataStore = createTempDataStore(),
            httpClient = mockClient,
            moshi = moshi,
            bundledAssetJsonLoader = { assetJson },
        )
        val diagnostics = ProviderHealthDiagnosticsService(
            remoteProviderConfigRepository = configRepo,
            baseHttpClient = mockClient,
            activeDohPresetProvider = { "cloudflare" },
        )

        val report = diagnostics.runDiagnostics(forceRefreshConfig = false)
        val pluginRepoItems = report.items.filter { it.category == ProviderHealthCategory.JS_PLUGIN_REPO }
        assertEquals(1, pluginRepoItems.size)
        assertTrue(pluginRepoItems.all { it.status == ProviderHealthItemStatus.HEALTHY || it.status == ProviderHealthItemStatus.DEGRADED })
        assertTrue(pluginRepoItems.any { it.id == "cb_providers" && it.detail.contains("1 JS plugin") })
    }

    @Test
    fun jsPluginRepository_fallsBackToJsDelivr_andJsPluginEngine_capsTo5TopPriorityPlugins() = runBlocking {
        val primaryUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json"
        val jsDelivrUrl = "https://cdn.jsdelivr.net/gh/SA7ANI/cb-providers@main/manifest.json"
        val executedIds = java.util.Collections.synchronizedList(mutableListOf<String>())

        val scrapersJson = (1..8).joinToString(",") { idx ->
            val id = when (idx) {
                1 -> "hdhub4u"
                2 -> "vegamovies"
                3 -> "netmirror"
                4 -> "4khdhub"
                5 -> "moviebox"
                else -> "extra_plugin_$idx"
            }
            """{"id":"$id","name":"Plugin $idx","filename":"providers/$id.js","supportedTypes":["movie"],"contentLanguage":["hi","en"],"enabled":true}"""
        }
        val manifestBody = """{"name":"CB Providers","scrapers":[$scrapersJson]}"""

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url == primaryUrl -> buildResponse(chain.request(), 503, "text/plain", "Primary raw GitHub unreachable")
                    url == jsDelivrUrl -> buildResponse(chain.request(), 200, "application/json", manifestBody)
                    url.endsWith(".js") -> {
                        val id = url.substringAfterLast("/").removeSuffix(".js")
                        executedIds += id
                        buildResponse(
                            chain.request(),
                            200,
                            "application/javascript",
                            "async function getStreams() { return [{ name: '$id', title: '$id 1080p', url: 'https://cdn.example.org/$id.m3u8', quality: '1080p' }]; } module.exports = { getStreams };",
                        )
                    }
                    else -> buildResponse(chain.request(), 404, "text/plain", "Not found")
                }
            }
            .build()

        val repo = JsPluginRepository(
            cacheRootDir = createTempDir("cb_fallback_cap_test"),
            baseHttpClient = client,
            repoEndpointsProvider = {
                listOf(
                    JsPluginRepoEndpoint(
                        id = "cb_providers",
                        manifestUrl = primaryUrl,
                        fallbackUrl = jsDelivrUrl,
                        priority = 1,
                    ),
                )
            },
        )
        val snapshot = repo.loadCatalog(forceRefresh = true)
        assertEquals(8, snapshot.plugins.size)

        val engine = JsPluginEngine(
            repository = repo,
            scriptExecutor = QuickJsPluginExecutor(client),
        )
        val streams = engine.resolveStreams(
            StreamQuery(
                exactId = "tt0133093",
                source = MediaSource.CINEMETA_MOVIE,
                title = "The Matrix",
                tmdbId = "603",
                imdbId = "tt0133093",
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )
        assertEquals(5, executedIds.size)
        assertTrue(streams.isNotEmpty() && streams.size <= 5)
        assertTrue(executedIds.containsAll(listOf("hdhub4u", "vegamovies", "netmirror", "4khdhub", "moviebox")))
        assertTrue(executedIds.none { it.startsWith("extra_plugin_") })
    }
}
