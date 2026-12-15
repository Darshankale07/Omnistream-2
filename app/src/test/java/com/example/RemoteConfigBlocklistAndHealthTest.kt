package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.core.UrlSecurity
import com.example.data.local.OmniDatabase
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderHealthCategory
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.ProviderHealthItemStatus
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StreamOrchestrator
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.SocketTimeoutException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemoteConfigBlocklistAndHealthTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun createTempDataStore() = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        produceFile = { File(context.cacheDir, "remote_cfg_test_${UUID.randomUUID()}.preferences_pb") },
    )

    private fun jsonResponse(
        request: Request,
        code: Int,
        body: String,
        etag: String? = null,
    ): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else if (code == 304) "Not Modified" else "Error")
            .apply {
                if (!etag.isNullOrBlank()) header("ETag", etag)
                if (code != 304) header("Content-Type", "application/json")
            }
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun bundledAndRootProvidersJson_areIdentical_haveCleanUrls_andParseFullSchemaV1() = runBlocking {
        val assetJson = context.assets.open("providers.json").bufferedReader().use { it.readText() }
        assertFalse("providers.json must not contain Markdown links", assetJson.contains("]("))

        val rootFile = File("../providers.json").takeIf { it.exists() } ?: File("providers.json")
        if (rootFile.exists()) {
            assertEquals(
                "Root providers.json and app/src/main/assets/providers.json must remain identical",
                rootFile.readText().trim(),
                assetJson.trim(),
            )
        }

        val offlineClient = OkHttpClient.Builder()
            .addInterceptor { chain -> jsonResponse(chain.request(), 503, """{"error":"offline"}""") }
            .build()

        val repo = RemoteProviderConfigRepository(
            dataStore = createTempDataStore(),
            httpClient = offlineClient,
            moshi = moshi,
            bundledAssetJsonLoader = { assetJson },
        )

        val config = repo.getResolvedConfig()
        assertEquals(ProviderConfigSource.BUNDLED_ASSET, config.source)
        assertEquals(1, config.schemaVersion)
        assertEquals("2026-12-15", config.updatedAt)
        assertEquals(15_000L, config.defaults.probeTimeoutMs)
        assertEquals(120L, config.defaults.minEpisodeDurationSec)
        assertEquals(300L, config.defaults.minMovieDurationSec)
        assertEquals("cloudflare", config.defaults.dohPreset)
        assertEquals("https://raw.githubusercontent.com/Darshankale07/Omnistream-2/main/providers.json", BuildConfig.PROVIDERS_CONFIG_URL)

        // DNS presets
        assertEquals(setOf("cloudflare", "google", "adguard"), config.dnsPresets.keys)
        assertEquals("https://cloudflare-dns.com/dns-query", config.dnsPresets["cloudflare"]?.url)

        // Metadata endpoints
        assertEquals("https://v3-cinemeta.strem.io/manifest.json", config.metadata.cinemetaManifest)
        assertEquals("https://anime-kitsu.strem.fun/manifest.json", config.metadata.animeKitsuManifest)
        assertEquals("https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json", config.metadata.animeIdMapUrl)
        assertEquals("https://graphql.anilist.co", config.metadata.aniListGraphQl)

        // Enabled JS Plugin Repositories (2 active Nuvio-compatible GitHub manifests)
        assertEquals(2, config.pluginRepositories.size)
        assertEquals(
            "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json",
            config.pluginRepositories.first { it.id == "cb_providers" }.baseUrl,
        )
        assertEquals(
            "https://raw.githubusercontent.com/D3adlyRocket/Hindi-Nuvio/refs/heads/main/manifest.json",
            config.pluginRepositories.first { it.id == "hindi_nuvio" }.baseUrl,
        )

        // Enabled Stremio addons (4 active; nuviostreams.hayd.uk and webstreamr.hayd.uk removed)
        assertEquals(4, config.stremioAddons.size)
        assertEquals("https://87d6a6ef6b58-webstreamrmbg.baby-beamup.club/manifest.json", config.stremioAddons.first { it.id == "webstreamr_mbg" }.baseUrl)
        assertEquals("https://manifest.desitvhub.eu.org/manifest.json", config.stremioAddons.first { it.id == "desiflix" }.baseUrl)
        assertEquals("https://indiastreams.rdata.in/manifest.json", config.stremioAddons.first { it.id == "india_streams" }.baseUrl)
        assertEquals("https://opensubtitles-v3.strem.io/manifest.json", config.stremioAddons.first { it.id == "opensubtitles_v3" }.baseUrl)
        assertTrue(config.stremioAddons.none { it.id == "nuvio_streams" || it.id == "webstreamr" })

        // Stream-capable Stremio helper filters out catalog-only (india_streams) and subtitle-only (opensubtitles_v3) addons
        val streamCapable = repo.getStreamCapableStremioAddonEndpoints()
        assertEquals(listOf("webstreamr_mbg", "desiflix"), streamCapable.map { it.id })

        // Active on-device extractors: dead hardcoded movie/embed/HiAnime/AnimeSalt scrapers disabled
        // in favor of JS plugins + Stremio addons; AllAnime + WatchAnimeWorld remain active.
        assertEquals(0, config.directEmbedMovieDomains.size)
        assertEquals(0, config.hindiMovieDomains.size)
        assertEquals(1, config.hindiAnimeDomains.size)
        assertEquals(1, config.animeMirrorDomains.size)
        assertEquals(4, config.allConfiguredStremioAddons.size)
        assertEquals(8, config.allConfiguredExtractors.size)
        assertEquals(
            setOf("allanime_sub_dub", "hindi_anime_primary"),
            config.allConfiguredExtractors.filter { it.enabled }.map { it.id }.toSet(),
        )
        assertTrue(config.allConfiguredExtractors.none { it.isPlaceholder })

        assertTrue(UrlSecurity.isPlaceholderProviderUrl("https://YOUR-ACTIVE-HTTP-ADDON-DOMAIN/manifest.json"))
        assertTrue(UrlSecurity.isPlaceholderProviderUrl("https://UPDATE-WITH-CURRENT-HINDI-ANIME-DOMAIN"))
        assertNull(UrlSecurity.sanitizeConfiguredProviderUrlOrNull("https://UPDATE-WITH-CURRENT-HINDI-MOVIE-DOMAIN"))
    }

    @Test
    fun etag304NotModified_15MinuteMemoryAndDataStoreCache_andOfflineFallbackWorkCleanly() = runBlocking {
        var nowMs = 50_000_000L
        var networkCalls = 0
        var lastIfNoneMatch: String? = null
        var serverMode = "200"

        val assetJson = context.assets.open("providers.json").bufferedReader().use { it.readText() }
        val remoteJsonV1 = assetJson.replace("\"updatedAt\": \"2026-12-15\"", "\"updatedAt\": \"2026-12-18\"")

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkCalls++
                lastIfNoneMatch = chain.request().header("If-None-Match")
                when (serverMode) {
                    "200" -> jsonResponse(chain.request(), 200, remoteJsonV1, etag = "\"v1-etag\"")
                    "304" -> jsonResponse(chain.request(), 304, "", etag = "\"v1-etag\"")
                    else -> jsonResponse(chain.request(), 503, """{"error":"offline"}""")
                }
            }
            .build()

        val dataStore = createTempDataStore()
        val repo = RemoteProviderConfigRepository(
            dataStore = dataStore,
            httpClient = client,
            moshi = moshi,
            configUrl = "https://raw.githubusercontent.com/Darshankale07/Omnistream-2/main/providers.json",
            clock = { nowMs },
            bundledAssetJsonLoader = { assetJson },
        )

        // 1. First fetch downloads 200 + stores ETag
        val initial = repo.refreshIfStale(forceRefresh = false)
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, initial.source)
        assertEquals("2026-12-18", initial.updatedAt)
        assertEquals(1, networkCalls)
        assertNull(lastIfNoneMatch)

        // 2. Call 10 minutes later hits 15-minute memory cache (0 network calls)
        nowMs += 10L * 60L * 1000L
        val cachedInMem = repo.refreshIfStale(forceRefresh = false)
        assertEquals("2026-12-18", cachedInMem.updatedAt)
        assertEquals(1, networkCalls)

        // 3. After 15 minutes expire, sends If-None-Match and honors 304 Not Modified without losing cached config
        nowMs += 6L * 60L * 1000L
        serverMode = "304"
        val after304 = repo.refreshIfStale(forceRefresh = false)
        assertEquals(2, networkCalls)
        assertEquals("\"v1-etag\"", lastIfNoneMatch)
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, after304.source)
        assertEquals("2026-12-18", after304.updatedAt)

        // 4. Force refresh bypasses the 15-minute cache immediately
        nowMs += 1_000L
        serverMode = "offline"
        val afterOfflineForce = repo.refreshIfStale(forceRefresh = true)
        assertEquals(3, networkCalls)
        // Falls back to cached DataStore copy when remote fetch fails
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, afterOfflineForce.source)
        assertEquals("2026-12-18", afterOfflineForce.updatedAt)
    }

    @Test
    fun streamOrchestrator_enforcesPenguPlayNoTorrentAndLoginWallBlocklist_andDynamicConfigGuards() = runBlocking {
        StreamContentFilter.updateDynamicFilters(
            blockedAddonIds = listOf("penguplay", "notorrent"),
            blockedHostKeywords = listOf("pengu.uk", "penguplay", "notorrent"),
            blockedTitleKeywords = listOf("sign in", "login required", "configure addon", "debrid required", "subscribe to watch", "unavailable"),
            minEpisodeDurationSec = 120L,
            minMovieDurationSec = 300L,
            probeTimeoutMs = 6_000L,
            preferredAudioLanguages = listOf("hi", "en", "ja"),
        )

        val db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        var penguInvoked = false
        val penguProvider = object : MediaStreamProvider {
            override val providerId: String = "penguplay"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_TV)
            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult {
                penguInvoked = true
                return PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "PenguPlay Stream",
                        streamUrl = "https://pengu.uk/movie.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 5_400L,
                        isLive = false,
                        providerId = providerId,
                    ),
                )
            }
            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                resolveMovieByExactId(exactId, source)
        }

        val loginWallProvider = object : MediaStreamProvider {
            override val providerId: String = "shady_mirror"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_TV)
            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Debrid required - Sign in to watch",
                        streamUrl = "https://cdn.cleanhost.org/fake.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 5_400L,
                        isLive = false,
                        providerId = providerId,
                    ),
                )
            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                resolveMovieByExactId(exactId, source)
        }

        val shortPromoMovieProvider = object : MediaStreamProvider {
            override val providerId: String = "short_promo"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_TV)
            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Movie Trailer Promo",
                        streamUrl = "https://cdn.cleanhost.org/promo.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 240L, // < 300s minMovieDurationSec
                        isLive = false,
                        providerId = providerId,
                    ),
                )
            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                resolveMovieByExactId(exactId, source)
        }

        val goodHindiProvider = object : MediaStreamProvider {
            override val providerId: String = "desiflix"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)
            override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_TV)
            override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult =
                PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "Jawan (2023)",
                        streamUrl = "https://cdn.desitvhub.eu.org/full_movie.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 7_200L,
                        isLive = false,
                        providerId = providerId,
                        audioLanguages = listOf("Hindi", "English"),
                    ),
                )
            override suspend fun resolveEpisodeByExactId(exactId: String, source: MediaSource, seasonNumber: Int, episodeNumber: Int) =
                resolveMovieByExactId(exactId, source)
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(penguProvider, loginWallProvider, shortPromoMovieProvider, goodHindiProvider) },
            streamCacheDao = db.mediaStreamCacheDao(),
            moshi = moshi,
        )

        val result = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt15354916",
            preferredAudioLanguage = AudioLanguagePreference.AUTO,
            expectedDurationSeconds = 7_200L,
        )

        assertFalse("Blocked addon penguplay must never be invoked", penguInvoked)
        assertTrue("Only valid full-length non-blocked DesiFlix stream should win", result is PlaybackResolutionResult.Success)
        val winner = (result as PlaybackResolutionResult.Success).playback
        assertEquals("desiflix", winner.providerId)
        assertEquals("https://cdn.desitvhub.eu.org/full_movie.m3u8", winner.streamUrl)
        db.close()
    }

    @Test
    fun providerHealthDiagnostics_reportsCompactBadgesOk403TimeoutErrorDisabledNeedsDomainAndBlocked() = runBlocking {
        val diagJson = """
            {
              "schemaVersion": 1,
              "updatedAt": "2026-12-14",
              "defaults": {
                "probeTimeoutMs": 4000,
                "dohPreset": "cloudflare"
              },
              "dns": {
                "cloudflare": {
                  "url": "https://cloudflare-dns.com/dns-query",
                  "bootstrapIps": ["1.1.1.1"]
                }
              },
              "metadata": {
                "cinemetaManifest": "https://v3-cinemeta.strem.io/manifest.json",
                "animeKitsuManifest": "https://anime-kitsu.strem.fun/manifest.json",
                "animeIdMapUrl": "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json",
                "aniListGraphQl": "https://graphql.anilist.co"
              },
              "stremioAddons": [
                {
                  "id": "desiflix",
                  "name": "DesiFlix",
                  "enabled": true,
                  "priority": 1,
                  "roles": ["stream"],
                  "manifestUrl": "https://manifest.desitvhub.eu.org/manifest.json"
                },
                {
                  "id": "forbidden_addon",
                  "name": "Forbidden Addon",
                  "enabled": true,
                  "priority": 2,
                  "roles": ["stream"],
                  "manifestUrl": "https://forbidden.addon.org/manifest.json"
                },
                {
                  "id": "timeout_addon",
                  "name": "Slow Timeout Addon",
                  "enabled": true,
                  "priority": 3,
                  "roles": ["stream"],
                  "manifestUrl": "https://timeout.addon.org/manifest.json"
                },
                {
                  "id": "disabled_addon",
                  "name": "Manually Disabled",
                  "enabled": false,
                  "priority": 4,
                  "roles": ["stream"],
                  "manifestUrl": "https://paused.addon.org/manifest.json"
                },
                {
                  "id": "custom_http_stream_addon",
                  "name": "Custom HTTP Placeholder",
                  "enabled": false,
                  "priority": 5,
                  "roles": ["stream"],
                  "manifestUrl": "https://YOUR-ACTIVE-HTTP-ADDON-DOMAIN/manifest.json"
                },
                {
                  "id": "penguplay",
                  "name": "PenguPlay",
                  "enabled": true,
                  "priority": 6,
                  "roles": ["stream"],
                  "manifestUrl": "https://pengu.uk/manifest.json"
                }
              ],
              "onDeviceExtractors": [
                {
                  "id": "hindi_anime_primary",
                  "name": "Hindi Dub Anime (Primary)",
                  "enabled": false,
                  "adapter": "hindi_anime_embed",
                  "baseUrl": "https://UPDATE-WITH-CURRENT-HINDI-ANIME-DOMAIN",
                  "priority": 1
                }
              ],
              "filters": {
                "blockedAddonIds": ["penguplay", "notorrent"],
                "blockedHostKeywords": ["pengu.uk"],
                "blockedTitleKeywords": ["sign in"]
              }
            }
        """.trimIndent()

        val routingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("providers.json") -> jsonResponse(chain.request(), 200, diagJson)
                    url.contains("cloudflare-dns.com") -> jsonResponse(chain.request(), 200, """{"Status":0}""")
                    url.contains("v3-cinemeta.strem.io") -> jsonResponse(chain.request(), 200, """{"id":"com.linvo.cinemeta","name":"Cinemeta","version":"3.0.13"}""")
                    url.contains("anime-kitsu.strem.fun") -> jsonResponse(chain.request(), 200, """{"id":"community.anime-kitsu","name":"Kitsu","version":"0.0.9"}""")
                    url.contains("graphql.anilist.co") -> jsonResponse(chain.request(), 200, """{"data":{"__typename":"Query"}}""")
                    url.contains("anime-list-full.json") -> jsonResponse(chain.request(), 200, """[]""")
                    url.contains("manifest.desitvhub.eu.org") -> jsonResponse(chain.request(), 200, """{"id":"org.desiflix","name":"DesiFlix","version":"1.4.0"}""")
                    url.contains("forbidden.addon.org") -> jsonResponse(chain.request(), 403, """{"error":"forbidden"}""")
                    url.contains("timeout.addon.org") -> throw SocketTimeoutException("connect timed out")
                    else -> jsonResponse(chain.request(), 404, """{"error":"not found"}""")
                }
            }
            .build()

        val repo = RemoteProviderConfigRepository(
            dataStore = createTempDataStore(),
            httpClient = routingClient,
            moshi = moshi,
            bundledAssetJsonLoader = { diagJson },
        )

        val diagnostics = ProviderHealthDiagnosticsService(
            remoteProviderConfigRepository = repo,
            baseHttpClient = routingClient,
            activeDohPresetProvider = { "cloudflare" },
        )

        val report = diagnostics.runDiagnostics(forceRefreshConfig = true)
        val byId = report.items.associateBy { it.id }

        assertEquals("OK", byId["desiflix"]?.compactStatusBadge)
        assertNotNull(byId["desiflix"]?.latencyMs)
        assertEquals("403", byId["forbidden_addon"]?.compactStatusBadge)
        assertEquals("Timeout", byId["timeout_addon"]?.compactStatusBadge)
        assertEquals("Disabled", byId["disabled_addon"]?.compactStatusBadge)
        assertEquals("Needs Domain", byId["custom_http_stream_addon"]?.compactStatusBadge)
        assertEquals("Blocked", byId["penguplay"]?.compactStatusBadge)
        assertEquals(ProviderHealthCategory.ON_DEVICE_EXTRACTOR, byId["hindi_anime_primary"]?.category)
        assertEquals(ProviderHealthItemStatus.NEEDS_DOMAIN, byId["hindi_anime_primary"]?.status)
    }
}
