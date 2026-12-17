package com.example.data.remote

import com.example.BuildConfig
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.core.SecureSettingsStore
import com.example.core.UrlSecurity
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.CinemetaApi
import com.example.data.remote.api.ImdbSuggestionApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.api.TvMazeApi
import com.example.data.remote.dto.FlexibleStringAdapter
import com.example.data.remote.dto.FlexibleStringListAdapter
import com.example.debug.DebugNetworkInterceptors
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.TlsVersion
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * TLS and transport hardening configuration for all OmniStream network clients.
 */
object NetworkSecurity {
    val strictTlsConnectionSpec: ConnectionSpec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
        .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
        .build()
}

class BlockedSchemeException(message: String) : IOException(message)

/**
 * Blocks any outbound HTTP cleartext or disallowed URI scheme at the OkHttp layer.
 */
class HttpsOnlyInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val rawUrl = request.url.toString()
        if (!request.url.isHttps || !UrlSecurity.isSafeHttpsUrl(rawUrl)) {
            throw BlockedSchemeException("Blocked non-HTTPS or disallowed URI scheme for ${request.url.host}")
        }
        return chain.proceed(request)
    }
}

/**
 * Exponential-backoff retry interceptor for transient network failures and 429/5xx responses
 * on idempotent requests (GET/HEAD and read-only AniList GraphQL queries).
 */
class ExponentialBackoffRetryInterceptor(
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS,
    private val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
    private val sleeper: (Long) -> Unit = { ms -> Thread.sleep(ms) },
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!isRetryableRequest(request)) {
            return chain.proceed(request)
        }

        var attempt = 0
        var lastException: IOException? = null
        while (attempt <= maxRetries) {
            try {
                val response = chain.proceed(request)
                if (response.code !in RETRYABLE_HTTP_CODES || attempt == maxRetries) {
                    return response
                }
                val retryAfterDelayMs = parseRetryAfterMs(response.header("Retry-After"))
                response.close()
                val delayMs = computeBackoffMs(attempt, retryAfterDelayMs)
                if (delayMs > 0L) sleeper(delayMs)
            } catch (io: IOException) {
                if (io is MissingTmdbKeyException || io is BlockedSchemeException) {
                    throw io
                }
                lastException = io
                if (attempt == maxRetries) {
                    throw io
                }
                val delayMs = computeBackoffMs(attempt, retryAfterMs = null)
                if (delayMs > 0L) sleeper(delayMs)
            }
            attempt++
        }
        throw lastException ?: IOException("Request failed after $maxRetries retries")
    }

    private fun isRetryableRequest(request: Request): Boolean {
        val method = request.method.uppercase()
        if (method == "GET" || method == "HEAD") return true
        // AniList GraphQL endpoint uses POST for read-only catalog/detail queries.
        return method == "POST" && request.url.host.equals("graphql.anilist.co", ignoreCase = true)
    }

    private fun computeBackoffMs(attempt: Int, retryAfterMs: Long?): Long {
        val exponential = min(initialDelayMs * (1L shl attempt.coerceAtMost(6)), maxDelayMs)
        return if (retryAfterMs != null && retryAfterMs > 0L) {
            min(retryAfterMs, maxDelayMs)
        } else {
            exponential
        }
    }

    private fun parseRetryAfterMs(headerValue: String?): Long? {
        val seconds = headerValue?.trim()?.toLongOrNull() ?: return null
        return if (seconds > 0L) seconds * 1_000L else null
    }

    companion object {
        const val DEFAULT_MAX_RETRIES = 3
        const val DEFAULT_INITIAL_DELAY_MS = 300L
        const val DEFAULT_MAX_DELAY_MS = 2_400L
        val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
    }
}

/**
 * Zero-config TMDB routing & authentication interceptor:
 * - Always enforces include_adult=false.
 * - If an optional developer TMDB API key is configured in Settings -> Advanced (Developer),
 *   authenticates directly against api.themoviedb.org/3 with api_key or Bearer JWT.
 * - Otherwise routes transparently to the HTTPS TMDB proxy endpoint (which injects the TMDB key server-side).
 */
