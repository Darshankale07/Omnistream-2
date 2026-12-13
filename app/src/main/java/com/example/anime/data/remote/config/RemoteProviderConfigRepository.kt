package com.example.anime.data.remote.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.provider.StreamContentFilter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

private val Context.remoteProviderConfigDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "omnistream_remote_provider_config",
)

enum class ProviderConfigSource {
    DEVELOPER_OVERRIDE,
    REMOTE_CONFIG,
    COMPILED_DEFAULT,
}

data class ResolvedProviderEndpoint(
    val id: String,
    val type: String,
    val baseUrl: String,
)

data class ResolvedProviderConfig(
    val primaryType: String = "anivexa",
    val primaryBaseUrl: String,
    val fallbackType: String = "miruro",
    val fallbackBaseUrl: String,
    val tmdbProxyBaseUrl: String = BuildConfig.TMDB_PROXY_DEFAULT_URL,
    val moviesAndTvPrimaryType: String = "media_hls",
    val moviesAndTvPrimaryBaseUrl: String? = BuildConfig.MEDIA_STREAM_DEFAULT_URL.takeIf { it.isNotBlank() },
    val enrichmentProxyBaseUrl: String? = BuildConfig.ENRICHMENT_PROXY_DEFAULT_URL.takeIf { it.isNotBlank() },
    val animeProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val movieTvProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val movieBoxProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val stremioAddons: List<ResolvedProviderEndpoint> = emptyList(),
    val subtitleProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val source: ProviderConfigSource,
)

data class RemoteProviderEndpointDto(
    val id: String? = null,
    val type: String? = null,
    val baseUrl: String? = null,
    val manifestUrl: String? = null,
    val url: String? = null,
)

data class RemoteMoviesAndTvConfigDto(
    val primary: RemoteProviderEndpointDto? = null,
    val fallback: RemoteProviderEndpointDto? = null,
    val movieBoxProviders: List<Any>? = null,
    val stremioAddons: List<Any>? = null,
)

data class RemoteProviderConfigDto(
    val primary: RemoteProviderEndpointDto? = null,
    val fallback: RemoteProviderEndpointDto? = null,
    val anivexa: String? = null,
    val anivexaUrl: String? = null,
    val animeProviders: List<Any>? = null,
    val movieTvProviders: List<Any>? = null,
    val movieBoxProviders: List<Any>? = null,
    val stremioAddons: List<Any>? = null,
    val subtitleProviders: List<Any>? = null,
    val tmdbProxy: RemoteProviderEndpointDto? = null,
    val moviesAndTv: RemoteMoviesAndTvConfigDto? = null,
    val enrichmentProxy: RemoteProviderEndpointDto? = null,
)

/**
 * Zero-config remote provider endpoint resolver for Anime, Movies/TV Stream Servers, Subtitles,
 * optional TMDB Proxy, and optional Enrichment Proxy.
 *
 * Resolution priority:
 * 1. Optional Developer Override configured under Settings -> Advanced (Developer)
 * 2. Remote HTTPS JSON manifest fetched from [configUrl] and cached in DataStore for 6 hours
 * 3. Compiled HTTPS fallback defaults
 */
