package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.core.SecureSettingsStore
import com.example.core.UrlSecurity
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.remote.provider.StreamOrchestrator
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.player.PlaybackMediaRouter
import com.example.ui.player.PlayerViewModel
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LiveProvidersAndTrailerEmbedTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun buildConfigUrls_pointToLiveProvidersJsonAndRenderAnivexa_withZeroDeadPlaceholders() {
        assertEquals(
            "https://raw.githubusercontent.com/Darshankale07/omnistream-config/main/providers.json",
            BuildConfig.PROVIDERS_CONFIG_URL,
        )
        assertEquals(
            "https://raw.githubusercontent.com/Darshankale07/omnistream-config/main/providers.json",
            BuildConfig.ANIME_CONFIG_URL,
        )
        assertEquals(
            "https://anivexa-api-wd1r.onrender.com",
            BuildConfig.ANIVEXA_DEFAULT_URL,
        )
        assertEquals("", BuildConfig.MIRURO_DEFAULT_URL)
        assertEquals("", BuildConfig.TMDB_PROXY_DEFAULT_URL)

        val allConfigValues = listOf(
            BuildConfig.PROVIDERS_CONFIG_URL,
            BuildConfig.ANIME_CONFIG_URL,
            BuildConfig.ANIVEXA_DEFAULT_URL,
            BuildConfig.MIRURO_DEFAULT_URL,
            BuildConfig.TMDB_PROXY_DEFAULT_URL,
        ).joinToString(" ")

        assertFalse(allConfigValues.contains("omnistream-config.pages.dev"))
        assertFalse(allConfigValues.contains("anivexa-api.vercel.app"))
        assertFalse(allConfigValues.contains("miruro-api.vercel.app"))
        assertFalse(allConfigValues.contains("tmdb-proxy.omnistream.pages.dev"))
    }

    @Test
    fun remoteProviderConfig_parsesStringAndObjectStremioAddons_cachesSixHours_andProvidesCompiledDefaults() =
        runBlocking {
            val fetchCount = AtomicInteger(0)
            var nowMs = 1_000_000L

            // 1. Offline / first-launch failure falls back cleanly with blocked pengu/notorrent2 excluded
            val failingClient = fakeJsonClient { _ ->
                fetchCount.incrementAndGet()
                503 to "{}"
            }
            val fallbackStore = PreferenceDataStoreFactory.create {
                File(tempFolder.newFolder(), "fallback_prefs.preferences_pb")
            }
            val fallbackRepo = RemoteProviderConfigRepository(
                dataStore = fallbackStore,
                httpClient = failingClient,
                moshi = moshi,
                clock = { nowMs },
            )
            val fallbackResolved = fallbackRepo.refreshIfStale()
            assertEquals(ProviderConfigSource.COMPILED_DEFAULT, fallbackResolved.source)
            assertEquals("https://anivexa-api-wd1r.onrender.com", fallbackResolved.primaryBaseUrl)
            assertEquals("", fallbackResolved.fallbackBaseUrl)
            assertTrue(fallbackResolved.stremioAddons.none { it.baseUrl.contains("pengu.uk") || it.baseUrl.contains("notorrent2") })

            // 2. Live providers.json filters out pengu.uk, notorrent2, and insecure http:// while retaining healthy HTTPS mirrors
            val liveFetches = AtomicInteger(0)
            val liveClient = fakeJsonClient { url ->
                liveFetches.incrementAndGet()
                assertEquals(BuildConfig.PROVIDERS_CONFIG_URL, url)
                200 to """
                    {
                      "primary": { "type": "anivexa", "baseUrl": "https://anivexa-api-wd1r.onrender.com" },
                      "stremioAddons": [
                        "https://pengu.uk/manifest.json",
                        "https://addon.notorrent2.workers.dev/manifest.json",
                        "http://insecure.example.org/manifest.json",
                        "https://mirror-a.example.org/manifest.json",
                        { "id": "stremio_extra", "manifestUrl": "https://extra-mirror.example.org/manifest.json" }
                      ]
                    }
                """.trimIndent()
            }
            val liveStore = PreferenceDataStoreFactory.create {
                File(tempFolder.newFolder(), "live_prefs.preferences_pb")
            }
            val liveRepo = RemoteProviderConfigRepository(
                dataStore = liveStore,
                httpClient = liveClient,
                moshi = moshi,
                clock = { nowMs },
            )

            val first = liveRepo.refreshIfStale()
            assertEquals(1, liveFetches.get())
            assertEquals(ProviderConfigSource.REMOTE_CONFIG, first.source)
            assertEquals(
                listOf(
                    "https://mirror-a.example.org/manifest.json",
                    "https://extra-mirror.example.org/manifest.json",
                ),
                first.stremioAddons.map { it.baseUrl },
            )
            assertTrue(first.movieTvProviders.map { it.baseUrl }.contains("https://mirror-a.example.org/manifest.json"))
            assertTrue(first.movieTvProviders.map { it.baseUrl }.contains("https://extra-mirror.example.org/manifest.json"))

            // Cached within 6 hours -> no second network call
            nowMs += 3L * 60L * 60L * 1000L
            val cached = liveRepo.refreshIfStale()
            assertEquals(1, liveFetches.get())
            assertEquals(2, cached.stremioAddons.size)

            // Past 6 hours -> refetches cleanly
            nowMs += 4L * 60L * 60L * 1000L
            liveRepo.refreshIfStale()
            assertEquals(2, liveFetches.get())
        }

    @Test
    fun stremioAddonProvider_resolvesImdbMovieAndSeries_ranks4KAbove1080pAnd720p_skipsTorrents_andForwardsProxyHeaders() =
        runBlocking {
            val capturedUrls = mutableListOf<String>()
            val addonClient = fakeJsonClient { url ->
                capturedUrls += url
                200 to """
                    {
                      "streams": [
                        {
                          "name": "TorrentOnly 4K",
                          "title": "Magnet/InfoHash entry without HTTPS url",
                          "infoHash": "0123456789abcdef0123456789abcdef01234567"
                        },
                        {
                          "name": "Mirror 720p",
                          "title": "Mirror 720p MP4",
                          "url": "https://cdn.example.org/movie/720p.mp4"
                        },
                        {
                          "name": "Mirror 480p",
                          "title": "Mirror 480p MP4",
                          "url": "https://cdn.example.org/movie/480p.mp4"
                        },
                        {
                          "name": "Mirror 1080p",
                          "title": "Mirror 1080p HLS",
                          "url": "https://cdn.example.org/movie/1080p/master.m3u8",
                          "behaviorHints": {
                            "proxyHeaders": {
                              "request": {
                                "Referer": "https://streams.example.org/",
                                "Origin": "https://streams.example.org",
                                "User-Agent": "OmniStreamTestUA/2.0",
                                "Cookie": "cf_clearance=abc123"
                              }
                            }
                          }
                        },
                        {
                          "name": "Mirror 4K",
                          "title": "Mirror 2160p 4K HLS",
                          "url": "https://cdn.example.org/movie/2160p/master.m3u8",
                          "behaviorHints": {
                            "proxyHeaders": {
                              "request": {
                                "Referer": "https://streams.example.org/watch",
                                "Origin": "https://streams.example.org",
                                "User-Agent": "OmniStream4K/1.0",
                                "Cookie": "token=xyz789"
                              }
                            }
                          }
                        }
                      ]
                    }
                """.trimIndent()
            }

            val provider = StremioAddonProvider(
                httpClient = addonClient,
                moshi = moshi,
                manifestUrlProvider = { "https://streams.example.org/manifest.json" },
                providerId = "stremio_mirror",
                debridUnrestrictor = null,
            )

            // 1. Movie resolution via GET {base}/stream/movie/{imdbId}.json
            val movieRes = provider.resolveMovieByExactId("tt0137523", MediaSource.CINEMETA_MOVIE)
            assertTrue(movieRes is PlaybackResolutionResult.Success)
            val playback = (movieRes as PlaybackResolutionResult.Success).playback
            assertEquals("https://streams.example.org/stream/movie/tt0137523.json", capturedUrls[0])
            assertEquals("https://cdn.example.org/movie/2160p/master.m3u8", playback.streamUrl)
            assertEquals("application/x-mpegURL", playback.mimeType)

            // Verify resolution ranking order: 4K (2160p) -> 1080p -> 720p -> 480p (infoHash skipped)
            assertEquals(listOf(2160, 1080, 720, 480), playback.availableQualities.map { it.resolutionHeight })

            // Verify behaviorHints.proxyHeaders.request forwarded cleanly into Media3 DefaultHttpDataSource.Factory headers
            val forwardedHeaders = AnimeHttpDataSourceBuilder.buildRequestHeaders(playback.effectiveHeadersMap())
            assertEquals("https://streams.example.org/watch", forwardedHeaders["Referer"])
            assertEquals("https://streams.example.org", forwardedHeaders["Origin"])
            assertEquals("OmniStream4K/1.0", forwardedHeaders["User-Agent"])
            assertEquals("token=xyz789", forwardedHeaders["Cookie"])
            assertNotNull(AnimeHttpDataSourceBuilder.createHttpDataSourceFactory(playback.effectiveHeadersMap()))

            // 2. Series episode resolution via GET {base}/stream/series/{imdbId}:{season}:{episode}.json
            val epRes = provider.resolveEpisodeByExactId("tt0903747", MediaSource.CINEMETA_SERIES, 1, 2)
            assertTrue(epRes is PlaybackResolutionResult.Success)
            assertEquals("https://streams.example.org/stream/series/tt0903747:1:2.json", capturedUrls[1])
        }

    @Test
    fun youtubeEmbedHtml_setsAppOriginAndStrictReferrerPolicy_andAllowsAppOriginInWebViewGuard() {
        val baseUrl = PlaybackMediaRouter.embedOriginBaseUrl()
        assertEquals("https://${BuildConfig.APPLICATION_ID}", baseUrl)

        val html = PlaybackMediaRouter.buildYoutubeEmbedHtml("Way9Dexny3w")
        assertNotNull(html)
        val nonNullHtml = html!!

        val encodedOrigin = URLEncoder.encode(baseUrl, "UTF-8")
        assertTrue(nonNullHtml.contains("""<meta name="referrer" content="strict-origin-when-cross-origin" />"""))
        assertTrue(nonNullHtml.contains("""referrerpolicy="strict-origin-when-cross-origin""""))
        assertTrue(nonNullHtml.contains("https://www.youtube-nocookie.com/embed/Way9Dexny3w"))
        assertTrue(nonNullHtml.contains("origin=$encodedOrigin"))

        assertTrue(UrlSecurity.isAllowedTrailerWebViewUrl(baseUrl))
        assertTrue(UrlSecurity.isAllowedTrailerWebViewUrl("https://www.youtube-nocookie.com/embed/Way9Dexny3w"))
        assertFalse(UrlSecurity.isAllowedTrailerWebViewUrl("javascript:alert(1)"))
        assertFalse(UrlSecurity.isAllowedTrailerWebViewUrl("file:///etc/passwd"))
        assertFalse(UrlSecurity.isAllowedTrailerWebViewUrl("data:text/html,<h1>x</h1>"))
        assertFalse(UrlSecurity.isAllowedTrailerWebViewUrl("intent://evil#Intent;end"))
    }

    @Test
    fun switchServer_listsLiveResolvedMirrorsWithQualityLabels_andSwitchesInOneTap() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val addonClient = fakeJsonClient { _ ->
                200 to """
                    {
                      "streams": [
                        {
                          "name": "Mirror 1080p",
                          "url": "https://cdn.example.org/live/1080p.m3u8"
                        },
                        {
                          "name": "Mirror 720p",
                          "url": "https://cdn.example.org/live/720p.mp4"
                        }
                      ]
                    }
                """.trimIndent()
            }
            val provider: MediaStreamProvider = StremioAddonProvider(
                httpClient = addonClient,
                moshi = moshi,
                manifestUrlProvider = { "https://streams.example.org/manifest.json" },
                providerId = "stremio_mirror",
            )
            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(provider) },
                streamCacheDao = db.mediaStreamCacheDao(),
                moshi = moshi,
            )
            val resolver = PlaybackResolver(
                archiveApi = dummyArchiveApi(),
                iptvApi = dummyIptvApi(),
                streamOrchestrator = orchestrator,
            )

            val vm = PlayerViewModel(
                appContext = context,
                mediaHttpClient = OkHttpClient(),
                playbackResolver = resolver,
                catalogRepository = null,
                libraryRepository = null,
                request = PlaybackRequest(
                    source = MediaSource.CINEMETA_MOVIE,
                    exactId = "tt0137523",
                    title = "Fight Club",
                ),
                settingsStore = SecureSettingsStore(context),
                moshi = moshi,
                exoPlayerCreator = { null },
                isNetworkAvailableProvider = { true },
            )

            awaitCondition {
                !vm.uiState.value.isResolving && vm.uiState.value.serverStatuses.size >= 2
            }

            val statuses = vm.uiState.value.serverStatuses
            assertEquals("Server 1 • 1080p", statuses[0].displayName)
            assertTrue(statuses[0].isActive)
            assertEquals("Server 2 • 720p", statuses[1].displayName)
            assertFalse(statuses[1].isActive)
            assertTrue(statuses.none { it.health.label.contains("Not Configured", ignoreCase = true) })

            // Switch to Server 2 • 720p
            vm.switchServer(statuses[1].id, statuses[1].displayName)
            awaitCondition {
                vm.uiState.value.activeServerDisplayName == "Server 2 • 720p" &&
                    vm.uiState.value.serverStatuses.getOrNull(1)?.isActive == true
            }
            assertEquals("https://cdn.example.org/live/720p.mp4", vm.getActivePlayableUrl())
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun fakeJsonClient(handler: (String) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    val (code, body) = handler(req.url.toString())
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code in 200..299) "OK" else "Error")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

    private fun awaitCondition(timeoutMs: Long = 4_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20L)
        }
        assertTrue("Timed out waiting for expected ViewModel state", predicate())
    }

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
