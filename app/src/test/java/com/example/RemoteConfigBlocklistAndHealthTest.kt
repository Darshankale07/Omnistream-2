package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.core.UrlSecurity
import com.example.data.remote.provider.ProviderHealthCategory
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.ProviderHealthItemStatus
import com.example.data.remote.provider.StreamContentFilter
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
class RemoteConfigBlocklistAndHealthTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun createTempDataStore() = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        produceFile = { File(context.cacheDir, "remote_cfg_test_${UUID.randomUUID()}.preferences_pb") },
    )

    private fun jsonResponse(request: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .header("Content-Type", "application/json")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun bundledAndRootProvidersJson_areIdentical_andParseFullSchemaV1() = runBlocking {
        val assetJson = context.assets.open("providers.json").bufferedReader().use { it.readText() }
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
        assertEquals("2026-12-14", config.updatedAt)
        assertEquals(6_000L, config.defaults.probeTimeoutMs)
        assertEquals(120L, config.defaults.minEpisodeDurationSec)
        assertEquals(300L, config.defaults.minMovieDurationSec)
        assertEquals("cloudflare", config.defaults.dohPreset)
        assertTrue(config.defaults.preferredAudioLanguages.first() == "hi")

        // DNS presets
        assertEquals(setOf("cloudflare", "google", "adguard"), config.dnsPresets.keys)
        assertEquals("https://cloudflare-dns.com/dns-query", config.dnsPresets["cloudflare"]?.url)

        // Metadata endpoints
        assertEquals("https://v3-cinemeta.strem.io/manifest.json", config.metadata.cinemetaManifest)
        assertEquals("https://anime-kitsu.strem.fun/manifest.json", config.metadata.animeKitsuManifest)
        assertEquals("https://graphql.anilist.co", config.metadata.aniListGraphQl)

        // Enabled Stremio addons (3 enabled; 1 disabled placeholder excluded from active playback)
        assertEquals(3, config.stremioAddons.size)
        assertTrue(config.stremioAddons.any { it.id == "india_streams" && it.roles == listOf("catalog") })
        assertTrue(config.stremioAddons.any { it.id == "desiflix" && "stream" in it.roles })
        assertTrue(config.stremioAddons.any { it.id == "opensubtitles_v3" && "subtitles" in it.roles })
        assertTrue(config.stremioAddons.none { it.id == "custom_http_stream_addon" })

        // Stream-capable Stremio helper filters out catalog-only / subtitle-only addons
        val streamCapable = repo.getStreamCapableStremioAddonEndpoints()
        assertEquals(listOf("desiflix"), streamCapable.map { it.id })

        // Disabled placeholder extractors stay out of active lists but present in diagnostics
        assertTrue(config.hindiMovieDomains.isEmpty())
        assertTrue(config.hindiAnimeDomains.isEmpty())
        assertTrue(config.animeMirrorDomains.isEmpty())
        assertEquals(4, config.allConfiguredStremioAddons.size)
        assertEquals(3, config.allConfiguredExtractors.size)
        assertTrue(config.allConfiguredExtractors.all { it.isPlaceholder && !it.enabled })

        // Placeholder URLs rejected by UrlSecurity
        assertTrue(UrlSecurity.isPlaceholderProviderUrl("https://YOUR-ACTIVE-HTTP-ADDON-DOMAIN/manifest.json"))
        assertTrue(UrlSecurity.isPlaceholderProviderUrl("https://UPDATE-WITH-CURRENT-HINDI-ANIME-DOMAIN.tld"))
        assertNull(UrlSecurity.sanitizeConfiguredProviderUrlOrNull("https://UPDATE-WITH-CURRENT-HINDI-MOVIES-DOMAIN.tld"))
    }

    @Test
    fun remoteGitHubConfigUpdate_dynamicallyEnablesExtractors_andUpdatesBlocklistWithoutApkRebuild() = runBlocking {
        val remoteJson = """
            {
              "schemaVersion": 1,
              "updatedAt": "2026-12-20",
              "defaults": {
                "preferredAudioLanguages": ["hi", "en", "ja"],
                "preferredSubtitleLanguages": ["en", "hi"],
                "probeTimeoutMs": 5000,
                "minEpisodeDurationSec": 150,
                "minMovieDurationSec": 360,
                "dohPreset": "google"
              },
              "stremioAddons": [
                {
                  "id": "desiflix",
                  "name": "DesiFlix",
                  "enabled": true,
                  "priority": 1,
                  "roles": ["catalog", "meta", "stream"],
                  "manifestUrl": "https://desiflix.stremio-addons.net/manifest.json"
                },
                {
                  "id": "spam_login_addon",
                  "name": "Spam Login Addon",
                  "enabled": true,
                  "priority": 2,
                  "roles": ["stream"],
                  "manifestUrl": "https://spamhost.example.org/manifest.json"
                }
              ],
              "onDeviceExtractors": [
                {
                  "id": "hindi_anime_primary",
                  "name": "Hindi Anime Live",
                  "enabled": true,
                  "adapter": "hindi_anime_embed",
                  "baseUrl": "https://hindianime.live",
                  "types": ["anime"],
                  "languages": ["hi", "ja"],
                  "priority": 1,
                  "headers": {
                    "Referer": "https://hindianime.live/",
                    "Origin": "https://hindianime.live"
                  }
                }
              ],
              "filters": {
                "blockedAddonIds": ["penguplay", "notorrent", "spam_login_addon"],
                "blockedHostKeywords": ["pengu.uk", "spamhost.example.org"],
                "blockedTitleKeywords": ["sign in", "vip paywall unlock"]
              }
            }
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain -> jsonResponse(chain.request(), 200, remoteJson) }
            .build()

        val repo = RemoteProviderConfigRepository(
            dataStore = createTempDataStore(),
            httpClient = mockClient,
            moshi = moshi,
            configUrl = "https://raw.githubusercontent.com/example/omnistream-config/main/providers.json",
            bundledAssetJsonLoader = { context.assets.open("providers.json").bufferedReader().use { it.readText() } },
        )

        val resolved = repo.refreshIfStale(forceRefresh = true)
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, resolved.source)
        assertEquals("2026-12-20", resolved.updatedAt)
        assertEquals("google", resolved.defaults.dohPreset)
        assertEquals(5_000L, resolved.defaults.probeTimeoutMs)

        // Newly enabled extractor activated dynamically with headers
        assertEquals(1, resolved.hindiAnimeDomains.size)
        assertEquals("https://hindianime.live", resolved.hindiAnimeDomains.first().baseUrl)
        assertEquals("https://hindianime.live/", repo.resolveHeaderRulesForHost("hindianime.live")["Referer"])

        // Newly blocked addon ID and host excluded from active addons & enforced in StreamContentFilter
        assertEquals(listOf("desiflix"), resolved.stremioAddons.map { it.id })
        assertTrue(StreamContentFilter.isBlockedAddonEndpoint("spam_login_addon", "https://clean.example.org"))
        assertTrue(StreamContentFilter.isBlockedAddonHost("https://cdn.spamhost.example.org/video.m3u8"))
        assertTrue(StreamContentFilter.hasBlockedStreamMetadata("VIP Server", "VIP Paywall Unlock required"))
        assertFalse(StreamContentFilter.hasBlockedStreamMetadata("DesiFlix", "1080p Hindi Dual Audio"))
        assertTrue(StreamContentFilter.isPlaceholderDuration(actualDurationSeconds = 140L, expectedDurationSeconds = 1_400L))
        assertTrue(StreamContentFilter.isPlaceholderDuration(actualDurationSeconds = 320L, expectedDurationSeconds = 7_200L, isMovie = true))
    }

    @Test
    fun providerHealthDiagnostics_classifiesHealthyOfflineDisabledNeedsDomainAndBlockedAccurately() = runBlocking {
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
                "animeIdMapUrl": "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-mini.json",
                "aniListGraphQl": "https://graphql.anilist.co"
              },
              "stremioAddons": [
                {
                  "id": "desiflix",
                  "name": "DesiFlix",
                  "enabled": true,
                  "priority": 1,
                  "roles": ["stream"],
                  "manifestUrl": "https://desiflix.stremio-addons.net/manifest.json"
                },
                {
                  "id": "offline_addon",
                  "name": "Offline Mirror",
                  "enabled": true,
                  "priority": 2,
                  "roles": ["stream"],
                  "manifestUrl": "https://down.addon.org/manifest.json"
                },
                {
                  "id": "disabled_addon",
                  "name": "Manually Disabled",
                  "enabled": false,
                  "priority": 3,
                  "roles": ["stream"],
                  "manifestUrl": "https://paused.addon.org/manifest.json"
                },
                {
                  "id": "custom_http_stream_addon",
                  "name": "Custom HTTP Placeholder",
                  "enabled": false,
                  "priority": 4,
                  "roles": ["stream"],
                  "manifestUrl": "https://YOUR-ACTIVE-HTTP-ADDON-DOMAIN/manifest.json"
                },
                {
                  "id": "penguplay",
                  "name": "PenguPlay",
                  "enabled": true,
                  "priority": 5,
                  "roles": ["stream"],
                  "manifestUrl": "https://pengu.uk/manifest.json"
                }
              ],
              "onDeviceExtractors": [
                {
                  "id": "hindi_anime_primary",
                  "name": "Hindi Anime Primary",
                  "enabled": false,
                  "adapter": "hindi_anime_embed",
                  "baseUrl": "https://UPDATE-WITH-CURRENT-HINDI-ANIME-DOMAIN.tld",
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
                    url.contains("anime-list-mini.json") -> jsonResponse(chain.request(), 200, """[]""")
                    url.contains("desiflix.stremio-addons.net") -> jsonResponse(chain.request(), 200, """{"id":"org.desiflix","name":"DesiFlix","version":"1.4.0"}""")
                    url.contains("down.addon.org") -> jsonResponse(chain.request(), 503, """{"error":"down"}""")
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
        assertEquals(1, report.schemaVersion)
        assertEquals("cloudflare", report.activeDohPreset)

        val byId = report.items.associateBy { it.id }
        assertEquals(ProviderHealthItemStatus.HEALTHY, byId["dns_cloudflare"]?.status)
        assertEquals(ProviderHealthItemStatus.HEALTHY, byId["meta_cinemeta"]?.status)
        assertEquals(ProviderHealthItemStatus.HEALTHY, byId["meta_anilist"]?.status)
        assertEquals(ProviderHealthItemStatus.HEALTHY, byId["desiflix"]?.status)
        assertNotNull(byId["desiflix"]?.latencyMs)
        assertTrue(byId["desiflix"]?.detail?.contains("v1.4.0") == true)
        assertEquals(ProviderHealthItemStatus.OFFLINE, byId["offline_addon"]?.status)
        assertEquals(503, byId["offline_addon"]?.httpStatus)
        assertEquals(ProviderHealthItemStatus.DISABLED, byId["disabled_addon"]?.status)
        assertEquals(ProviderHealthItemStatus.NEEDS_DOMAIN, byId["custom_http_stream_addon"]?.status)
        assertEquals(ProviderHealthItemStatus.BLOCKED, byId["penguplay"]?.status)
        assertEquals(ProviderHealthItemStatus.NEEDS_DOMAIN, byId["hindi_anime_primary"]?.status)
        assertEquals(ProviderHealthCategory.ON_DEVICE_EXTRACTOR, byId["hindi_anime_primary"]?.category)
    }
}
