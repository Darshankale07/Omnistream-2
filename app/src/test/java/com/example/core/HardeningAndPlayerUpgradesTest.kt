package com.example.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.player.PlayerViewModel
import com.example.data.remote.BlockedSchemeException
import com.example.data.remote.ExponentialBackoffRetryInterceptor
import com.example.data.remote.HttpsOnlyInterceptor
import com.example.data.remote.NetworkSecurity
import com.example.ui.player.SubtitleColorOption
import com.example.ui.player.SubtitleSizeOption
import com.example.ui.player.SubtitleStyleApplier
import com.example.ui.player.SubtitleStylePreferences
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.TlsVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HardeningAndPlayerUpgradesTest {

    @Test
    fun `strict URI scheme blocking rejects javascript file data intent and http`() {
        val dangerous = listOf(
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "file:///etc/passwd",
            "data:text/html,<script>alert(1)</script>",
            "intent://scan/#Intent;scheme=zxing;end",
            "http://example.com/video.m3u8",
            "https://example.com/video.m3u8\r\nX-Injected: 1",
            "",
        )

        dangerous.forEach { uri ->
            assertFalse("Expected isSafeHttpsUrl=false for $uri", UrlSecurity.isSafeHttpsUrl(uri))
            assertNull("Expected sanitizeHttpsUrlOrNull=null for $uri", UrlSecurity.sanitizeHttpsUrlOrNull(uri))
            assertFalse("Expected isSafeMediaUriString=false for $uri", UrlSecurity.isSafeMediaUriString(uri))
        }

        assertTrue(UrlSecurity.isBlockedScheme("javascript:alert(1)"))
        assertTrue(UrlSecurity.isBlockedScheme("file:///storage/emulated/0/test.vtt"))
        assertTrue(UrlSecurity.isBlockedScheme("data:text/vtt;base64,V0VCVlRU"))
        assertTrue(UrlSecurity.isBlockedScheme("intent://host#Intent;end"))

        assertTrue(UrlSecurity.isSafeHttpsUrl("https://cdn.example.com/master.m3u8"))
        assertTrue(UrlSecurity.isSafeMediaUriString("https://cdn.example.com/master.m3u8"))
        assertTrue(UrlSecurity.isSafeMediaUriString("content://com.android.providers.downloads.documents/document/42"))
    }

    @Test
    fun `strict TLS connection spec allows only TLS 1_2 and TLS 1_3`() {
        val spec = NetworkSecurity.strictTlsConnectionSpec
        val tlsVersions = spec.tlsVersions.orEmpty().toSet()

        assertTrue(spec.isTls)
        assertEquals(setOf(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2), tlsVersions)
        assertFalse(tlsVersions.contains(TlsVersion.TLS_1_1))
        assertFalse(tlsVersions.contains(TlsVersion.TLS_1_0))
    }

    @Test
    fun `exponential backoff retries transient 503 and 429 and succeeds`() {
        val statusQueue = ArrayDeque(listOf(503, 429, 200))
        var requestCount = 0
        val delays = mutableListOf<Long>()

        val mockTransport = Interceptor { chain ->
            requestCount++
            val code = statusQueue.removeFirst()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_2)
                .code(code)
                .message("HTTP $code")
                .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                .build()
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(HttpsOnlyInterceptor())
            .addInterceptor(
                ExponentialBackoffRetryInterceptor(
                    maxRetries = 3,
                    initialDelayMs = 300L,
                    maxDelayMs = 2_400L,
                    sleeper = { delays.add(it) },
                ),
            )
            .addInterceptor(mockTransport)
            .build()

        val response = client.newCall(
            Request.Builder().url("https://anivexa-api.vercel.app/episodes/21").build(),
        ).execute()

        assertEquals(200, response.code)
        assertEquals(listOf(300L, 600L), delays)
        assertEquals(3, requestCount)
    }

    @Test
    fun `https only interceptor throws BlockedSchemeException without retrying`() {
        var requestCount = 0
        val delays = mutableListOf<Long>()

        val mockTransport = Interceptor { chain ->
            requestCount++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("ok".toResponseBody("text/plain".toMediaType()))
                .build()
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(HttpsOnlyInterceptor())
            .addInterceptor(
                ExponentialBackoffRetryInterceptor(
                    maxRetries = 3,
                    sleeper = { delays.add(it) },
                ),
            )
            .addInterceptor(mockTransport)
            .build()

        var caught: Exception? = null
        try {
            client.newCall(Request.Builder().url("http://insecure.example.com/cleartext").build()).execute()
        } catch (e: Exception) {
            caught = e
        }

        assertTrue("Expected BlockedSchemeException", caught is BlockedSchemeException)
        assertTrue("Should not retry blocked cleartext requests", delays.isEmpty())
        assertEquals(0, requestCount)
    }

    @Test
    fun `subtitle style preferences persist in DataStore and map to Media3 CaptionStyleCompat`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SecureSettingsStore(context)

        val desired = SubtitleStylePreferences(
            size = SubtitleSizeOption.LARGE,
            color = SubtitleColorOption.YELLOW,
        )
        store.saveSubtitleStyle(desired)

        val restored = store.getSubtitleStyle()
        assertEquals(SubtitleSizeOption.LARGE, restored.size)
        assertEquals(SubtitleColorOption.YELLOW, restored.color)

        val captionStyle = SubtitleStyleApplier.buildCaptionStyle(restored)
        assertEquals(SubtitleColorOption.YELLOW.argbColor, captionStyle.foregroundColor)
        assertEquals(22f, restored.size.textSizeSp, 0.01f)
    }

    @Test
    fun `skip intro constant advances exactly 85 seconds`() {
        assertEquals(85_000L, PlayerViewModel.SKIP_INTRO_DELTA_MS)
    }
}
