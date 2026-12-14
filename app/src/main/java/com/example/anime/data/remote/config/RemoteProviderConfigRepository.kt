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
import java.util.concurrent.atomic.AtomicReference

private val Context.remoteProviderConfigDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "omnistream_remote_provider_config",
)

enum class ProviderConfigSource {
    DEVELOPER_OVERRIDE,
    REMOTE_CONFIG,
    BUNDLED_ASSET,
    COMPILED_DEFAULT,
}

data class ResolvedProviderEndpoint(
    val id: String,
    val type: String,
    val baseUrl: String,
    val name: String? = null,
    val searchPath: String? = null,
    val languages: List<String> = emptyList(),
)

data class ProviderHeaderRule(
    val hostPattern: String,
    val referer: String? = null,
    val origin: String? = null,
    val userAgent: String? = null,
    val cookie: String? = null,
) {
    fun matchesHost(host: String): Boolean =
        hostPattern.isNotBlank() && host.contains(hostPattern, ignoreCase = true)

    fun toHeadersMap(): Map<String, String> = buildMap {
        referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
        origin?.takeIf { it.isNotBlank() }?.let { put("Origin", it) }
        userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
        cookie?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
    }
}

data class ResolvedProviderConfig(
    val primaryType: String = "ondevice",
    val primaryBaseUrl: String = "",
    val fallbackType: String = "miruro",
    val fallbackBaseUrl: String = "",
    val tmdbProxyBaseUrl: String = BuildConfig.TMDB_PROXY_DEFAULT_URL,
    val moviesAndTvPrimaryType: String = "stremio",
    val moviesAndTvPrimaryBaseUrl: String? = BuildConfig.MEDIA_STREAM_DEFAULT_URL.takeIf { it.isNotBlank() },
    val enrichmentProxyBaseUrl: String? = BuildConfig.ENRICHMENT_PROXY_DEFAULT_URL.takeIf { it.isNotBlank() },
    val animeProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val movieTvProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val movieBoxProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val stremioAddons: List<ResolvedProviderEndpoint> = emptyList(),
    val subtitleProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val hindiMovieDomains: List<ResolvedProviderEndpoint> = emptyList(),
    val hindiAnimeDomains: List<ResolvedProviderEndpoint> = emptyList(),
    val animeMirrorDomains: List<ResolvedProviderEndpoint> = emptyList(),
    val blacklistedHosts: List<String> = emptyList(),
    val headerRules: List<ProviderHeaderRule> = emptyList(),
    val source: ProviderConfigSource = ProviderConfigSource.BUNDLED_ASSET,
)

data class RemoteProviderEndpointDto(
    val id: String? = null,
    val type: String? = null,
    val name: String? = null,
    val baseUrl: String? = null,
    val manifestUrl: String? = null,
    val url: String? = null,
    val searchPath: String? = null,
    val languages: List<String>? = null,
)

data class RemoteHeaderRuleDto(
    val hostPattern: String? = null,
    val referer: String? = null,
    val origin: String? = null,
    val userAgent: String? = null,
    val cookie: String? = null,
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
    val hindiMovieDomains: List<Any>? = null,
    val hindiAnimeDomains: List<Any>? = null,
    val animeMirrorDomains: List<Any>? = null,
    val blacklistedHosts: List<String>? = null,
    val headerRules: List<RemoteHeaderRuleDto>? = null,
    val tmdbProxy: RemoteProviderEndpointDto? = null,
    val moviesAndTv: RemoteMoviesAndTvConfigDto? = null,
    val enrichmentProxy: RemoteProviderEndpointDto? = null,
)

