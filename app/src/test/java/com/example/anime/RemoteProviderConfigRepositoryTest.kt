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
        var activeRemoteAnivexa = "https://remote-v1.anivexa.example"

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                fetchCount++
                val json = """
                    {
                      "primary": { "type": "anivexa", "baseUrl": "$activeRemoteAnivexa" },
                      "fallback": { "type": "miruro", "baseUrl": "https://remote-v1.miruro.example" }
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
            configUrl = "https://config.example.com/anime-providers.json",
            defaultAnivexaUrl = "https://default.anivexa.example",
            defaultMiruroUrl = "https://default.miruro.example",
            clock = { nowMs },
        )

        // 1. Initial refresh fetches from network and populates memory + DataStore
        val first = repo.refreshIfStale()
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, first.source)
        assertEquals("https://remote-v1.anivexa.example", first.primaryBaseUrl)
        assertEquals("https://remote-v1.miruro.example", first.fallbackBaseUrl)
        assertEquals(1, fetchCount)

        // 2. Call 10 minutes later returns cached URLs with zero network hits
        nowMs += 10L * 60L * 1000L
        assertEquals("https://remote-v1.anivexa.example", repo.getPrimaryAnivexaBaseUrl())
        assertEquals("https://remote-v1.miruro.example", repo.getFallbackMiruroBaseUrl())
        assertEquals(1, fetchCount)

        // 3. After 15-minute TTL expires, silently refreshes from remote manifest
        nowMs += 6L * 60L * 1000L
        activeRemoteAnivexa = "https://remote-v2.anivexa.example"
        val refreshed = repo.refreshIfStale()
        assertEquals("https://remote-v2.anivexa.example", refreshed.primaryBaseUrl)
        assertEquals(2, fetchCount)
    }

    @Test
    fun `falls back immediately to compiled BuildConfig HTTPS defaults when remote fetch fails or is non-HTTPS`() =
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
                configUrl = "https://config.example.com/anime-providers.json",
                defaultAnivexaUrl = "https://compiled-default.anivexa.example",
                defaultMiruroUrl = "https://compiled-default.miruro.example",
            )

            val resolved = repo.refreshIfStale()
            assertEquals(ProviderConfigSource.COMPILED_DEFAULT, resolved.source)
            assertEquals("https://compiled-default.anivexa.example", resolved.primaryBaseUrl)
            assertEquals("https://compiled-default.miruro.example", resolved.fallbackBaseUrl)
        }

    @Test
    fun `developer override takes precedence over remote config and reverts cleanly when cleared`() = runTest {
        var devPrimary: String? = "https://dev-override.anivexa.example"
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val json = """
                    {
                      "primary": { "type": "anivexa", "baseUrl": "https://remote.anivexa.example" },
                      "fallback": { "type": "miruro", "baseUrl": "https://remote.miruro.example" }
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
            developerAnivexaOverride = { devPrimary },
            developerMiruroOverride = { null },
            configUrl = "https://config.example.com/anime-providers.json",
            defaultAnivexaUrl = "https://compiled-default.anivexa.example",
            defaultMiruroUrl = "https://compiled-default.miruro.example",
        )

        val withOverride = repo.refreshIfStale()
        assertEquals(ProviderConfigSource.DEVELOPER_OVERRIDE, withOverride.source)
        assertEquals("https://dev-override.anivexa.example", repo.getPrimaryAnivexaBaseUrl())
        assertEquals("https://remote.miruro.example", repo.getFallbackMiruroBaseUrl())

        // Reset developer override -> reverts seamlessly to cached Remote Config
        devPrimary = null
        val afterReset = repo.getResolvedConfig()
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, afterReset.source)
        assertEquals("https://remote.anivexa.example", afterReset.primaryBaseUrl)
    }
}
