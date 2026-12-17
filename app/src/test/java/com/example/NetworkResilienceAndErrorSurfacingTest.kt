package com.example

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.AppContainer
import com.example.core.SecureSettingsStore
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadStatus
import com.example.data.download.OmniDownloadEngine
import com.example.data.local.OmniDatabase
import com.example.data.local.entity.OfflineDownloadEntity
import com.example.data.remote.ExponentialBackoffRetryInterceptor
import com.example.data.remote.NetworkModule
import com.example.data.remote.TmdbAuthInterceptor
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.jsplugin.JsPluginEngine
import com.example.data.remote.provider.jsplugin.JsPluginRepoEndpoint
import com.example.data.remote.provider.jsplugin.JsPluginRepository
import com.example.data.remote.provider.jsplugin.NuvioPluginDescriptor
import com.example.data.remote.provider.jsplugin.ScriptLoadResult
import com.example.domain.model.MediaSource
import com.example.ui.player.PlayerViewModel
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NetworkResilienceAndErrorSurfacingTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private lateinit var moshi: Moshi
    private val tempDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    }

    @After
    fun tearDown() {
        db.close()
        tempDirs.forEach { it.deleteRecursively() }
    }

    @Test
    fun `streamingHttpClient has zero retry interceptors and JsPluginRepository plus StreamProbeVerifier fail fast in 1 attempt`() =
        runBlocking {
            val networkModule = NetworkModule(SecureSettingsStore(context))
            assertFalse(networkModule.streamingHttpClient.retryOnConnectionFailure)
            assertTrue(
                "streamingHttpClient must contain zero ExponentialBackoffRetryInterceptor instances",
                networkModule.streamingHttpClient.interceptors.none { it is ExponentialBackoffRetryInterceptor },
            )
            assertTrue(networkModule.metadataHttpClient.retryOnConnectionFailure)
            assertTrue(
                "metadataHttpClient must include ExponentialBackoffRetryInterceptor",
                networkModule.metadataHttpClient.interceptors.any { it is ExponentialBackoffRetryInterceptor },
            )

            // Verify deriving from streamingHttpClient sends exactly 1 request on HTTP 429 (no hidden retries)
            val scriptRequestCount = AtomicInteger(0)
            val failFastClient = networkModule.streamingHttpClient.newBuilder()
                .addInterceptor { chain ->
                    scriptRequestCount.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body("rate limited".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                .build()

            val cacheDir = createTempDir("js_fail_fast")
            val repo = JsPluginRepository(
                cacheRootDir = cacheDir,
                baseHttpClient = failFastClient,
                repoEndpointsProvider = { emptyList() },
            )
            val descriptor = NuvioPluginDescriptor(
                id = "fast_fail",
                name = "FastFail",
                repoId = "repo",
                repoName = "Repo",
                repoManifestUrl = "https://cdn.example.org/manifest.json",
                scriptUrl = "https://cdn.example.org/plugins/fastfail.js",
            )
            val scriptRes = repo.loadScriptSourceDetailed(descriptor, forceRefresh = true)
            assertEquals(1, scriptRequestCount.get())
            assertTrue(scriptRes is ScriptLoadResult.Failed)
            assertEquals("HTTP 429", (scriptRes as ScriptLoadResult.Failed).errorMessage)

            // Verify HttpStreamProbeVerifier also sends only 1 GET on 503 using streamingHttpClient
            val probeCalls = AtomicInteger(0)
            val probeClient = networkModule.streamingHttpClient.newBuilder()
                .addInterceptor { chain ->
                    probeCalls.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(503)
                        .message("Service Unavailable")
                        .body("unavailable".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                .build()
            val verifier = HttpStreamProbeVerifier(baseHttpClient = probeClient)
            val probeResult = verifier.verify("https://cdn.example.org/stream/master.m3u8")
            assertTrue(probeResult is StreamProbeResult.Rejected)
            assertEquals(1, probeCalls.get())
        }

    @Test
    fun `TmdbAuthInterceptor uses live AtomicReference snapshots without runBlocking and SecureSettingsStore stays in sync`() =
        runBlocking {
            val testCrypto = object : com.example.core.SecretCrypto {
                override fun encrypt(plainText: String): String = "enc:$plainText"
                override fun decrypt(cipherPayload: String): String? =
                    cipherPayload.removePrefix("enc:").takeIf { cipherPayload.startsWith("enc:") }
            }
            val store = SecureSettingsStore(context, crypto = testCrypto)
            store.saveTmdbApiKey("initial-key-123")
            assertEquals("initial-key-123", store.getTmdbApiKeySnapshot())

            val keyRef = AtomicReference(store.getTmdbApiKeySnapshot())
            val proxyRef = AtomicReference("https://proxy1.example.org/tmdb")
            val capturedUrls = mutableListOf<String>()

            val client = OkHttpClient.Builder()
                .addInterceptor(
                    TmdbAuthInterceptor(
                        keyProvider = { keyRef.get() },
                        proxyBaseUrlProvider = { proxyRef.get() },
                    ),
                )
                .addInterceptor(
                    Interceptor { chain ->
                        capturedUrls += chain.request().url.toString()
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    },
                )
                .build()

            client.newCall(Request.Builder().url("https://api.themoviedb.org/3/movie/popular").build()).execute()
            assertTrue(capturedUrls[0].contains("api_key=initial-key-123"))

            // Clearing key + switching proxy updates snapshots immediately for subsequent requests
            store.clearTmdbApiKey()
            assertEquals(null, store.getTmdbApiKeySnapshot())
            keyRef.set(store.getTmdbApiKeySnapshot())
            proxyRef.set("https://proxy2.example.org/tmdb")

            client.newCall(Request.Builder().url("https://api.themoviedb.org/3/movie/popular").build()).execute()
            assertTrue(capturedUrls[1].startsWith("https://proxy2.example.org/tmdb/movie/popular"))
        }

    @Test
    fun `OmniDownloadEngine resolveHeadersForUri avoids Room on main thread and resolves synchronously on IO worker thread`() =
        runBlocking {
            val freshDb = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
                .build()
            try {
                val url = "https://cold-restart.example.org/video/ep1.m3u8"
                freshDb.offlineDownloadDao().upsert(
                    OfflineDownloadEntity(
                        downloadId = "cold_dl_1",
                        mediaId = "tt1375666",
                        mediaType = DownloadMediaType.MOVIE.name,
                        mediaSource = MediaSource.CINEMETA_MOVIE.name,
                        title = "Inception",
                        streamUrl = url,
                        mimeType = MimeTypes.APPLICATION_M3U8,
                        qualityLabel = "1080p",
                        audioLanguage = "English",
                        refererHeader = "https://ref.example.org/",
                        cookieHeader = "session=cold_ok",
                        customHeadersJson = """{"headers":{"X-Restart-Token":"worker-ok"}}""",
                        bytesDownloaded = 512L,
                        totalBytes = 1024L,
                        status = DownloadStatus.DOWNLOADING.name,
                        createdAt = 1000L,
                    ),
                )

                val engine = OmniDownloadEngine(
                    context = context,
                    offlineDownloadDao = freshDb.offlineDownloadDao(),
                    moshi = moshi,
                )
                delay(50)
                val uri = Uri.parse(url)

                // Main thread call must never throw Room main-thread IllegalStateException
                val mainResult = engine.resolveHeadersForUri(uri)
                assertTrue(mainResult.isEmpty() || mainResult["Cookie"] == "session=cold_ok")

                // Background Media3 worker thread queries Room synchronously without runBlocking
                val engine2 = OmniDownloadEngine(
                    context = context,
                    offlineDownloadDao = freshDb.offlineDownloadDao(),
                    moshi = moshi,
                )
                val executor = Executors.newSingleThreadExecutor()
                val workerHeaders = executor.submit<Map<String, String>> {
                    engine2.resolveHeadersForUri(uri)
                }.get()
                executor.shutdown()

                assertEquals("https://ref.example.org/", workerHeaders["Referer"])
                assertEquals("session=cold_ok", workerHeaders["Cookie"])
                assertEquals("worker-ok", workerHeaders["X-Restart-Token"])
            } finally {
                freshDb.close()
            }
        }

    @Test
    fun `JsPluginRepository surfaces endpoint errors, HTTP script failure codes, and rethrows CancellationException`() =
        runBlocking {
            val cacheDir = createTempDir("js_err_surface")
            val failingRepo = JsPluginRepository(
                cacheRootDir = cacheDir,
                baseHttpClient = OkHttpClient(),
                repoEndpointsProvider = { throw IllegalStateException("Remote config HTTP 502 Bad Gateway") },
            )
            val errSnapshot = failingRepo.loadCatalog(forceRefresh = true)
            assertEquals(1, errSnapshot.repositories.size)
            assertFalse(errSnapshot.repositories.first().isLoaded)
            assertEquals("Remote config HTTP 502 Bad Gateway", errSnapshot.repositories.first().errorMessage)

            // HTTP 403 on script fetch surfaces directly inside JsPluginEngine result
            val client403 = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val u = chain.request().url.toString()
                    if (u.endsWith("manifest.json")) {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(
                                """
                                {"name":"TestRepo","scrapers":[{"id":"p403","name":"Plugin403","filename":"p403.js","supportedTypes":["movie"],"enabled":true}]}
                                """.trimIndent().toResponseBody("application/json".toMediaType()),
                            )
                            .build()
                    } else {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(403)
                            .message("Forbidden")
                            .body("forbidden".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
                .build()

            val manifestUrl = "https://plugins.example.org/manifest.json"
            val scriptRepo = JsPluginRepository(
                cacheRootDir = createTempDir("js_403"),
                baseHttpClient = client403,
                repoEndpointsProvider = { listOf(JsPluginRepoEndpoint("test", manifestUrl)) },
            )
            val engine = JsPluginEngine(
                repository = scriptRepo,
                httpClient = client403,
            )
            val plugin = scriptRepo.getActivePlugins(forceRefresh = true).first()
            val exec = engine.executeSinglePlugin(
                plugin = plugin,
                tmdbId = "550",
                mediaType = "movie",
                season = null,
                episode = null,
                forceRefreshScript = true,
            )
            assertTrue(
                "Expected HTTP 403 reason in errorMessage, got: ${exec.errorMessage}",
                exec.errorMessage?.contains("HTTP 403") == true,
            )

            // CancellationException must not be swallowed by endpoint provider
            val cancellingRepo = JsPluginRepository(
                cacheRootDir = createTempDir("js_cancel"),
                baseHttpClient = OkHttpClient(),
                repoEndpointsProvider = { throw CancellationException("cancelled") },
            )
            var cancelledPropagated = false
            try {
                cancellingRepo.loadCatalog(forceRefresh = true)
            } catch (_: CancellationException) {
                cancelledPropagated = true
            }
            assertTrue(cancelledPropagated)
        }

    @Test
    fun `AppContainer collectWithRecovery recovers after transient failures and PlayerViewModel isDeviceOnline fails safe`() =
        runBlocking {
            val container = AppContainer(context)
            var attempt = 0
            val received = mutableListOf<Int>()

            val flakyFlow = flow {
                attempt++
                if (attempt == 1) {
                    throw IllegalStateException("Transient DataStore error")
                }
                emit(42)
                emit(99)
            }

            container.collectWithRecovery(
                tag = "testFlaky",
                flow = flakyFlow,
                retryDelayMs = 10L,
            ) { value ->
                received += value
            }

            assertEquals(2, attempt)
            assertEquals(listOf(42, 99), received)

            // CancellationException must propagate immediately
            var cancelCaught = false
            try {
                container.collectWithRecovery(
                    tag = "testCancel",
                    flow = flow<Int> { throw CancellationException("stop") },
                    retryDelayMs = 10L,
                ) {}
            } catch (_: CancellationException) {
                cancelCaught = true
            }
            assertTrue(cancelCaught)

            // PlayerViewModel.isDeviceOnline must return false (not silently true) when ConnectivityManager is unavailable/throws
            val nullCmContext = object : ContextWrapper(context) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
            }
            assertFalse(PlayerViewModel.isDeviceOnline(nullCmContext))

            // Validated online check still returns true when ConnectivityManager reports validated internet
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            val caps = ShadowNetworkCapabilities.newInstance()
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            shadowOf(cm).setNetworkCapabilities(network, caps)
            assertTrue(PlayerViewModel.isDeviceOnline(context))
        }

    private fun createTempDir(prefix: String): File {
        val dir = File(context.cacheDir, "${prefix}_${System.nanoTime()}").apply { mkdirs() }
        tempDirs += dir
        return dir
    }
}