/**
 * On-device remote `providers.json` configuration manager.
 *
 * Resolution priority:
 * 1. Optional Developer Overrides configured under Settings -> Advanced
 * 2. Remote HTTPS `providers.json` fetched from [configUrl] and cached locally in DataStore (6h TTL)
 * 3. Bundled offline `app/src/main/assets/providers.json` fallback
 * 4. Compiled HTTPS fallback defaults (zero Render backend dependency)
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
    private val bundledAssetJsonLoader: () -> String? = { null },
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
        bundledAssetJsonLoader = {
            runCatching {
                context.applicationContext.assets.open(BUNDLED_ASSET_FILENAME).bufferedReader().use { it.readText() }
            }.getOrNull()
        },
    )

    private val configAdapter = moshi.adapter(RemoteProviderConfigDto::class.java)
    private val endpointListType = Types.newParameterizedType(List::class.java, RemoteProviderEndpointDto::class.java)
    private val endpointListAdapter = moshi.adapter<List<RemoteProviderEndpointDto>>(endpointListType)
    private val stringListType = Types.newParameterizedType(List::class.java, String::class.java)
    private val stringListAdapter = moshi.adapter<List<String>>(stringListType)
    private val headerRuleListType = Types.newParameterizedType(List::class.java, RemoteHeaderRuleDto::class.java)
    private val headerRuleListAdapter = moshi.adapter<List<RemoteHeaderRuleDto>>(headerRuleListType)

    private val cachedBundledDto: RemoteProviderConfigDto? by lazy {
        val raw = bundledAssetJsonLoader()?.takeIf { it.isNotBlank() } ?: return@lazy null
        runCatching { configAdapter.fromJson(raw) }.getOrNull()
    }

    private val latestHeaderRulesRef = AtomicReference<List<ProviderHeaderRule>>(emptyList())

    init {
        // Hydrate blacklist & header rules from bundled assets immediately at startup (no I/O hang).
        cachedBundledDto?.let { bundled ->
            val hosts = bundled.blacklistedHosts.orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (hosts.isNotEmpty()) {
                StreamContentFilter.updateDynamicBlacklist(hosts)
            }
            latestHeaderRulesRef.set(parseHeaderRules(bundled.headerRules))
        }
    }

    /**
     * Synchronous best-effort lookup of per-host HTTP header rules from the latest resolved
     * `providers.json` (used directly by Media3 [OkHttpDataSource.Factory]).
     */
    fun resolveHeaderRulesForHost(host: String): Map<String, String> {
        if (host.isBlank()) return emptyMap()
        return latestHeaderRulesRef.get()
            .firstOrNull { it.matchesHost(host) }
            ?.toHeadersMap()
            ?: emptyMap()
    }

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

    suspend fun getMovieTvProviderEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).movieTvProviders

    suspend fun getMovieBoxProviderEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).movieBoxProviders

    suspend fun getStremioAddonEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).stremioAddons

    suspend fun getAnimeProviderEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).animeProviders

    suspend fun getHindiMovieDomainEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).hindiMovieDomains

    suspend fun getHindiAnimeDomainEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).hindiAnimeDomains

    suspend fun getAnimeMirrorDomainEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).animeMirrorDomains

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
            prefs.remove(KEY_HINDI_MOVIE_DOMAINS_JSON)
            prefs.remove(KEY_HINDI_ANIME_DOMAINS_JSON)
            prefs.remove(KEY_ANIME_MIRROR_DOMAINS_JSON)
            prefs.remove(KEY_BLACKLISTED_HOSTS_JSON)
            prefs.remove(KEY_HEADER_RULES_JSON)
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
            !prefs[KEY_STREMIO_ADDONS_JSON].isNullOrBlank() ||
            !prefs[KEY_HINDI_MOVIE_DOMAINS_JSON].isNullOrBlank() ||
            !prefs[KEY_HINDI_ANIME_DOMAINS_JSON].isNullOrBlank() ||
            !prefs[KEY_ANIME_MIRROR_DOMAINS_JSON].isNullOrBlank()

    private suspend fun persistRemoteConfig(fetched: RemoteProviderConfigDto, now: Long) {
        val sanitizedBlacklist = fetched.blacklistedHosts.orEmpty()
            .mapNotNull { it.trim().lowercase().takeIf { clean -> clean.isNotEmpty() } }
            .distinct()
        if (sanitizedBlacklist.isNotEmpty()) {
            StreamContentFilter.updateDynamicBlacklist(sanitizedBlacklist)
        }

        val sanitizedAnimeList = sanitizeFlexibleEndpoints(fetched.animeProviders, defaultType = "anime_mirror")
        val sanitizedMovieTvList = sanitizeFlexibleEndpoints(fetched.movieTvProviders, defaultType = "media_hls")
        val rawMovieBox = (fetched.moviesAndTv?.movieBoxProviders.orEmpty() + fetched.movieBoxProviders.orEmpty())
        val sanitizedMovieBoxList = sanitizeFlexibleEndpoints(rawMovieBox, defaultType = "moviebox")
        val rawStremio = (fetched.moviesAndTv?.stremioAddons.orEmpty() + fetched.stremioAddons.orEmpty())
        val sanitizedStremioList = sanitizeFlexibleEndpoints(rawStremio, defaultType = "stremio")
        val sanitizedSubList = sanitizeFlexibleEndpoints(fetched.subtitleProviders, defaultType = "subtitles")
        val sanitizedHindiMovies = sanitizeFlexibleEndpoints(fetched.hindiMovieDomains, defaultType = "hindi_movie")
        val sanitizedHindiAnime = sanitizeFlexibleEndpoints(fetched.hindiAnimeDomains, defaultType = "hindi_anime")
        val sanitizedAnimeMirrors = sanitizeFlexibleEndpoints(fetched.animeMirrorDomains, defaultType = "anime_mirror")
        val sanitizedHeaderRules = fetched.headerRules.orEmpty().filter { !it.hostPattern.isNullOrBlank() }

        // Ignore legacy Render cold-start hosts so remote configs never re-introduce Render stalls
        val safePrimary = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
            fetched.primary?.baseUrl
                ?: fetched.primary?.url
                ?: fetched.anivexa
                ?: fetched.anivexaUrl
                ?: sanitizedAnimeList.firstOrNull()?.baseUrl,
        )?.trimEnd('/')?.takeUnless { isLegacyRenderHost(it) }
        val safeFallback = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(
            fetched.fallback?.baseUrl
                ?: fetched.fallback?.url
                ?: sanitizedAnimeList.getOrNull(1)?.baseUrl,
        )?.trimEnd('/')?.takeUnless { isLegacyRenderHost(it) }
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
            sanitizedSubList.isNotEmpty() ||
            sanitizedHindiMovies.isNotEmpty() ||
            sanitizedHindiAnime.isNotEmpty() ||
            sanitizedAnimeMirrors.isNotEmpty() ||
            sanitizedBlacklist.isNotEmpty() ||
            sanitizedHeaderRules.isNotEmpty()

        if (!anyValid) return

        dataStore.edit { mutable ->
            if (safePrimary != null) {
                mutable[KEY_PRIMARY_URL] = safePrimary
                mutable[KEY_PRIMARY_TYPE] = (fetched.primary?.type ?: sanitizedAnimeList.firstOrNull()?.type)
                    ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "ondevice"
            }
            if (safeFallback != null) {
                mutable[KEY_FALLBACK_URL] = safeFallback
                mutable[KEY_FALLBACK_TYPE] = (fetched.fallback?.type ?: sanitizedAnimeList.getOrNull(1)?.type)
                    ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "miruro"
            }
            if (safeTmdbProxy != null) mutable[KEY_TMDB_PROXY_URL] = safeTmdbProxy
            if (safeMoviesTv != null) {
                mutable[KEY_MOVIES_TV_PRIMARY_URL] = safeMoviesTv
                mutable[KEY_MOVIES_TV_PRIMARY_TYPE] = (fetched.moviesAndTv?.primary?.type ?: sanitizedMovieTvList.firstOrNull()?.type)
                    ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "media_hls"
            }
            if (safeEnrichment != null) mutable[KEY_ENRICHMENT_PROXY_URL] = safeEnrichment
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
            if (sanitizedHindiMovies.isNotEmpty()) {
                mutable[KEY_HINDI_MOVIE_DOMAINS_JSON] = endpointListAdapter.toJson(sanitizedHindiMovies)
            }
            if (sanitizedHindiAnime.isNotEmpty()) {
                mutable[KEY_HINDI_ANIME_DOMAINS_JSON] = endpointListAdapter.toJson(sanitizedHindiAnime)
            }
            if (sanitizedAnimeMirrors.isNotEmpty()) {
                mutable[KEY_ANIME_MIRROR_DOMAINS_JSON] = endpointListAdapter.toJson(sanitizedAnimeMirrors)
            }
            if (sanitizedBlacklist.isNotEmpty()) {
                mutable[KEY_BLACKLISTED_HOSTS_JSON] = stringListAdapter.toJson(sanitizedBlacklist)
            }
            if (sanitizedHeaderRules.isNotEmpty()) {
                mutable[KEY_HEADER_RULES_JSON] = headerRuleListAdapter.toJson(sanitizedHeaderRules)
            }
            mutable[KEY_FETCHED_AT_MS] = now
        }
    }

    private suspend fun resolveEffectiveConfig(prefs: Preferences): ResolvedProviderConfig {
        val bundled = cachedBundledDto

        val cachedBlacklist = parseStringList(prefs[KEY_BLACKLISTED_HOSTS_JSON])
        val bundledBlacklist = bundled?.blacklistedHosts.orEmpty()
            .mapNotNull { it.trim().lowercase().takeIf { s -> s.isNotEmpty() } }
        val effectiveBlacklist = (cachedBlacklist + bundledBlacklist).distinct()
        if (effectiveBlacklist.isNotEmpty()) {
            StreamContentFilter.updateDynamicBlacklist(effectiveBlacklist)
        }

        val cachedHeaderRules = parseCachedHeaderRules(prefs[KEY_HEADER_RULES_JSON])
        val bundledHeaderRules = parseHeaderRules(bundled?.headerRules)
        val effectiveHeaderRules = if (cachedHeaderRules.isNotEmpty()) cachedHeaderRules else bundledHeaderRules
        latestHeaderRulesRef.set(effectiveHeaderRules)

        val devAnivexa = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerAnivexaOverride())?.trimEnd('/')
        val devMiruro = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMiruroOverride())?.trimEnd('/')
        val devTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerTmdbProxyOverride())?.trimEnd('/')
        val devMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMoviesAndTvOverride())?.trimEnd('/')
        val devEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerEnrichmentProxyOverride())?.trimEnd('/')

        val cachedPrimary = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_PRIMARY_URL])
            ?.trimEnd('/')?.takeUnless { isLegacyRenderHost(it) }
        val cachedFallback = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_FALLBACK_URL])
            ?.trimEnd('/')?.takeUnless { isLegacyRenderHost(it) }
        val cachedPrimaryType = prefs[KEY_PRIMARY_TYPE] ?: "ondevice"
        val cachedFallbackType = prefs[KEY_FALLBACK_TYPE] ?: "miruro"
        val cachedTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_TMDB_PROXY_URL])?.trimEnd('/')
        val cachedMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_MOVIES_TV_PRIMARY_URL])?.trimEnd('/')
        val cachedMoviesTvType = prefs[KEY_MOVIES_TV_PRIMARY_TYPE] ?: "stremio"
        val cachedEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_ENRICHMENT_PROXY_URL])?.trimEnd('/')

        val compiledPrimary = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultAnivexaUrl)
            ?.trimEnd('/')?.takeUnless { isLegacyRenderHost(it) }.orEmpty()
        val compiledFallback = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultMiruroUrl)
            ?.trimEnd('/')?.takeUnless { isLegacyRenderHost(it) }.orEmpty()
        val compiledTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultTmdbProxyUrl)?.trimEnd('/').orEmpty()
        val compiledMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultMoviesAndTvUrl)?.trimEnd('/')
        val compiledEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(defaultEnrichmentProxyUrl)?.trimEnd('/')

        val effectivePrimary = devAnivexa ?: cachedPrimary ?: compiledPrimary
        val effectiveFallback = devMiruro ?: cachedFallback ?: compiledFallback
        val effectiveMoviesTv = devMoviesTv ?: cachedMoviesTv ?: compiledMoviesTv

        val bundledStremio = resolveEndpointsFromDto(bundled?.stremioAddons, defaultType = "stremio")
        val bundledHindiMovies = resolveEndpointsFromDto(bundled?.hindiMovieDomains, defaultType = "hindi_movie")
        val bundledHindiAnime = resolveEndpointsFromDto(bundled?.hindiAnimeDomains, defaultType = "hindi_anime")
        val bundledAnimeMirrors = resolveEndpointsFromDto(bundled?.animeMirrorDomains, defaultType = "anime_mirror")
        val bundledSubtitles = resolveEndpointsFromDto(bundled?.subtitleProviders, defaultType = "subtitles")

        val cachedHindiMovies = parseCachedEndpoints(prefs[KEY_HINDI_MOVIE_DOMAINS_JSON], defaultType = "hindi_movie")
        val cachedHindiAnime = parseCachedEndpoints(prefs[KEY_HINDI_ANIME_DOMAINS_JSON], defaultType = "hindi_anime")
        val cachedAnimeMirrors = parseCachedEndpoints(prefs[KEY_ANIME_MIRROR_DOMAINS_JSON], defaultType = "anime_mirror")

        val effectiveHindiMovies = cachedHindiMovies.ifEmpty { bundledHindiMovies }.ifEmpty { DEFAULT_HINDI_MOVIE_DOMAINS }
        val effectiveHindiAnime = cachedHindiAnime.ifEmpty { bundledHindiAnime }.ifEmpty { DEFAULT_HINDI_ANIME_DOMAINS }
        val effectiveAnimeMirrors = cachedAnimeMirrors.ifEmpty { bundledAnimeMirrors }.ifEmpty { DEFAULT_ANIME_MIRROR_DOMAINS }

        val cachedAnimeList = parseCachedEndpoints(prefs[KEY_ANIME_PROVIDERS_JSON], defaultType = "anime_mirror")
            .filterNot { isLegacyRenderHost(it.baseUrl) }
        val animeEndpoints = buildList {
            if (effectivePrimary.isNotBlank()) {
                add(ResolvedProviderEndpoint(id = cachedPrimaryType, type = cachedPrimaryType, baseUrl = effectivePrimary))
            }
            if (effectiveFallback.isNotBlank()) {
                add(ResolvedProviderEndpoint(id = cachedFallbackType, type = cachedFallbackType, baseUrl = effectiveFallback))
            }
            (effectiveHindiAnime + effectiveAnimeMirrors + cachedAnimeList).forEach { ep ->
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
                bundledStremio.ifEmpty { DEFAULT_STREMIO_ADDON_ENDPOINTS }.forEach { ep ->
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
            effectiveHindiMovies.forEach { ep ->
                if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(ep)
                }
            }
            if (isEmpty() && effectiveMoviesTv != null) {
                add(ResolvedProviderEndpoint(id = cachedMoviesTvType, type = cachedMoviesTvType, baseUrl = effectiveMoviesTv))
            }
        }

        val cachedSubtitles = parseCachedEndpoints(prefs[KEY_SUBTITLE_PROVIDERS_JSON], defaultType = "subtitles")
        val subtitleEndpoints = cachedSubtitles.ifEmpty { bundledSubtitles }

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
            cachedStremioList.isNotEmpty() ||
            cachedHindiMovies.isNotEmpty() ||
            cachedHindiAnime.isNotEmpty() ||
            cachedAnimeMirrors.isNotEmpty()

        val source = when {
            hasOverride -> ProviderConfigSource.DEVELOPER_OVERRIDE
            hasRemote -> ProviderConfigSource.REMOTE_CONFIG
            bundled != null -> ProviderConfigSource.BUNDLED_ASSET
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
            hindiMovieDomains = effectiveHindiMovies,
            hindiAnimeDomains = effectiveHindiAnime,
            animeMirrorDomains = effectiveAnimeMirrors,
            blacklistedHosts = effectiveBlacklist,
            headerRules = effectiveHeaderRules,
            source = source,
        )
    }

    private fun resolveEndpointsFromDto(
        raw: List<Any>?,
        defaultType: String,
    ): List<ResolvedProviderEndpoint> = sanitizeFlexibleEndpoints(raw, defaultType).mapNotNull { dto ->
        val safeUrl = dto.baseUrl ?: return@mapNotNull null
        ResolvedProviderEndpoint(
            id = dto.id ?: defaultType,
            type = dto.type ?: defaultType,
            baseUrl = safeUrl,
            name = dto.name,
            searchPath = dto.searchPath,
            languages = dto.languages.orEmpty(),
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
                RemoteProviderEndpointDto(
                    id = cleanId,
                    type = cleanType,
                    name = entry.name?.trim()?.takeIf { it.isNotEmpty() },
                    baseUrl = safeUrl,
                    searchPath = entry.searchPath?.trim()?.takeIf { it.isNotEmpty() },
                    languages = entry.languages?.mapNotNull { it.trim().lowercase().takeIf { l -> l.isNotEmpty() } },
                )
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
                val cleanName = (entry["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                val cleanSearchPath = (entry["searchPath"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                val cleanLangs = (entry["languages"] as? List<*>)
                    ?.mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { l -> l.isNotEmpty() } }
                RemoteProviderEndpointDto(
                    id = cleanId,
                    type = cleanType,
                    name = cleanName,
                    baseUrl = safeUrl,
                    searchPath = cleanSearchPath,
                    languages = cleanLangs,
                )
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
                ResolvedProviderEndpoint(
                    id = cleanId,
                    type = cleanType,
                    baseUrl = safeUrl,
                    name = dto.name,
                    searchPath = dto.searchPath,
                    languages = dto.languages.orEmpty(),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun parseStringList(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            stringListAdapter.fromJson(rawJson).orEmpty()
                .mapNotNull { it.trim().lowercase().takeIf { s -> s.isNotEmpty() } }
        }.getOrDefault(emptyList())
    }

    private fun parseHeaderRules(dtos: List<RemoteHeaderRuleDto>?): List<ProviderHeaderRule> =
        dtos.orEmpty().mapNotNull { dto ->
            val pattern = dto.hostPattern?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            ProviderHeaderRule(
                hostPattern = pattern,
                referer = dto.referer?.trim()?.takeIf { it.isNotEmpty() },
                origin = dto.origin?.trim()?.takeIf { it.isNotEmpty() },
                userAgent = dto.userAgent?.trim()?.takeIf { it.isNotEmpty() },
                cookie = dto.cookie?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

    private fun parseCachedHeaderRules(rawJson: String?): List<ProviderHeaderRule> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            parseHeaderRules(headerRuleListAdapter.fromJson(rawJson))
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
            AppLogger.w("RemoteProviderConfig", "Remote config fetch skipped; using bundled/cached config", e)
            null
        }
    }

    companion object {
        const val BUNDLED_ASSET_FILENAME: String = "providers.json"
        const val DEFAULT_CACHE_TTL_MS: Long = 6L * 60L * 60L * 1000L
        const val DEFAULT_ANIVEXA_BASE_URL: String = ""

        fun isLegacyRenderHost(url: String?): Boolean {
            val lower = url?.trim()?.lowercase().orEmpty()
            return lower.contains("onrender.com") || lower.contains("anivexa-api-wd1r")
        }

        val DEFAULT_STREMIO_ADDON_ENDPOINTS: List<ResolvedProviderEndpoint> = listOf(
            ResolvedProviderEndpoint(
                id = "stremio_indiastreams",
                type = "stremio",
                baseUrl = "https://indiastreams.stremio-addons.net/manifest.json",
                name = "IndiaStreams",
                languages = listOf("hi", "en", "ta", "te"),
            ),
            ResolvedProviderEndpoint(
                id = "stremio_desiflix",
                type = "stremio",
                baseUrl = "https://desiflix.stremio-addons.net/manifest.json",
                name = "DesiFlix",
                languages = listOf("hi", "en"),
            ),
            ResolvedProviderEndpoint(
                id = "stremio_webstreamr",
                type = "stremio",
                baseUrl = "https://webstreamr.hayd.uk/manifest.json",
                name = "WebStreamr",
                languages = listOf("en", "hi"),
            ),
        )

        val DEFAULT_HINDI_MOVIE_DOMAINS: List<ResolvedProviderEndpoint> = listOf(
            ResolvedProviderEndpoint("bollyflix", "hindi_movie", "https://bollyflix.yoga", "Bollyflix", "/?s={query}", listOf("hi", "en")),
            ResolvedProviderEndpoint("vegamovies", "hindi_movie", "https://vegamovies.rs", "VegaMovies", "/?s={query}", listOf("hi", "en")),
            ResolvedProviderEndpoint("moviesdrive", "hindi_movie", "https://moviesdrive.cv", "MoviesDrive", "/?s={query}", listOf("hi", "en")),
            ResolvedProviderEndpoint("hdhub4u", "hindi_movie", "https://hdhub4u.tv", "HDHub4u", "/?s={query}", listOf("hi", "en")),
            ResolvedProviderEndpoint("multimovies", "hindi_movie", "https://multimovies.cloud", "MultiMovies", "/?s={query}", listOf("hi", "ta", "te", "en")),
        )

        val DEFAULT_HINDI_ANIME_DOMAINS: List<ResolvedProviderEndpoint> = listOf(
            ResolvedProviderEndpoint("animeworld_india", "hindi_anime", "https://watchanimeworld.in", "AnimeWorldIndia", "/?s={query}", listOf("hi", "ta", "te", "en", "ja")),
            ResolvedProviderEndpoint("animedekho", "hindi_anime", "https://animedekho.net", "AnimeDekho", "/?s={query}", listOf("hi", "en", "ja")),
            ResolvedProviderEndpoint("animesalt", "hindi_anime", "https://animesalt.cc", "AnimeSalt", "/?s={query}", listOf("hi", "ta", "te", "en", "ja")),
            ResolvedProviderEndpoint("desidubanime", "hindi_anime", "https://desidubanime.me", "DesiDubAnime", "/?s={query}", listOf("hi", "en")),
        )

        val DEFAULT_ANIME_MIRROR_DOMAINS: List<ResolvedProviderEndpoint> = listOf(
            ResolvedProviderEndpoint("hianime_ondevice", "anime_mirror", "https://hianime.to", "HiAnime Direct", languages = listOf("ja", "en")),
            ResolvedProviderEndpoint("aniwatch_mirror", "anime_mirror", "https://aniwatchtv.to", "AniWatch Mirror", languages = listOf("ja", "en")),
            ResolvedProviderEndpoint("consumet_ondevice", "consumet_anime", "https://api.consumet.org", "Consumet Mirror", languages = listOf("ja", "en")),
        )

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
        private val KEY_HINDI_MOVIE_DOMAINS_JSON = stringPreferencesKey("remote_hindi_movie_domains_json")
        private val KEY_HINDI_ANIME_DOMAINS_JSON = stringPreferencesKey("remote_hindi_anime_domains_json")
        private val KEY_ANIME_MIRROR_DOMAINS_JSON = stringPreferencesKey("remote_anime_mirror_domains_json")
        private val KEY_BLACKLISTED_HOSTS_JSON = stringPreferencesKey("remote_blacklisted_hosts_json")
        private val KEY_HEADER_RULES_JSON = stringPreferencesKey("remote_header_rules_json")
        private val KEY_FETCHED_AT_MS = longPreferencesKey("remote_config_fetched_at_ms")
    }
}
