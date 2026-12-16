package com.example.anime

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemoteProviderConfigRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Test
    fun `fetches remote JSON config caches for 15 minutes in memory and DataStore and refreshes after TTL`() = runTest {
        var nowMs = 10_000_000L
        var fetchCount = 0
        var activeRepoUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json"

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                fetchCount++
                val json = """
                    {
                      "schemaVersion": 2,
                      "pluginRepositories": [
                        {
                          "id": "cb_providers",
                          "name": "CB Providers",
                          "enabled": true,
                          "priority": 1,
                          "manifestUrl": "$activeRepoUrl",
                          "fallbackUrl": "https://cdn.jsdelivr.net/gh/SA7ANI/cb-providers@main/manifest.json"
                        }
                      ],
                      "stremioAddons": [
                        {
                          "id": "webstreamr_mbg",
                          "name": "WebStreamr MBG",
                          "enabled": true,
                          "priority": 1,
                          "roles": ["stream"],
                          "manifestUrl": "https://87d6a6ef6b58-webstreamrmbg.baby-beamup.club/manifest.json"
                        }
                      ]
                    }
                """.trimIndent()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("remote_cfg_cache.preferences_pb") },
        )

        val repo = RemoteProviderConfigRepository(
            dataStore = dataStore,
            httpClient = mockClient,
            moshi = moshi,
            configUrl = "https://config.example.com/providers.json",
            clock = { nowMs },
        )

        // 1. Initial refresh fetches from network and populates memory + DataStore
        val first = repo.refreshIfStale()
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, first.source)
        assertEquals(2, first.schemaVersion)
        assertEquals(activeRepoUrl, first.pluginRepositories.first().baseUrl)
        assertEquals("https://cdn.jsdelivr.net/gh/SA7ANI/cb-providers@main/manifest.json", first.pluginRepositories.first().fallbackUrl)
        assertEquals(1, fetchCount)

        // 2. Call 10 minutes later returns cached repos with zero network hits
        nowMs += 10L * 60L * 1000L
        assertEquals(activeRepoUrl, repo.getPluginRepositoryEndpoints().first().baseUrl)
        assertEquals(1, fetchCount)

        // 3. After 15-minute TTL expires, silently refreshes from remote manifest
        nowMs += 6L * 60L * 1000L
        activeRepoUrl = "https://cdn.jsdelivr.net/gh/SA7ANI/cb-providers@v2/manifest.json"
        val refreshed = repo.refreshIfStale()
        assertEquals(activeRepoUrl, refreshed.pluginRepositories.first().baseUrl)
        assertEquals(2, fetchCount)
    }

    @Test
    fun `falls back immediately to compiled HTTPS defaults when remote fetch fails`() =
        runTest {
            val failingClient = OkHttpClient.Builder()
                .addInterceptor { throw IOException("Offline on first launch") }
                .build()

            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("remote_cfg_fallback.preferences_pb") },
            )

            val repo = RemoteProviderConfigRepository(
                dataStore = dataStore,
                httpClient = failingClient,
                moshi = moshi,
                configUrl = "https://config.example.com/providers.json",
                defaultTmdbProxyUrl = "https://compiled-default.tmdb.example",
            )

            val resolved = repo.refreshIfStale()
            assertEquals(ProviderConfigSource.COMPILED_DEFAULT, resolved.source)
            assertEquals("https://compiled-default.tmdb.example", resolved.tmdbProxyBaseUrl)
            assertTrue(resolved.pluginRepositories.any { it.id == "cb_providers" })
            assertTrue(resolved.stremioAddons.any { it.id == "webstreamr_mbg" })
        }

    @Test
    fun `developer override takes precedence over remote config and reverts cleanly when cleared`() = runTest {
        var devTmdbProxy: String? = "https://dev-override.tmdb.example"
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val json = """
                    {
                      "schemaVersion": 2,
                      "tmdbProxy": { "baseUrl": "https://remote.tmdb.example" },
                      "pluginRepositories": [
                        { "id": "cb_providers", "enabled": true, "manifestUrl": "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json" }
                      ]
                    }
                """.trimIndent()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("remote_cfg_override.preferences_pb") },
        )

        val repo = RemoteProviderConfigRepository(
            dataStore = dataStore,
            httpClient = mockClient,
            moshi = moshi,
            developerTmdbProxyOverride = { devTmdbProxy },
            configUrl = "https://config.example.com/providers.json",
            defaultTmdbProxyUrl = "https://compiled-default.tmdb.example",
        )

        val withOverride = repo.refreshIfStale()
        assertEquals(ProviderConfigSource.DEVELOPER_OVERRIDE, withOverride.source)
        assertEquals("https://dev-override.tmdb.example", repo.getTmdbProxyBaseUrl())

        // Reset developer override -> reverts seamlessly to cached Remote Config
        devTmdbProxy = null
        val afterReset = repo.getResolvedConfig()
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, afterReset.source)
        assertEquals("https://remote.tmdb.example", afterReset.tmdbProxyBaseUrl)
    }
}