class RemoteProviderConfigRepository(
    private val dataStore: DataStore<Preferences>,
    private val httpClient: OkHttpClient,
    moshi: Moshi,
    private val developerAnivexaOverride: suspend () -> String? = { null },
    private val developerMiruroOverride: suspend () -> String? = { null },
    private val developerTmdbProxyOverride: suspend () -> String? = { null },
    private val developerMoviesAndTvOverride: suspend () -> String? = { null },
    private val developerEnrichmentProxyOverride: suspend () -> String? = { null },
    private val developerStremioAddonsProvider: suspend () -> List<String> = { emptyList() },
    private val configUrl: String = BuildConfig.PROVIDERS_CONFIG_URL,
    private val defaultAnivexaUrl: String = BuildConfig.ANIVEXA_DEFAULT_URL,
    private val defaultMiruroUrl: String = BuildConfig.MIRURO_DEFAULT_URL,
    private val defaultTmdbProxyUrl: String = BuildConfig.TMDB_PROXY_DEFAULT_URL,
    private val defaultMoviesAndTvUrl: String = BuildConfig.MEDIA_STREAM_DEFAULT_URL,
    private val defaultEnrichmentProxyUrl: String = BuildConfig.ENRICHMENT_PROXY_DEFAULT_URL,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        httpClient: OkHttpClient,
        moshi: Moshi,
        developerAnivexaOverride: suspend () -> String?,
        developerMiruroOverride: suspend () -> String?,
        developerTmdbProxyOverride: suspend () -> String? = { null },
        developerMoviesAndTvOverride: suspend () -> String? = { null },
        developerEnrichmentProxyOverride: suspend () -> String? = { null },
        developerStremioAddonsProvider: suspend () -> List<String> = { emptyList() },
    ) : this(
        dataStore = context.applicationContext.remoteProviderConfigDataStore,
        httpClient = httpClient,
        moshi = moshi,
        developerAnivexaOverride = developerAnivexaOverride,
        developerMiruroOverride = developerMiruroOverride,
        developerTmdbProxyOverride = developerTmdbProxyOverride,
        developerMoviesAndTvOverride = developerMoviesAndTvOverride,
        developerEnrichmentProxyOverride = developerEnrichmentProxyOverride,
        developerStremioAddonsProvider = developerStremioAddonsProvider,
    )

    private val configAdapter = moshi.adapter(RemoteProviderConfigDto::class.java)
    private val endpointListType = Types.newParameterizedType(List::class.java, RemoteProviderEndpointDto::class.java)
    private val endpointListAdapter = moshi.adapter<List<RemoteProviderEndpointDto>>(endpointListType)

    suspend fun refreshIfStale(forceRefresh: Boolean = false): ResolvedProviderConfig =
        withContext(Dispatchers.IO) {
            val now = clock()
            val prefs = dataStore.data.first()
            val fetchedAt = prefs[KEY_FETCHED_AT_MS] ?: 0L
            val hasFreshCache = hasAnyCachedValue(prefs) && (now - fetchedAt) in 0 until cacheTtlMs

            if (!forceRefresh && hasFreshCache) {
                return@withContext resolveEffectiveConfig(prefs)
            }

            val fetched = fetchRemoteConfigFromNetwork()
            if (fetched != null) {
                persistRemoteConfig(fetched, now)
            }

            resolveEffectiveConfig(dataStore.data.first())
        }

    suspend fun getResolvedConfig(): ResolvedProviderConfig = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        resolveEffectiveConfig(prefs)
    }

    suspend fun getPrimaryAnivexaBaseUrl(): String {
        val devOverride = UrlSecurity.sanitizeHttpsUrlOrNull(developerAnivexaOverride())?.trimEnd('/')
        if (devOverride != null) return devOverride

        val resolved = refreshIfStale(forceRefresh = false)
        return resolved.primaryBaseUrl
    }

    suspend fun getFallbackMiruroBaseUrl(): String {
        val devOverride = UrlSecurity.sanitizeHttpsUrlOrNull(developerMiruroOverride())?.trimEnd('/')
        if (devOverride != null) return devOverride

        val resolved = refreshIfStale(forceRefresh = false)
        return resolved.fallbackBaseUrl
    }

    suspend fun getTmdbProxyBaseUrl(): String {
        val devOverride = UrlSecurity.sanitizeHttpsUrlOrNull(developerTmdbProxyOverride())?.trimEnd('/')
        if (devOverride != null) return devOverride

        val resolved = getResolvedConfig()
        return resolved.tmdbProxyBaseUrl
    }

    suspend fun getMoviesAndTvPrimaryBaseUrl(): String? {
        val devOverride = UrlSecurity.sanitizeHttpsUrlOrNull(developerMoviesAndTvOverride())?.trimEnd('/')
        if (devOverride != null) return devOverride

        val resolved = refreshIfStale(forceRefresh = false)
        return resolved.moviesAndTvPrimaryBaseUrl
    }

    suspend fun getMovieTvProviderEndpoints(): List<ResolvedProviderEndpoint> {
        val resolved = refreshIfStale(forceRefresh = false)
        return resolved.movieTvProviders
    }

    suspend fun getMovieBoxProviderEndpoints(): List<ResolvedProviderEndpoint> {
        val resolved = refreshIfStale(forceRefresh = false)
        return resolved.movieBoxProviders
    }

    suspend fun getStremioAddonEndpoints(): List<ResolvedProviderEndpoint> {
        val resolved = refreshIfStale(forceRefresh = false)
        return resolved.stremioAddons
    }

    suspend fun getAnimeProviderEndpoints(): List<ResolvedProviderEndpoint> {
        val resolved = refreshIfStale(forceRefresh = false)
        return resolved.animeProviders
    }

    suspend fun getEnrichmentProxyBaseUrl(): String? {
        val devOverride = UrlSecurity.sanitizeHttpsUrlOrNull(developerEnrichmentProxyOverride())?.trimEnd('/')
        if (devOverride != null) return devOverride

        val resolved = getResolvedConfig()
        return resolved.enrichmentProxyBaseUrl
    }

    suspend fun clearCachedRemoteConfig() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs.remove(KEY_PRIMARY_URL)
            prefs.remove(KEY_PRIMARY_TYPE)
            prefs.remove(KEY_FALLBACK_URL)
            prefs.remove(KEY_FALLBACK_TYPE)
            prefs.remove(KEY_TMDB_PROXY_URL)
            prefs.remove(KEY_MOVIES_TV_PRIMARY_URL)
            prefs.remove(KEY_MOVIES_TV_PRIMARY_TYPE)
            prefs.remove(KEY_ENRICHMENT_PROXY_URL)
            prefs.remove(KEY_ANIME_PROVIDERS_JSON)
            prefs.remove(KEY_MOVIE_TV_PROVIDERS_JSON)
            prefs.remove(KEY_MOVIEBOX_PROVIDERS_JSON)
            prefs.remove(KEY_STREMIO_ADDONS_JSON)
            prefs.remove(KEY_SUBTITLE_PROVIDERS_JSON)
            prefs.remove(KEY_FETCHED_AT_MS)
        }
    }

    private fun hasAnyCachedValue(prefs: Preferences): Boolean =
        UrlSecurity.sanitizeHttpsUrlOrNull(prefs[KEY_PRIMARY_URL]) != null ||
            UrlSecurity.sanitizeHttpsUrlOrNull(prefs[KEY_FALLBACK_URL]) != null ||
            UrlSecurity.sanitizeHttpsUrlOrNull(prefs[KEY_TMDB_PROXY_URL]) != null ||
            UrlSecurity.sanitizeHttpsUrlOrNull(prefs[KEY_MOVIES_TV_PRIMARY_URL]) != null ||
            UrlSecurity.sanitizeHttpsUrlOrNull(prefs[KEY_ENRICHMENT_PROXY_URL]) != null ||
            !prefs[KEY_ANIME_PROVIDERS_JSON].isNullOrBlank() ||
            !prefs[KEY_MOVIE_TV_PROVIDERS_JSON].isNullOrBlank() ||
            !prefs[KEY_MOVIEBOX_PROVIDERS_JSON].isNullOrBlank() ||
            !prefs[KEY_STREMIO_ADDONS_JSON].isNullOrBlank()

    private suspend fun persistRemoteConfig(fetched: RemoteProviderConfigDto, now: Long) {
        val sanitizedAnimeList = sanitizeFlexibleEndpoints(fetched.animeProviders, defaultType = "anivexa")
        val sanitizedMovieTvList = sanitizeFlexibleEndpoints(fetched.movieTvProviders, defaultType = "media_hls")
        val rawMovieBox = (fetched.moviesAndTv?.movieBoxProviders.orEmpty() + fetched.movieBoxProviders.orEmpty())
        val sanitizedMovieBoxList = sanitizeFlexibleEndpoints(rawMovieBox, defaultType = "moviebox")
        val rawStremio = (fetched.moviesAndTv?.stremioAddons.orEmpty() + fetched.stremioAddons.orEmpty())
        val sanitizedStremioList = sanitizeFlexibleEndpoints(rawStremio, defaultType = "stremio")
        val sanitizedSubList = sanitizeFlexibleEndpoints(fetched.subtitleProviders, defaultType = "subtitles")

        val safePrimary = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
            fetched.primary?.baseUrl
                ?: fetched.primary?.url
                ?: fetched.anivexa
                ?: fetched.anivexaUrl
                ?: sanitizedAnimeList.firstOrNull()?.baseUrl,
        )?.trimEnd('/')
        val safeFallback = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
            fetched.fallback?.baseUrl
                ?: fetched.fallback?.url
                ?: sanitizedAnimeList.getOrNull(1)?.baseUrl,
        )?.trimEnd('/')
        val safeTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
            fetched.tmdbProxy?.baseUrl ?: fetched.tmdbProxy?.url,
        )?.trimEnd('/')
        val safeMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
            fetched.moviesAndTv?.primary?.baseUrl
                ?: fetched.moviesAndTv?.primary?.url
                ?: sanitizedMovieTvList.firstOrNull()?.baseUrl,
        )?.trimEnd('/')
        val safeEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
            fetched.enrichmentProxy?.baseUrl ?: fetched.enrichmentProxy?.url,
        )?.trimEnd('/')

        val anyValid = safePrimary != null ||
            safeFallback != null ||
            safeTmdbProxy != null ||
            safeMoviesTv != null ||
            safeEnrichment != null ||
            sanitizedAnimeList.isNotEmpty() ||
            sanitizedMovieTvList.isNotEmpty() ||
            sanitizedMovieBoxList.isNotEmpty() ||
            sanitizedStremioList.isNotEmpty() ||
            sanitizedSubList.isNotEmpty()

        if (!anyValid) return

        dataStore.edit { mutable ->
            if (safePrimary != null) {
                mutable[KEY_PRIMARY_URL] = safePrimary
                mutable[KEY_PRIMARY_TYPE] = (fetched.primary?.type ?: sanitizedAnimeList.firstOrNull()?.type)
                    ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "anivexa"
            }
            if (safeFallback != null) {
                mutable[KEY_FALLBACK_URL] = safeFallback
                mutable[KEY_FALLBACK_TYPE] = (fetched.fallback?.type ?: sanitizedAnimeList.getOrNull(1)?.type)
                    ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "miruro"
            }
            if (safeTmdbProxy != null) {
                mutable[KEY_TMDB_PROXY_URL] = safeTmdbProxy
            }
            if (safeMoviesTv != null) {
                mutable[KEY_MOVIES_TV_PRIMARY_URL] = safeMoviesTv
                mutable[KEY_MOVIES_TV_PRIMARY_TYPE] = (fetched.moviesAndTv?.primary?.type ?: sanitizedMovieTvList.firstOrNull()?.type)
                    ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "media_hls"
            }
            if (safeEnrichment != null) {
                mutable[KEY_ENRICHMENT_PROXY_URL] = safeEnrichment
            }
            if (sanitizedAnimeList.isNotEmpty()) {
                mutable[KEY_ANIME_PROVIDERS_JSON] = endpointListAdapter.toJson(sanitizedAnimeList)
            }
            if (sanitizedMovieTvList.isNotEmpty()) {
                mutable[KEY_MOVIE_TV_PROVIDERS_JSON] = endpointListAdapter.toJson(sanitizedMovieTvList)
            }
            if (sanitizedMovieBoxList.isNotEmpty()) {
                mutable[KEY_MOVIEBOX_PROVIDERS_JSON] = endpointListAdapter.toJson(sanitizedMovieBoxList)
            }
            if (sanitizedStremioList.isNotEmpty()) {
                mutable[KEY_STREMIO_ADDONS_JSON] = endpointListAdapter.toJson(sanitizedStremioList)
            }
            if (sanitizedSubList.isNotEmpty()) {
                mutable[KEY_SUBTITLE_PROVIDERS_JSON] = endpointListAdapter.toJson(sanitizedSubList)
            }
            mutable[KEY_FETCHED_AT_MS] = now
        }
    }

    private suspend fun resolveEffectiveConfig(prefs: Preferences): ResolvedProviderConfig {
        val devAnivexa = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerAnivexaOverride())?.trimEnd('/')
        val devMiruro = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMiruroOverride())?.trimEnd('/')
        val devTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerTmdbProxyOverride())?.trimEnd('/')
        val devMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMoviesAndTvOverride())?.trimEnd('/')
        val devEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerEnrichmentProxyOverride())?.trimEnd('/')

        val cachedPrimary = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_PRIMARY_URL])?.trimEnd('/')
        val cachedFallback = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_FALLBACK_URL])?.trimEnd('/')
        val cachedPrimaryType = prefs[KEY_PRIMARY_TYPE] ?: "anivexa"
        val cachedFallbackType = prefs[KEY_FALLBACK_TYPE] ?: "miruro"
        val cachedTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_TMDB_PROXY_URL])?.trimEnd('/')
        val cachedMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_MOVIES_TV_PRIMARY_URL])?.trimEnd('/')
        val cachedMoviesTvType = prefs[KEY_MOVIES_TV_PRIMARY_TYPE] ?: "media_hls"
        val cachedEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_ENRICHMENT_PROXY_URL])?.trimEnd('/')

        val compiledPrimary = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultAnivexaUrl)?.trimEnd('/')
            ?: DEFAULT_ANIVEXA_BASE_URL
        val compiledFallback = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultMiruroUrl)?.trimEnd('/')
            .orEmpty()
        val compiledTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultTmdbProxyUrl)?.trimEnd('/').orEmpty()
        val compiledMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultMoviesAndTvUrl)?.trimEnd('/')
        val compiledEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultEnrichmentProxyUrl)?.trimEnd('/')

        val effectivePrimary = devAnivexa ?: cachedPrimary ?: compiledPrimary
        val effectiveFallback = devMiruro ?: cachedFallback ?: compiledFallback
        val effectiveMoviesTv = devMoviesTv ?: cachedMoviesTv ?: compiledMoviesTv

        val cachedAnimeList = parseCachedEndpoints(prefs[KEY_ANIME_PROVIDERS_JSON], defaultType = "anivexa")
        val animeEndpoints = buildList {
            if (effectivePrimary.isNotBlank()) {
                add(ResolvedProviderEndpoint(id = cachedPrimaryType, type = cachedPrimaryType, baseUrl = effectivePrimary))
            }
            if (effectiveFallback.isNotBlank()) {
                add(ResolvedProviderEndpoint(id = cachedFallbackType, type = cachedFallbackType, baseUrl = effectiveFallback))
            }
            cachedAnimeList.forEach { ep ->
                if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(ep)
                }
            }
        }

        val cachedMovieTvList = parseCachedEndpoints(prefs[KEY_MOVIE_TV_PROVIDERS_JSON], defaultType = "media_hls")
        val cachedMovieBoxList = parseCachedEndpoints(prefs[KEY_MOVIEBOX_PROVIDERS_JSON], defaultType = "moviebox")
        val cachedStremioList = parseCachedEndpoints(prefs[KEY_STREMIO_ADDONS_JSON], defaultType = "stremio")
        val userStremioUrls = developerStremioAddonsProvider()
            .mapNotNull { UrlSecurity.sanitizeConfiguredProviderUrlOrNull(it)?.trimEnd('/') }
            .filterNot { StreamContentFilter.isBlockedAddonHost(it) }
            .distinct()
        val mergedStremioAddons = buildList {
            userStremioUrls.forEachIndexed { idx, manifestUrl ->
                add(
                    ResolvedProviderEndpoint(
                        id = "stremio_user_${idx + 1}",
                        type = "stremio",
                        baseUrl = manifestUrl,
                    ),
                )
            }
            cachedStremioList
                .filterNot { StreamContentFilter.isBlockedAddonEndpoint(it.id, it.baseUrl) }
                .forEach { ep ->
                    if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                        add(ep.copy(type = "stremio"))
                    }
                }
            cachedMovieTvList
                .filter { it.type.equals("stremio", ignoreCase = true) }
                .forEach { ep ->
                    if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                        add(ep)
                    }
                }
            if (cachedStremioList.isEmpty() && cachedMovieTvList.none { it.type.equals("stremio", ignoreCase = true) }) {
                DEFAULT_STREMIO_ADDON_ENDPOINTS.forEach { ep ->
                    if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                        add(ep)
                    }
                }
            }
        }

        val movieTvEndpoints = buildList {
            if (devMoviesTv != null) {
                add(ResolvedProviderEndpoint(id = "custom_server", type = "media_hls", baseUrl = devMoviesTv))
            }
            cachedMovieBoxList.forEach { ep ->
                if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(ep.copy(type = "moviebox"))
                }
            }
            cachedMovieTvList.forEach { ep ->
                if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(ep)
                }
            }
            mergedStremioAddons.forEach { ep ->
                if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(ep)
                }
            }
            if (isEmpty() && effectiveMoviesTv != null) {
                add(ResolvedProviderEndpoint(id = cachedMoviesTvType, type = cachedMoviesTvType, baseUrl = effectiveMoviesTv))
            }
        }

        val subtitleEndpoints = parseCachedEndpoints(prefs[KEY_SUBTITLE_PROVIDERS_JSON], defaultType = "subtitles")

        val hasOverride = devAnivexa != null ||
            devMiruro != null ||
            devTmdbProxy != null ||
            devMoviesTv != null ||
            devEnrichment != null ||
            userStremioUrls.isNotEmpty()
        val hasRemote = cachedPrimary != null ||
            cachedFallback != null ||
            cachedTmdbProxy != null ||
            cachedMoviesTv != null ||
            cachedEnrichment != null ||
            cachedAnimeList.isNotEmpty() ||
            cachedMovieTvList.isNotEmpty() ||
            cachedMovieBoxList.isNotEmpty() ||
            cachedStremioList.isNotEmpty()

        val source = when {
            hasOverride -> ProviderConfigSource.DEVELOPER_OVERRIDE
            hasRemote -> ProviderConfigSource.REMOTE_CONFIG
            else -> ProviderConfigSource.COMPILED_DEFAULT
        }

        return ResolvedProviderConfig(
            primaryType = cachedPrimaryType,
            primaryBaseUrl = effectivePrimary,
            fallbackType = cachedFallbackType,
            fallbackBaseUrl = effectiveFallback,
            tmdbProxyBaseUrl = devTmdbProxy ?: cachedTmdbProxy ?: compiledTmdbProxy,
            moviesAndTvPrimaryType = cachedMoviesTvType,
            moviesAndTvPrimaryBaseUrl = effectiveMoviesTv,
            enrichmentProxyBaseUrl = devEnrichment ?: cachedEnrichment ?: compiledEnrichment,
            animeProviders = animeEndpoints,
            movieTvProviders = movieTvEndpoints,
            movieBoxProviders = cachedMovieBoxList,
            stremioAddons = mergedStremioAddons,
            subtitleProviders = subtitleEndpoints,
            source = source,
        )
    }

    private fun sanitizeFlexibleEndpoints(
        raw: List<Any>?,
        defaultType: String,
    ): List<RemoteProviderEndpointDto> = raw.orEmpty().mapIndexedNotNull { idx, entry ->
        when (entry) {
            is String -> {
                val safeUrl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(entry)?.trimEnd('/')
                    ?: return@mapIndexedNotNull null
                RemoteProviderEndpointDto(
                    id = "${defaultType}_${idx + 1}",
                    type = defaultType,
                    baseUrl = safeUrl,
                )
            }

            is RemoteProviderEndpointDto -> {
                val safeUrl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
                    entry.manifestUrl ?: entry.baseUrl ?: entry.url,
                )?.trimEnd('/') ?: return@mapIndexedNotNull null
                val cleanType = entry.type?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: defaultType
                val cleanId = entry.id?.trim()?.takeIf { it.isNotEmpty() } ?: "${cleanType}_${idx + 1}"
                RemoteProviderEndpointDto(id = cleanId, type = cleanType, baseUrl = safeUrl)
            }

            is Map<*, *> -> {
                val rawUrl = (entry["manifestUrl"] as? String)
                    ?: (entry["baseUrl"] as? String)
                    ?: (entry["url"] as? String)
                val safeUrl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(rawUrl)?.trimEnd('/')
                    ?: return@mapIndexedNotNull null
                val cleanType = (entry["type"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                    ?: defaultType
                val cleanId = (entry["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "${cleanType}_${idx + 1}"
                RemoteProviderEndpointDto(id = cleanId, type = cleanType, baseUrl = safeUrl)
            }

            else -> null
        }
    }.distinctBy { it.baseUrl?.lowercase() }
        .filterNot { StreamContentFilter.isBlockedAddonEndpoint(it.id, it.baseUrl) }

    private fun parseCachedEndpoints(
        rawJson: String?,
        defaultType: String,
    ): List<ResolvedProviderEndpoint> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            endpointListAdapter.fromJson(rawJson).orEmpty().mapIndexedNotNull { idx, dto ->
                val safeUrl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
                    dto.manifestUrl ?: dto.baseUrl ?: dto.url,
                )?.trimEnd('/') ?: return@mapIndexedNotNull null
                val cleanType = dto.type?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: defaultType
                val cleanId = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: "${cleanType}_${idx + 1}"
                if (StreamContentFilter.isBlockedAddonEndpoint(cleanId, safeUrl)) {
                    return@mapIndexedNotNull null
                }
                ResolvedProviderEndpoint(id = cleanId, type = cleanType, baseUrl = safeUrl)
            }
        }.getOrDefault(emptyList())
    }

    private fun fetchRemoteConfigFromNetwork(): RemoteProviderConfigDto? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(configUrl) ?: return null
        return try {
            val request = Request.Builder()
                .url(safeUrl)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("RemoteProviderConfig", "Remote config HTTP ${response.code}")
                    return null
                }
                val body = response.body?.string() ?: return null
                configAdapter.fromJson(body)
            }
        } catch (e: Exception) {
            AppLogger.w("RemoteProviderConfig", "Remote config fetch skipped; using cache/defaults", e)
            null
        }
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS: Long = 6L * 60L * 60L * 1000L
        const val DEFAULT_ANIVEXA_BASE_URL: String = "https://anivexa-api-wd1r.onrender.com"

        // Login-wall / dead addons (e.g., pengu.uk, notorrent2.workers.dev) are intentionally excluded;
        // live verified addons are loaded dynamically from providers.json.
        val DEFAULT_STREMIO_ADDON_ENDPOINTS: List<ResolvedProviderEndpoint> = emptyList()

        private val KEY_PRIMARY_URL = stringPreferencesKey("remote_primary_base_url")
        private val KEY_PRIMARY_TYPE = stringPreferencesKey("remote_primary_type")
        private val KEY_FALLBACK_URL = stringPreferencesKey("remote_fallback_base_url")
        private val KEY_FALLBACK_TYPE = stringPreferencesKey("remote_fallback_type")
        private val KEY_TMDB_PROXY_URL = stringPreferencesKey("remote_tmdb_proxy_base_url")
        private val KEY_MOVIES_TV_PRIMARY_URL = stringPreferencesKey("remote_movies_tv_primary_base_url")
        private val KEY_MOVIES_TV_PRIMARY_TYPE = stringPreferencesKey("remote_movies_tv_primary_type")
        private val KEY_ENRICHMENT_PROXY_URL = stringPreferencesKey("remote_enrichment_proxy_base_url")
        private val KEY_ANIME_PROVIDERS_JSON = stringPreferencesKey("remote_anime_providers_json")
        private val KEY_MOVIE_TV_PROVIDERS_JSON = stringPreferencesKey("remote_movie_tv_providers_json")
        private val KEY_MOVIEBOX_PROVIDERS_JSON = stringPreferencesKey("remote_moviebox_providers_json")
        private val KEY_STREMIO_ADDONS_JSON = stringPreferencesKey("remote_stremio_addons_json")
        private val KEY_SUBTITLE_PROVIDERS_JSON = stringPreferencesKey("remote_subtitle_providers_json")
        private val KEY_FETCHED_AT_MS = longPreferencesKey("remote_config_fetched_at_ms")
    }
}
