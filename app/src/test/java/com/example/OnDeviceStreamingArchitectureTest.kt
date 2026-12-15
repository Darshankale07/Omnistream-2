package com.example

import android.content.Context
import android.net.Uri
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.ui.detail.computeAnimeEpisodeRangePageSize
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.data.local.OmniDatabase
import com.example.data.remote.DohProviderOption
import com.example.data.remote.DynamicSafeFallbackDns
import com.example.data.remote.SafeFallbackDns
import com.example.data.remote.SecureDnsProvider
import com.example.data.remote.api.CinemetaApi
import com.example.data.remote.dto.CinemetaCatalogResponseDto
import com.example.data.remote.dto.CinemetaMetaDto
import com.example.data.remote.dto.CinemetaMetaResponseDto
import com.example.data.remote.dto.CinemetaVideoDto
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.OnDeviceHtmlStreamExtractor
import com.example.data.remote.provider.ProviderManager
import com.example.data.remote.provider.StreamCandidate
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StreamLanguageDetector
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamProvider
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.StremioAddonEngine
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.repository.CinemetaRepository
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamQualityOption
import com.example.ui.player.ExoPlayerHardeningConfig
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OnDeviceStreamingArchitectureTest {

    private lateinit var context: Context
    private lateinit var database: OmniDatabase
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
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

    // -------------------------------------------------------------------------
    // 1. DoH Client Presets (Cloudflare, Google, AdGuard, System Off) & Fallback
    // -------------------------------------------------------------------------
    @Test
    fun secureDnsProvider_configuresDohPresets_andFallsBackToSystemDnsOnFailure() {
        assertEquals("https://cloudflare-dns.com/dns-query", DohProviderOption.CLOUDFLARE.dohUrl)
        assertEquals("https://dns.google/dns-query", DohProviderOption.GOOGLE.dohUrl)
        assertEquals("https://dns.adguard-dns.com/dns-query", DohProviderOption.ADGUARD.dohUrl)
        assertEquals("System DNS (Off)", DohProviderOption.SYSTEM.label)

        val fallbackAddr = InetAddress.getByAddress("example.org", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        val failingDoh = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                throw UnknownHostException("Simulated DoH outage for $hostname")
            }
        }
        val systemStub = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(fallbackAddr)
        }

        val safeDns = SafeFallbackDns(primaryDns = failingDoh, fallbackDns = systemStub)
        val resolved = safeDns.lookup("example.org")
        assertEquals(listOf(fallbackAddr), resolved)

        val dynamicDns = DynamicSafeFallbackDns(initialOption = DohProviderOption.CLOUDFLARE)
        assertEquals(DohProviderOption.CLOUDFLARE, dynamicDns.currentOption)
        dynamicDns.setProvider(DohProviderOption.GOOGLE)
        assertEquals(DohProviderOption.GOOGLE, dynamicDns.currentOption)
        dynamicDns.setProvider(DohProviderOption.SYSTEM)
        assertEquals(DohProviderOption.SYSTEM, dynamicDns.currentOption)

        assertTrue(SecureDnsProvider.buildDns(DohProviderOption.CLOUDFLARE) is SafeFallbackDns)
        assertTrue(SecureDnsProvider.buildDns(DohProviderOption.GOOGLE) is SafeFallbackDns)
        assertEquals(Dns.SYSTEM, SecureDnsProvider.buildDns(DohProviderOption.SYSTEM))
    }

    // -------------------------------------------------------------------------
    // 2. Bundled assets/providers.json Fallback, Header Rules & Zero Render Host
    // -------------------------------------------------------------------------
    @Test
    fun remoteProviderConfig_loadsBundledAssets_appliesHeaderRules_andExcludesRender() = runBlocking {
        val offlineClient = OkHttpClient.Builder()
            .addInterceptor { chain -> buildResponse(chain.request(), 503, "text/plain", "Offline") }
            .build()

        val repo = RemoteProviderConfigRepository(
            context = context,
            httpClient = offlineClient,
            moshi = moshi,
            developerAnivexaOverride = { null },
            developerMiruroOverride = { null },
        )
        repo.clearCachedRemoteConfig()

        val config = repo.getResolvedConfig()
        assertEquals(ProviderConfigSource.BUNDLED_ASSET, config.source)
        assertEquals(1, config.schemaVersion)
        assertEquals("", config.primaryBaseUrl)
        assertEquals(2, config.pluginRepositories.size)
        assertTrue(config.pluginRepositories.any { it.id == "cb_providers" })
        assertTrue(config.pluginRepositories.any { it.id == "hindi_nuvio" })
        assertEquals(4, config.stremioAddons.size)
        assertTrue(config.stremioAddons.any { it.id == "webstreamr_mbg" })
        assertTrue(config.stremioAddons.any { it.id == "india_streams" })
        assertTrue(config.stremioAddons.any { it.id == "desiflix" })
        assertTrue(config.stremioAddons.any { it.id == "opensubtitles_v3" })
        assertTrue(config.stremioAddons.none { it.id == "nuvio_streams" || it.id == "webstreamr" })
        assertEquals(8, config.allConfiguredExtractors.size)
        assertEquals(
            setOf("allanime_sub_dub", "hindi_anime_primary"),
            config.allConfiguredExtractors.filter { it.enabled }.map { it.id }.toSet(),
        )
        assertTrue(config.allConfiguredExtractors.none { it.isPlaceholder })
        assertTrue(config.blacklistedHosts.any { it.contains("pengu.uk") })

        val megacloudHeaders = repo.resolveHeaderRulesForHost("cdn.megacloud.tv")
        assertTrue(megacloudHeaders["Referer"]?.startsWith("https://") == true)
        assertTrue(megacloudHeaders["Origin"]?.startsWith("https://") == true)
    }

    // -------------------------------------------------------------------------
    // 3. Stremio Manifest/Stream Parsing Filtering Blocked & Login-Wall Streams
    // -------------------------------------------------------------------------
    @Test
    fun stremioAddonEngine_parsesValidStreams_andFiltersBlockedPenguAndLoginWalls() = runBlocking {
        val mockJson = """
            {
              "streams": [
                {
                  "name": "PenguPlay 4K",
                  "title": "Other - NoTorrent",
                  "url": "https://pengu.uk/broken.mp4"
                },
                {
                  "name": "Debrid Addon",
                  "title": "Debrid required - Sign in to configure addon",
                  "url": "https://example.org/login_wall.mp4"
                },
                {
                  "name": "IndiaStreams 1080p",
                  "title": "Movie 2024 Hindi Dual Audio 1080p WEB-DL",
                  "url": "https://cdn.example.org/movie_hindi_1080p.m3u8",
                  "behaviorHints": {
                    "proxyHeaders": {
                      "request": {
                        "Referer": "https://cdn.example.org/"
                      }
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                buildResponse(chain.request(), 200, "application/json", mockJson)
            }
            .build()

        val addon = StremioAddonProvider(
            httpClient = client,
            moshi = moshi,
            manifestUrlProvider = { "https://indiastreams.example.org/manifest.json" },
            providerId = "stremio_india",
        )
        val engine = StremioAddonEngine { listOf(addon) }
        val candidates = engine.resolveStreams(
            StreamQuery(
                exactId = "tt15398776",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Oppenheimer",
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )

        assertEquals(1, candidates.size)
        val best = candidates.first()
        assertEquals("https://cdn.example.org/movie_hindi_1080p.m3u8", best.url)
        assertTrue("Hindi" in best.audioLanguages || "Dual Audio" in best.audioLanguages)
        assertEquals("https://cdn.example.org/", best.headers["Referer"])
        assertTrue(StreamContentFilter.isBlockedAddonHost("https://pengu.uk/stream.mp4"))
        assertTrue(StreamContentFilter.hasBlockedStreamMetadata("Debrid required", "Configure addon", null))
        assertTrue(StreamContentFilter.isPlaceholderDuration(45L, 5400L, isLive = false))
    }

    // -------------------------------------------------------------------------
    // 4. Parallel Probing, Hindi-First Ranking & Multi-Backup Failover Queue
    // -------------------------------------------------------------------------
    @Test
    fun streamOrchestrator_andProviderManager_rankHindiFirst_andKeepVerifiedBackups() = runBlocking {
        val englishFast = object : MediaStreamProvider {
            override val providerId: String = "stremio_global"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) = resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                resolveEpisodeByExactId(tmdbId.toString(), MediaSource.TMDB_TV, seasonNumber, episodeNumber)

            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Demo",
                        streamUrl = "https://cdn-en.example.org/en_1080p.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 5400L,
                        isLive = false,
                        providerId = providerId,
                        audioLanguages = listOf("English"),
                        availableQualities = listOf(
                            StreamQualityOption("1080p", 1080, "https://cdn-en.example.org/en_1080p.m3u8"),
                        ),
                    ),
                )

            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                resolveMovieByExactId(exactId, source)
        }

        val hindiProvider = object : MediaStreamProvider {
            override val providerId: String = "bollyflix"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) = resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                resolveEpisodeByExactId(tmdbId.toString(), MediaSource.TMDB_TV, seasonNumber, episodeNumber)

            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult {
                delay(40L)
                return PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Demo",
                        streamUrl = "https://cdn-hi.example.org/hindi_1080p.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 5400L,
                        isLive = false,
                        providerId = providerId,
                        audioLanguages = listOf("Hindi", "Dual Audio"),
                        standaloneAudioUrl = "https://cdn-hi.example.org/hindi_audio.m4a",
                        standaloneAudioLanguage = "Hindi",
                        availableQualities = listOf(
                            StreamQualityOption("1080p", 1080, "https://cdn-hi.example.org/hindi_1080p.m3u8"),
                        ),
                    ),
                )
            }

            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                resolveMovieByExactId(exactId, source)
        }

        val backupProvider = object : MediaStreamProvider {
            override val providerId: String = "vegamovies"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long) = resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int) =
                resolveEpisodeByExactId(tmdbId.toString(), MediaSource.TMDB_TV, seasonNumber, episodeNumber)

            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource) =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Demo",
                        streamUrl = "https://cdn-backup.example.org/hindi_720p.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 5400L,
                        isLive = false,
                        providerId = providerId,
                        audioLanguages = listOf("Hindi"),
                        availableQualities = listOf(
                            StreamQualityOption("720p", 720, "https://cdn-backup.example.org/hindi_720p.m3u8"),
                        ),
                    ),
                )

            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                resolveMovieByExactId(exactId, source)
        }

        val verifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = StreamProbeResult.Verified(
                resolvedUrl = streamUrl,
                detectedMimeType = "application/x-mpegURL",
                latencyMs = if (streamUrl.contains("en_")) 30L else 60L,
            )
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(englishFast, hindiProvider, backupProvider) },
            streamCacheDao = database.mediaStreamCacheDao(),
            moshi = moshi,
            streamVerifier = verifier,
        )

        val result = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt15398776",
            preferredAudioLanguage = AudioLanguagePreference.HINDI,
        )
        assertTrue(result is PlaybackResolutionResult.Success)
        val playback = (result as PlaybackResolutionResult.Success).playback
        assertEquals("https://cdn-hi.example.org/hindi_1080p.m3u8", playback.streamUrl)
        assertEquals("https://cdn-hi.example.org/hindi_audio.m4a", playback.standaloneAudioUrl)
        assertEquals(2, playback.verifiedBackups.size)

        // Also verify ProviderManager parallel candidate ranking
        val manager = ProviderManager(
            providersSupplier = {
                listOf(
                    object : StreamProvider {
                        override val providerId = "p_en"
                        override val displayName = "Global"
                        override suspend fun isEnabled() = true
                        override suspend fun resolveStreams(query: StreamQuery) = listOf(
                            StreamCandidate(
                                url = "https://a.example.org/en.m3u8",
                                quality = "1080p",
                                audioLanguages = listOf("English"),
                                sourceName = "Global",
                                providerId = providerId,
                            ),
                        )
                    },
                    object : StreamProvider {
                        override val providerId = "p_hi"
                        override val displayName = "Desi"
                        override val supportsHindiAudio = true
                        override suspend fun isEnabled() = true
                        override suspend fun resolveStreams(query: StreamQuery) = listOf(
                            StreamCandidate(
                                url = "https://b.example.org/hi.m3u8",
                                quality = "1080p",
                                audioLanguages = listOf("Hindi"),
                                sourceName = "Desi",
                                providerId = providerId,
                            ),
                        )
                    },
                )
            },
        )
        val ranked = manager.queryAllProviders(
            StreamQuery(
                exactId = "tt15398776",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Oppenheimer",
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )
        assertEquals("https://b.example.org/hi.m3u8", ranked.first().url)
    }

    // -------------------------------------------------------------------------
    // 5. Modular Hindi HTML Extractor, Referer/Origin Headers & Standalone Audio
    // -------------------------------------------------------------------------
    @Test
    fun onDeviceHtmlExtractor_extractsDirectHls_standaloneHindiAudio_subtitles_andHeaders() {
        val sampleHtml = """
            <html>
              <head><title>Jawan 2023 Hindi Dual Audio 1080p</title></head>
              <body>
                <script>
                  var playerConfig = {
                    "file": "https://stream.desicdn.example.org/hls/jawan_1080p.m3u8",
                    "audio": "https://stream.desicdn.example.org/audio/jawan_hindi_aac.m4a",
                    "sub": "https://stream.desicdn.example.org/subs/jawan_en.ass"
                  };
                </script>
              </body>
            </html>
        """.trimIndent()

        val candidates = OnDeviceHtmlStreamExtractor.extractCandidatesFromHtml(
            html = sampleHtml,
            pageUrl = "https://bollyflix.example.org/watch/jawan-2023/",
            sourceName = "Bollyflix",
            providerId = "bollyflix",
            defaultLanguages = listOf("Hindi"),
        )

        assertEquals(1, candidates.size)
        val c = candidates.first()
        assertEquals("https://stream.desicdn.example.org/hls/jawan_1080p.m3u8", c.url)
        assertEquals("https://stream.desicdn.example.org/audio/jawan_hindi_aac.m4a", c.standaloneAudioUrl)
        assertEquals("Hindi", c.standaloneAudioLanguage)
        assertEquals("https://bollyflix.example.org/watch/jawan-2023/", c.headers["Referer"])
        assertEquals("https://bollyflix.example.org", c.headers["Origin"])
        assertEquals(1, c.subtitles.size)
        assertEquals("text/x-ssa", c.subtitles.first().mimeType)
        assertTrue(StreamLanguageDetector.detectLanguages("Hindi Dual Audio").contains("Hindi"))
    }

    // -------------------------------------------------------------------------
    // 6. Full-Season Cinemeta Series Tree & >100-Episode Anime Mapping/Range Tabs
    // -------------------------------------------------------------------------
    @Test
    fun fullSeasonSeries_andLongRunningAnime100EpisodeRangeTabs_workWithoutCaps() = runBlocking {
        val fakeVideos = buildList {
            for (season in 1..5) {
                for (ep in 1..12) {
                    add(
                        CinemetaVideoDto(
                            id = "tt0903747:$season:$ep",
                            title = "S${season}E${ep}",
                            season = season,
                            episode = ep,
                        ),
                    )
                }
            }
        }
        val fakeCinemetaApi = object : CinemetaApi {
            override suspend fun getTopMovies() = CinemetaCatalogResponseDto()
            override suspend fun getTopSeries() = CinemetaCatalogResponseDto()
            override suspend fun searchCatalog(type: String, encodedQuery: String) = CinemetaCatalogResponseDto()
            override suspend fun getMeta(type: String, imdbId: String) = CinemetaMetaResponseDto(
                meta = CinemetaMetaDto(
                    id = imdbId,
                    imdbId = imdbId,
                    type = type,
                    name = "Breaking Bad",
                    videos = fakeVideos,
                ),
            )
        }
        val cinemetaRepo = CinemetaRepository(primaryApi = fakeCinemetaApi, liveApi = fakeCinemetaApi)
        val details = cinemetaRepo.getDetails("tt0903747", isSeries = true)
        assertNotNull(details)
        assertEquals(5, details!!.seasons.size)
        assertEquals(12, details.initialSeasonEpisodes.size)

        // Verify One Piece offline AniList->MAL->IMDb mapping and 100-episode range tabs (>1,100 eps)
        val onePiece = AnimeIdMappingRepository.findByAnilistId(21)
        assertNotNull(onePiece)
        assertEquals("tt0388629", onePiece!!.imdbId)
        val epCount = onePiece.knownEpisodeCount ?: 0
        assertTrue(epCount >= 1_100)
        assertEquals(100, computeAnimeEpisodeRangePageSize(epCount))
    }

    // -------------------------------------------------------------------------
    // 7. NextLib FFmpeg NextRenderersFactory & OkHttpDataSource DoH Headers
    // -------------------------------------------------------------------------
    @Test
    fun exoPlayerHardeningConfig_createsNextRenderersFactory_andDynamicHeadersFactory() {
        val renderersFactory = ExoPlayerHardeningConfig.buildNextRenderersFactory(context)
        assertTrue(renderersFactory is NextRenderersFactory)
        assertEquals(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON, 1)

        val okHttpFactory = AnimeHttpDataSourceBuilder.createHttpDataSourceFactory(
            rawHeaders = mapOf("Referer" to "https://megacloud.tv/", "Origin" to "https://megacloud.tv"),
            okHttpClient = OkHttpClient.Builder().dns(SecureDnsProvider.buildDns(DohProviderOption.CLOUDFLARE)).build(),
        )
        assertNotNull(okHttpFactory.createDataSource())

        val unified = AnimeHttpDataSourceBuilder.createUnifiedMediaDataSourceFactory(
            appContext = context,
            headersProvider = { mapOf("Referer" to "https://aniwatchtv.to/") },
            hostHeaderRulesProvider = { host ->
                if (host.contains("megacloud")) mapOf("Origin" to "https://megacloud.tv") else emptyMap()
            },
        )
        assertNotNull(unified.createDataSource())
        assertTrue(AnimeHttpDataSourceBuilder.isSubtitleUri(Uri.parse("https://cdn.example.org/sub.ass")))
    }
}