class TmdbAuthInterceptor(
    private val keyProvider: () -> String?,
    private val proxyBaseUrlProvider: () -> String? = { BuildConfig.TMDB_PROXY_DEFAULT_URL },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val key = keyProvider()?.trim().orEmpty()

        if (key.isNotEmpty()) {
            val urlBuilder = original.url.newBuilder()
                .setQueryParameter("include_adult", "false")
            val requestBuilder = original.newBuilder()
            if (isBearerToken(key)) {
                requestBuilder.header("Authorization", "Bearer $key")
            } else {
                urlBuilder.setQueryParameter("api_key", key)
            }
            return chain.proceed(requestBuilder.url(urlBuilder.build()).build())
        }

        val safeProxyBase = UrlSecurity.sanitizeHttpsUrlOrNull(
            proxyBaseUrlProvider(),
        )?.trimEnd('/')
        val proxyHttpUrl = safeProxyBase?.toHttpUrlOrNull()
            ?: throw MissingTmdbKeyException()

        val relativePath = original.url.encodedPath
            .removePrefix("/3/")
            .removePrefix("/3")
            .trimStart('/')

        val rewrittenUrlBuilder = proxyHttpUrl.newBuilder()
        if (relativePath.isNotEmpty()) {
            rewrittenUrlBuilder.addEncodedPathSegments(relativePath)
        }
        for (i in 0 until original.url.querySize) {
            val name = original.url.queryParameterName(i)
            val value = original.url.queryParameterValue(i)
            if (name != "api_key") {
                rewrittenUrlBuilder.addQueryParameter(name, value)
            }
        }
        rewrittenUrlBuilder.setQueryParameter("include_adult", "false")

        val rewrittenRequest = original.newBuilder()
            .url(rewrittenUrlBuilder.build())
            .build()

        return chain.proceed(rewrittenRequest)
    }

    private fun isBearerToken(key: String): Boolean =
        key.startsWith("eyJ") || key.length > 48
}

class MissingTmdbKeyException : IOException("TMDB API key or proxy is not configured")

class NetworkModule(
    settingsStore: SecureSettingsStore,
    tmdbKeyProvider: () -> String? = { settingsStore.getTmdbApiKeySnapshot() },
    tmdbProxyBaseUrlProvider: () -> String? = {
        settingsStore.getTmdbProxyBaseUrlOverrideSnapshot() ?: BuildConfig.TMDB_PROXY_DEFAULT_URL
    },
    initialDohProvider: DohProviderOption = DohProviderOption.CLOUDFLARE,
) {
    val dnsResolver: DynamicSafeFallbackDns = DynamicSafeFallbackDns(initialOption = initialDohProvider)

    val moshi: Moshi = Moshi.Builder()
        .add(FlexibleStringAdapter())
        .add(FlexibleStringListAdapter())
        .addLast(KotlinJsonAdapterFactory())
        .build()

    /**
     * Clean, fail-fast HTTP client builder with TLS 1.2/1.3, DoH, and HTTPS-only enforcement.
     * Deliberately excludes [ExponentialBackoffRetryInterceptor] and connection retries so
     * stream probing, Media3 playback/downloads, JS plugins, and diagnostics never stall behind
     * hidden retry loops.
     */
    private fun coreClientBuilder(): OkHttpClient.Builder {
        val builder = OkHttpClient.Builder()
            .connectionSpecs(listOf(NetworkSecurity.strictTlsConnectionSpec))
            .dns(dnsResolver)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .addInterceptor(HttpsOnlyInterceptor())

        return DebugNetworkInterceptors.attachDebugLogging(builder)
    }

    /**
     * Opt-in resilient client builder for idempotent metadata, catalog, subtitle, and config requests.
     */
    private fun metadataClientBuilder(): OkHttpClient.Builder = coreClientBuilder()
        .retryOnConnectionFailure(true)
        .addInterceptor(ExponentialBackoffRetryInterceptor())

    val streamingHttpClient: OkHttpClient = coreClientBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    val metadataHttpClient: OkHttpClient = metadataClientBuilder()
        .build()

    private val tmdbClient: OkHttpClient = metadataClientBuilder()
        .addInterceptor(
            TmdbAuthInterceptor(
                keyProvider = tmdbKeyProvider,
                proxyBaseUrlProvider = tmdbProxyBaseUrlProvider,
            ),
        )
        .build()

    val tmdbApi: TmdbApi = Retrofit.Builder()
        .baseUrl("https://api.themoviedb.org/3/")
        .client(tmdbClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(TmdbApi::class.java)

    val tvMazeApi: TvMazeApi = Retrofit.Builder()
        .baseUrl("https://api.tvmaze.com/")
        .client(metadataHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(TvMazeApi::class.java)

    val archiveApi: ArchiveApi = Retrofit.Builder()
        .baseUrl("https://archive.org/")
        .client(metadataHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(ArchiveApi::class.java)

    val iptvApi: IptvApi = Retrofit.Builder()
        .baseUrl("https://iptv-org.github.io/api/")
        .client(metadataHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(IptvApi::class.java)

    val aniListApi: AniListGraphQlApi = Retrofit.Builder()
        .baseUrl("https://graphql.anilist.co/")
        .client(metadataHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(AniListGraphQlApi::class.java)

    val cinemetaApi: CinemetaApi = Retrofit.Builder()
        .baseUrl("https://v3-cinemeta.strem.io/")
        .client(metadataHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(CinemetaApi::class.java)

    val cinemetaLiveApi: CinemetaApi = Retrofit.Builder()
        .baseUrl("https://cinemeta-live.strem.io/")
        .client(metadataHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(CinemetaApi::class.java)

    val imdbSuggestionApi: ImdbSuggestionApi = Retrofit.Builder()
        .baseUrl("https://v3.sg.media-imdb.com/")
        .client(metadataHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(ImdbSuggestionApi::class.java)
}
