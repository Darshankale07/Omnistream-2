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
import java.net.URI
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

data class ResolvedProviderDefaults(
    val preferredAudioLanguages: List<String> = listOf("hi", "hin", "hindi", "en", "eng", "ja", "jpn"),
    val preferredSubtitleLanguages: List<String> = listOf("en", "eng", "hi", "hin"),
    val probeTimeoutMs: Long = 15_000L,
    val minEpisodeDurationSec: Long = 120L,
    val minMovieDurationSec: Long = 300L,
    val dohPreset: String = "cloudflare",
)

data class ResolvedDnsPreset(
    val id: String,
    val url: String,
    val bootstrapIps: List<String> = emptyList(),
)

data class ResolvedMetadataEndpoints(
    val cinemetaManifest: String = "https://v3-cinemeta.strem.io/manifest.json",
    val animeKitsuManifest: String = "https://anime-kitsu.strem.fun/manifest.json",
    val animeIdMapUrl: String = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json",
    val aniListGraphQl: String = "https://graphql.anilist.co",
)

data class ResolvedFilterRules(
    val blockedAddonIds: List<String> = listOf("penguplay", "notorrent"),
    val blockedHostKeywords: List<String> = listOf("pengu.uk", "penguplay", "notorrent"),
    val blockedTitleKeywords: List<String> = listOf(
        "sign in",
        "login required",
        "configure addon",
        "debrid required",
        "subscribe to watch",
        "unavailable",
    ),
)

data class ConfiguredProviderDiagnosticEntry(
    val id: String,
    val name: String,
    val category: String, // "stremio_addon" or "on_device_extractor"
    val url: String,
    val enabled: Boolean,
    val priority: Int,
    val roles: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val adapter: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val isPlaceholder: Boolean = false,
    val isBlocked: Boolean = false,
    val isUserAdded: Boolean = false,
)

data class ResolvedProviderEndpoint(
    val id: String,
    val type: String,
    val baseUrl: String,
    val name: String? = null,
    val searchPath: String? = null,
    val languages: List<String> = emptyList(),
    val roles: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val priority: Int = 100,
    val adapter: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    fun hasRole(role: String): Boolean =
        roles.isEmpty() || roles.any { it.equals(role, ignoreCase = true) }
}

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
    val pluginRepositories: List<ResolvedProviderEndpoint> = emptyList(),
    val subtitleProviders: List<ResolvedProviderEndpoint> = emptyList(),
    val directEmbedMovieDomains: List<ResolvedProviderEndpoint> = emptyList(),
    val hindiMovieDomains: List<ResolvedProviderEndpoint> = emptyList(),
    val hindiAnimeDomains: List<ResolvedProviderEndpoint> = emptyList(),
    val animeMirrorDomains: List<ResolvedProviderEndpoint> = emptyList(),
    val blacklistedHosts: List<String> = emptyList(),
    val headerRules: List<ProviderHeaderRule> = emptyList(),
    val source: ProviderConfigSource = ProviderConfigSource.BUNDLED_ASSET,
    val schemaVersion: Int = 1,
    val updatedAt: String = "",
    val fetchedAtMs: Long = 0L,
    val activeConfigUrl: String = BuildConfig.PROVIDERS_CONFIG_URL,
    val defaults: ResolvedProviderDefaults = ResolvedProviderDefaults(),
    val dnsPresets: Map<String, ResolvedDnsPreset> = RemoteProviderConfigRepository.DEFAULT_DNS_PRESETS,
    val metadata: ResolvedMetadataEndpoints = ResolvedMetadataEndpoints(),
    val filters: ResolvedFilterRules = ResolvedFilterRules(),
    val allConfiguredStremioAddons: List<ConfiguredProviderDiagnosticEntry> = emptyList(),
    val allConfiguredPluginRepos: List<ConfiguredProviderDiagnosticEntry> = emptyList(),
    val allConfiguredExtractors: List<ConfiguredProviderDiagnosticEntry> = emptyList(),
)

data class RemoteDefaultsDto(
    val preferredAudioLanguages: List<String>? = null,
    val preferredSubtitleLanguages: List<String>? = null,
    val probeTimeoutMs: Long? = null,
    val minEpisodeDurationSec: Long? = null,
    val minMovieDurationSec: Long? = null,
    val dohPreset: String? = null,
)

data class RemoteDnsPresetDto(
    val url: String? = null,
    val bootstrapIps: List<String>? = null,
)

data class RemoteMetadataConfigDto(
    val cinemetaManifest: String? = null,
    val animeKitsuManifest: String? = null,
    val animeIdMapUrl: String? = null,
    val aniListGraphQl: String? = null,
)

data class RemoteOnDeviceExtractorDto(
    val id: String? = null,
    val name: String? = null,
    val enabled: Boolean? = null,
    val adapter: String? = null,
    val baseUrl: String? = null,
    val types: List<String>? = null,
    val languages: List<String>? = null,
    val priority: Int? = null,
    val headers: Map<String, String>? = null,
    val searchPath: String? = null,
)

data class RemoteFiltersDto(
    val blockedAddonIds: List<String>? = null,
    val blockedHostKeywords: List<String>? = null,
    val blockedTitleKeywords: List<String>? = null,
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
    val enabled: Boolean? = null,
    val priority: Int? = null,
    val roles: List<String>? = null,
    val types: List<String>? = null,
    val adapter: String? = null,
    val headers: Map<String, String>? = null,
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
    val schemaVersion: Int? = null,
    val updatedAt: String? = null,
    val defaults: RemoteDefaultsDto? = null,
    val dns: Map<String, RemoteDnsPresetDto>? = null,
    val metadata: RemoteMetadataConfigDto? = null,
    val onDeviceExtractors: List<RemoteOnDeviceExtractorDto>? = null,
    val filters: RemoteFiltersDto? = null,
    val primary: RemoteProviderEndpointDto? = null,
    val fallback: RemoteProviderEndpointDto? = null,
    val anivexa: String? = null,
    val anivexaUrl: String? = null,
    val animeProviders: List<Any>? = null,
    val movieTvProviders: List<Any>? = null,
    val movieBoxProviders: List<Any>? = null,
    val pluginRepositories: List<Any>? = null,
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

typealias ProviderConfigRepository = RemoteProviderConfigRepository

/**
 * On-device remote `providers.json` configuration manager.
 *
 * Supports schema v1 (`defaults`, `dns`, `metadata`, `stremioAddons`, `onDeviceExtractors`, `filters`)
 * as well as legacy endpoint lists, enabling domain/addon/blocklist updates from GitHub without
 * rebuilding the APK.
 *
 * Resolution priority:
 * 1. Optional Developer Overrides configured under Settings -> Advanced / Provider Health
 * 2. Remote HTTPS `providers.json` fetched from GitHub (or custom URL override) using `ETag` /
 *    `If-None-Match` (`304 Not Modified`) with a 15-minute in-memory + DataStore cache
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
    private val developerProvidersConfigUrlOverride: suspend () -> String? = { null },
    private val developerPluginReposProvider: suspend () -> List<String> = { emptyList() },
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
        developerProvidersConfigUrlOverride: suspend () -> String? = { null },
        developerPluginReposProvider: suspend () -> List<String> = { emptyList() },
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
        developerProvidersConfigUrlOverride = developerProvidersConfigUrlOverride,
        developerPluginReposProvider = developerPluginReposProvider,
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

    private data class MemoryCachedConfig(
        val config: ResolvedProviderConfig,
        val cachedAtMs: Long,
        val effectiveUrl: String,
    )

    private sealed interface RemoteFetchResult {
        data class Updated(
            val dto: RemoteProviderConfigDto,
            val rawJson: String,
            val etag: String?,
        ) : RemoteFetchResult

        data class NotModified(
            val etag: String?,
        ) : RemoteFetchResult

        data object Failed : RemoteFetchResult
    }

    private val latestHeaderRulesRef = AtomicReference<List<ProviderHeaderRule>>(DEFAULT_HEADER_RULES)
    private val inMemoryCacheRef = AtomicReference<MemoryCachedConfig?>(null)

    init {
        // Hydrate blocklist, filter rules, and header rules from bundled assets immediately at startup.
        cachedBundledDto?.let { bundled ->
            val filters = resolveFilterRules(bundled, extraBlacklistedHosts = emptyList())
            val defaults = resolveDefaults(bundled.defaults)
            applyFiltersToRuntime(filters, defaults)
            latestHeaderRulesRef.set(mergeHeaderRules(parseHeaderRules(bundled.headerRules), extractorHeaderRules(bundled.onDeviceExtractors)))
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

    suspend fun getActiveConfigUrl(): String {
        val override = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerProvidersConfigUrlOverride())
        return override ?: configUrl
    }

    suspend fun refreshIfStale(forceRefresh: Boolean = false): ResolvedProviderConfig =
        withContext(Dispatchers.IO) {
            val now = clock()
            val effectiveUrl = getActiveConfigUrl()

            // 1. Check 15-minute in-memory cache first when not force-refreshing (only when no live dev override changed)
            if (!forceRefresh) {
                val mem = inMemoryCacheRef.get()
                if (mem != null &&
                    mem.effectiveUrl == effectiveUrl &&
                    (now - mem.cachedAtMs) in 0 until cacheTtlMs &&
                    !hasAnyDeveloperOverride()
                ) {
                    return@withContext mem.config
                }
            }

            val prefs = dataStore.data.first()
            val fetchedAt = prefs[KEY_FETCHED_AT_MS] ?: 0L
            val cachedUrl = prefs[KEY_REMOTE_CONFIG_URL_USED]
            val sameUrl = cachedUrl.isNullOrBlank() || cachedUrl.equals(effectiveUrl, ignoreCase = true)
            val hasFreshDiskCache = hasAnyCachedValue(prefs) && sameUrl && (now - fetchedAt) in 0 until cacheTtlMs

            if (!forceRefresh && hasFreshDiskCache) {
                val resolved = resolveEffectiveConfig(prefs)
                inMemoryCacheRef.set(MemoryCachedConfig(resolved, fetchedAt, effectiveUrl))
                return@withContext resolved
            }

            val savedEtag = if (sameUrl) prefs[KEY_REMOTE_CONFIG_ETAG]?.takeIf { it.isNotBlank() } else null
            when (val fetchResult = fetchRemoteConfigFromNetwork(effectiveUrl, savedEtag)) {
                is RemoteFetchResult.Updated -> {
                    persistRemoteConfig(
                        fetched = fetchResult.dto,
                        rawJson = fetchResult.rawJson,
                        fetchedFromUrl = effectiveUrl,
                        etag = fetchResult.etag,
                        now = now,
                    )
                }
                is RemoteFetchResult.NotModified -> {
                    dataStore.edit { mutable ->
                        mutable[KEY_FETCHED_AT_MS] = now
                        fetchResult.etag?.takeIf { it.isNotBlank() }?.let { mutable[KEY_REMOTE_CONFIG_ETAG] = it }
                    }
                }
                RemoteFetchResult.Failed -> {
                    // Keep existing DataStore cache or fall back to bundled assets/providers.json
                }
            }

            val resolved = resolveEffectiveConfig(dataStore.data.first())
            inMemoryCacheRef.set(MemoryCachedConfig(resolved, now, effectiveUrl))
            resolved
        }

    suspend fun getResolvedConfig(): ResolvedProviderConfig = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        resolveEffectiveConfig(prefs)
    }

    private suspend fun hasAnyDeveloperOverride(): Boolean =
        UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerAnivexaOverride()) != null ||
            UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMiruroOverride()) != null ||
            UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerTmdbProxyOverride()) != null ||
            UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMoviesAndTvOverride()) != null ||
            UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerEnrichmentProxyOverride()) != null ||
            developerStremioAddonsProvider().isNotEmpty() ||
            developerPluginReposProvider().isNotEmpty()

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

    suspend fun getPluginRepositoryEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).pluginRepositories

    suspend fun getStreamCapableStremioAddonEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).stremioAddons.filter { it.hasRole("stream") }

    suspend fun getCatalogCapableStremioAddonEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).stremioAddons.filter { it.hasRole("catalog") }

    suspend fun getSubtitleCapableStremioAddonEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).stremioAddons.filter {
            it.roles.any { role -> role.equals("subtitles", ignoreCase = true) }
        }

    suspend fun getAnimeProviderEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).animeProviders

    suspend fun getDirectEmbedMovieDomainEndpoints(): List<ResolvedProviderEndpoint> =
        refreshIfStale(forceRefresh = false).directEmbedMovieDomains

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
        inMemoryCacheRef.set(null)
        dataStore.edit { prefs ->
            prefs.remove(KEY_RAW_REMOTE_CONFIG_JSON)
            prefs.remove(KEY_REMOTE_CONFIG_URL_USED)
            prefs.remove(KEY_REMOTE_CONFIG_ETAG)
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
            prefs.remove(KEY_PLUGIN_REPOS_JSON)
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
        !prefs[KEY_RAW_REMOTE_CONFIG_JSON].isNullOrBlank() ||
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

    private suspend fun persistRemoteConfig(
        fetched: RemoteProviderConfigDto,
        rawJson: String,
        fetchedFromUrl: String,
        etag: String?,
        now: Long,
    ) {
        val filters = resolveFilterRules(fetched, extraBlacklistedHosts = emptyList())
        val defaults = resolveDefaults(fetched.defaults)
        // Enforce dynamic filters BEFORE sanitizing endpoint lists so newly blocked addons/hosts are immediately filtered.
        applyFiltersToRuntime(filters, defaults)

        val sanitizedBlacklist = filters.blockedHostKeywords
        val sanitizedAnimeList = sanitizeFlexibleEndpoints(fetched.animeProviders, defaultType = "anime_mirror")
        val sanitizedMovieTvList = sanitizeFlexibleEndpoints(fetched.movieTvProviders, defaultType = "media_hls")
        val rawMovieBox = (fetched.moviesAndTv?.movieBoxProviders.orEmpty() + fetched.movieBoxProviders.orEmpty())
        val sanitizedMovieBoxList = sanitizeFlexibleEndpoints(rawMovieBox, defaultType = "moviebox")
        val rawStremio = (fetched.moviesAndTv?.stremioAddons.orEmpty() + fetched.stremioAddons.orEmpty())
        val sanitizedStremioList = sanitizeFlexibleEndpoints(rawStremio, defaultType = "stremio")
        val sanitizedPluginRepos = sanitizeFlexibleEndpoints(fetched.pluginRepositories, defaultType = "js_plugin_repo")
        val sanitizedSubList = sanitizeFlexibleEndpoints(fetched.subtitleProviders, defaultType = "subtitles")

        val extractorEndpoints = extractActiveEndpointsFromV1(fetched.onDeviceExtractors)
        val sanitizedHindiMovies = (
            sanitizeFlexibleEndpoints(fetched.hindiMovieDomains, defaultType = "hindi_movie") +
                extractorEndpoints.hindiMovies.map { it.toDto() }
            ).distinctBy { it.baseUrl?.lowercase() }
        val sanitizedHindiAnime = (
            sanitizeFlexibleEndpoints(fetched.hindiAnimeDomains, defaultType = "hindi_anime") +
                extractorEndpoints.hindiAnime.map { it.toDto() }
            ).distinctBy { it.baseUrl?.lowercase() }
        val sanitizedAnimeMirrors = (
            sanitizeFlexibleEndpoints(fetched.animeMirrorDomains, defaultType = "anime_mirror") +
                extractorEndpoints.animeMirrors.map { it.toDto() }
            ).distinctBy { it.baseUrl?.lowercase() }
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

        val hasV1SchemaContent = fetched.schemaVersion != null ||
            fetched.defaults != null ||
            !fetched.dns.isNullOrEmpty() ||
            fetched.metadata != null ||
            fetched.filters != null ||
            fetched.onDeviceExtractors != null

        val anyValid = hasV1SchemaContent ||
            safePrimary != null ||
            safeFallback != null ||
            safeTmdbProxy != null ||
            safeMoviesTv != null ||
            safeEnrichment != null ||
            sanitizedAnimeList.isNotEmpty() ||
            sanitizedMovieTvList.isNotEmpty() ||
            sanitizedMovieBoxList.isNotEmpty() ||
            sanitizedStremioList.isNotEmpty() ||
            sanitizedPluginRepos.isNotEmpty() ||
            sanitizedSubList.isNotEmpty() ||
            sanitizedHindiMovies.isNotEmpty() ||
            sanitizedHindiAnime.isNotEmpty() ||
            sanitizedAnimeMirrors.isNotEmpty() ||
            sanitizedBlacklist.isNotEmpty() ||
            sanitizedHeaderRules.isNotEmpty()

        if (!anyValid) return

        dataStore.edit { mutable ->
            mutable[KEY_RAW_REMOTE_CONFIG_JSON] = rawJson
            mutable[KEY_REMOTE_CONFIG_URL_USED] = fetchedFromUrl
            if (!etag.isNullOrBlank()) {
                mutable[KEY_REMOTE_CONFIG_ETAG] = etag
            } else {
                mutable.remove(KEY_REMOTE_CONFIG_ETAG)
            }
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
            } else {
                mutable.remove(KEY_ANIME_PROVIDERS_JSON)
            }
            if (sanitizedMovieTvList.isNotEmpty()) {
                mutable[KEY_MOVIE_TV_PROVIDERS_JSON] = endpointListAdapter.toJson(sanitizedMovieTvList)
            } else {
                mutable.remove(KEY_MOVIE_TV_PROVIDERS_JSON)
            }
            if (sanitizedMovieBoxList.isNotEmpty()) {
                mutable[KEY_MOVIEBOX_PROVIDERS_JSON] = endpointListAdapter.toJson(sanitizedMovieBoxList)
            } else {
                mutable.remove(KEY_MOVIEBOX_PROVIDERS_JSON)
            }
            if (sanitizedStremioList.isNotEmpty()) {
                mutable[KEY_STREMIO_ADDONS_JSON] = endpointListAdapter.toJson(sanitizedStremioList)
            } else {
                mutable.remove(KEY_STREMIO_ADDONS_JSON)
            }
            if (sanitizedPluginRepos.isNotEmpty()) {
                mutable[KEY_PLUGIN_REPOS_JSON] = endpointListAdapter.toJson(sanitizedPluginRepos)
            } else {
                mutable.remove(KEY_PLUGIN_REPOS_JSON)
            }
            if (sanitizedSubList.isNotEmpty()) {
                mutable[KEY_SUBTITLE_PROVIDERS_JSON] = endpointListAdapter.toJson(sanitizedSubList)
            } else {
                mutable.remove(KEY_SUBTITLE_PROVIDERS_JSON)
            }
            if (sanitizedHindiMovies.isNotEmpty()) {
                mutable[KEY_HINDI_MOVIE_DOMAINS_JSON] = endpointListAdapter.toJson(sanitizedHindiMovies)
            } else {
                mutable.remove(KEY_HINDI_MOVIE_DOMAINS_JSON)
            }
            if (sanitizedHindiAnime.isNotEmpty()) {
                mutable[KEY_HINDI_ANIME_DOMAINS_JSON] = endpointListAdapter.toJson(sanitizedHindiAnime)
            } else {
                mutable.remove(KEY_HINDI_ANIME_DOMAINS_JSON)
            }
            if (sanitizedAnimeMirrors.isNotEmpty()) {
                mutable[KEY_ANIME_MIRROR_DOMAINS_JSON] = endpointListAdapter.toJson(sanitizedAnimeMirrors)
            } else {
                mutable.remove(KEY_ANIME_MIRROR_DOMAINS_JSON)
            }
            if (sanitizedBlacklist.isNotEmpty()) {
                mutable[KEY_BLACKLISTED_HOSTS_JSON] = stringListAdapter.toJson(sanitizedBlacklist)
            } else {
                mutable.remove(KEY_BLACKLISTED_HOSTS_JSON)
            }
            if (sanitizedHeaderRules.isNotEmpty()) {
                mutable[KEY_HEADER_RULES_JSON] = headerRuleListAdapter.toJson(sanitizedHeaderRules)
            } else {
                mutable.remove(KEY_HEADER_RULES_JSON)
            }
            mutable[KEY_FETCHED_AT_MS] = now
        }
    }

    private suspend fun resolveEffectiveConfig(prefs: Preferences): ResolvedProviderConfig {
        val bundled = cachedBundledDto
        val cachedRemoteDto = prefs[KEY_RAW_REMOTE_CONFIG_JSON]
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { configAdapter.fromJson(raw) }.getOrNull() }
        val activeDto = cachedRemoteDto ?: bundled

        val cachedBlacklist = parseStringList(prefs[KEY_BLACKLISTED_HOSTS_JSON])
        val effectiveFilters = resolveFilterRules(activeDto, extraBlacklistedHosts = cachedBlacklist)
        val effectiveDefaults = resolveDefaults(activeDto?.defaults ?: bundled?.defaults)
        applyFiltersToRuntime(effectiveFilters, effectiveDefaults)

        val effectiveDnsPresets = resolveDnsPresets(activeDto?.dns ?: bundled?.dns)
        val effectiveMetadata = resolveMetadataEndpoints(activeDto?.metadata ?: bundled?.metadata)

        val cachedHeaderRules = parseCachedHeaderRules(prefs[KEY_HEADER_RULES_JSON])
        val activeDtoHeaderRules = parseHeaderRules(activeDto?.headerRules)
        val bundledHeaderRules = parseHeaderRules(bundled?.headerRules)
        val extractorRules = extractorHeaderRules(activeDto?.onDeviceExtractors ?: bundled?.onDeviceExtractors)
        val effectiveHeaderRules = mergeHeaderRules(
            primary = when {
                cachedHeaderRules.isNotEmpty() -> cachedHeaderRules
                activeDtoHeaderRules.isNotEmpty() -> activeDtoHeaderRules
                else -> bundledHeaderRules
            },
            extractorRules = extractorRules,
        )
        latestHeaderRulesRef.set(effectiveHeaderRules)

        val devAnivexa = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerAnivexaOverride())?.trimEnd('/')
        val devMiruro = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMiruroOverride())?.trimEnd('/')
        val devTmdbProxy = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerTmdbProxyOverride())?.trimEnd('/')
        val devMoviesTv = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerMoviesAndTvOverride())?.trimEnd('/')
        val devEnrichment = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerEnrichmentProxyOverride())?.trimEnd('/')
        val devConfigUrlOverride = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(developerProvidersConfigUrlOverride())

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

        // Schema v1 onDeviceExtractors handling: if onDeviceExtractors is declared in the active config,
        // respect its explicit `enabled` flags instead of silently injecting legacy hardcoded domains.
        val usesExplicitV1Extractors = activeDto?.onDeviceExtractors != null
        val v1Extractors = extractActiveEndpointsFromV1(activeDto?.onDeviceExtractors)

        val bundledHindiMovies = resolveEndpointsFromDto(bundled?.hindiMovieDomains, defaultType = "hindi_movie")
        val bundledHindiAnime = resolveEndpointsFromDto(bundled?.hindiAnimeDomains, defaultType = "hindi_anime")
        val bundledAnimeMirrors = resolveEndpointsFromDto(bundled?.animeMirrorDomains, defaultType = "anime_mirror")
        val bundledSubtitles = resolveEndpointsFromDto(bundled?.subtitleProviders, defaultType = "subtitles")

        val cachedHindiMovies = parseCachedEndpoints(prefs[KEY_HINDI_MOVIE_DOMAINS_JSON], defaultType = "hindi_movie")
        val cachedHindiAnime = parseCachedEndpoints(prefs[KEY_HINDI_ANIME_DOMAINS_JSON], defaultType = "hindi_anime")
        val cachedAnimeMirrors = parseCachedEndpoints(prefs[KEY_ANIME_MIRROR_DOMAINS_JSON], defaultType = "anime_mirror")

        val effectiveDirectEmbeds = when {
            usesExplicitV1Extractors -> v1Extractors.directEmbeds.distinctBy { it.baseUrl.lowercase() }.sortedBy { it.priority }
            else -> emptyList()
        }
        val effectiveHindiMovies = when {
            usesExplicitV1Extractors -> (v1Extractors.hindiMovies + cachedHindiMovies).distinctBy { it.baseUrl.lowercase() }.sortedBy { it.priority }
            cachedHindiMovies.isNotEmpty() -> cachedHindiMovies
            bundledHindiMovies.isNotEmpty() -> bundledHindiMovies
            else -> DEFAULT_HINDI_MOVIE_DOMAINS
        }
        val effectiveHindiAnime = when {
            usesExplicitV1Extractors -> (v1Extractors.hindiAnime + cachedHindiAnime).distinctBy { it.baseUrl.lowercase() }.sortedBy { it.priority }
            cachedHindiAnime.isNotEmpty() -> cachedHindiAnime
            bundledHindiAnime.isNotEmpty() -> bundledHindiAnime
            else -> DEFAULT_HINDI_ANIME_DOMAINS
        }
        val effectiveAnimeMirrors = when {
            usesExplicitV1Extractors -> (v1Extractors.animeMirrors + cachedAnimeMirrors).distinctBy { it.baseUrl.lowercase() }.sortedBy { it.priority }
            cachedAnimeMirrors.isNotEmpty() -> cachedAnimeMirrors
            bundledAnimeMirrors.isNotEmpty() -> bundledAnimeMirrors
            else -> DEFAULT_ANIME_MIRROR_DOMAINS
        }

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
        val activeDtoStremio = resolveEndpointsFromDto(activeDto?.stremioAddons, defaultType = "stremio")
        val bundledStremio = resolveEndpointsFromDto(bundled?.stremioAddons, defaultType = "stremio")

        val rawUserStremioUrls = developerStremioAddonsProvider()
            .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it)?.trimEnd('/') }
            .distinct()
        val allowedUserStremioUrls = rawUserStremioUrls
            .mapNotNull { UrlSecurity.sanitizeConfiguredProviderUrlOrNull(it)?.trimEnd('/') }
            .filterNot { StreamContentFilter.isBlockedAddonHost(it) }

        val mergedStremioAddons = buildList {
            allowedUserStremioUrls.forEachIndexed { idx, manifestUrl ->
                add(
                    ResolvedProviderEndpoint(
                        id = "stremio_user_${idx + 1}",
                        type = "stremio",
                        baseUrl = manifestUrl,
                        name = "Custom Stremio #${idx + 1}",
                        roles = listOf("catalog", "meta", "stream", "subtitles"),
                        priority = idx,
                    ),
                )
            }
            val remoteOrActiveStremio = when {
                cachedRemoteDto != null -> activeDtoStremio
                cachedStremioList.isNotEmpty() -> cachedStremioList
                else -> emptyList()
            }
            remoteOrActiveStremio
                .filterNot { StreamContentFilter.isBlockedAddonEndpoint(it.id, it.baseUrl) }
                .sortedBy { it.priority }
                .forEach { ep ->
                    if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                        add(ep.copy(type = "stremio"))
                    }
                }
            cachedMovieTvList
                .filter { it.type.equals("stremio", ignoreCase = true) }
                .filterNot { StreamContentFilter.isBlockedAddonEndpoint(it.id, it.baseUrl) }
                .forEach { ep ->
                    if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                        add(ep)
                    }
                }
            if (remoteOrActiveStremio.isEmpty() && cachedMovieTvList.none { it.type.equals("stremio", ignoreCase = true) }) {
                bundledStremio.ifEmpty { DEFAULT_STREMIO_ADDON_ENDPOINTS }
                    .filterNot { StreamContentFilter.isBlockedAddonEndpoint(it.id, it.baseUrl) }
                    .sortedBy { it.priority }
                    .forEach { ep ->
                        if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                            add(ep)
                        }
                    }
            }
        }

        val cachedPluginRepoList = parseCachedEndpoints(prefs[KEY_PLUGIN_REPOS_JSON], defaultType = "js_plugin_repo")
        val activeDtoPluginRepos = resolveEndpointsFromDto(activeDto?.pluginRepositories, defaultType = "js_plugin_repo")
        val bundledPluginRepos = resolveEndpointsFromDto(bundled?.pluginRepositories, defaultType = "js_plugin_repo")

        val rawUserPluginRepoUrls = developerPluginReposProvider()
            .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it)?.trimEnd('/') }
            .distinct()
        val allowedUserPluginRepoUrls = rawUserPluginRepoUrls
            .mapNotNull { UrlSecurity.sanitizeConfiguredProviderUrlOrNull(it)?.trimEnd('/') }
            .filterNot { StreamContentFilter.isBlockedAddonHost(it) }

        val mergedPluginRepos = buildList {
            allowedUserPluginRepoUrls.forEachIndexed { idx, manifestUrl ->
                add(
                    ResolvedProviderEndpoint(
                        id = "plugin_repo_user_${idx + 1}",
                        type = "js_plugin_repo",
                        baseUrl = manifestUrl,
                        name = "Custom Plugin Repo #${idx + 1}",
                        priority = idx,
                    ),
                )
            }
            val configuredRepos = when {
                cachedRemoteDto != null && activeDto?.pluginRepositories != null -> activeDtoPluginRepos
                cachedPluginRepoList.isNotEmpty() -> cachedPluginRepoList
                bundledPluginRepos.isNotEmpty() -> bundledPluginRepos
                else -> DEFAULT_PLUGIN_REPOSITORIES
            }
            configuredRepos
                .filterNot { StreamContentFilter.isBlockedAddonEndpoint(it.id, it.baseUrl) }
                .sortedBy { it.priority }
                .forEach { ep ->
                    if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                        add(ep.copy(type = "js_plugin_repo"))
                    }
                }
        }

        val streamCapableStremio = mergedStremioAddons.filter { it.hasRole("stream") }
        val movieTvEndpoints = buildList {
            if (devMoviesTv != null) {
                add(ResolvedProviderEndpoint(id = "custom_server", type = "media_hls", baseUrl = devMoviesTv, priority = 0))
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
            streamCapableStremio.forEach { ep ->
                if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(ep)
                }
            }
            effectiveDirectEmbeds.forEach { ep ->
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
        val subtitleRoleAddons = mergedStremioAddons.filter { ep ->
            ep.roles.any { it.equals("subtitles", ignoreCase = true) }
        }
        val subtitleEndpoints = buildList<ResolvedProviderEndpoint> {
            (cachedSubtitles.ifEmpty { bundledSubtitles } + subtitleRoleAddons).forEach { ep ->
                if (none { it.baseUrl.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(ep)
                }
            }
        }

        val diagnosticStremioAddons = buildConfiguredStremioDiagnostics(
            activeDto = activeDto,
            userStremioUrls = rawUserStremioUrls,
        )
        val diagnosticPluginRepos = buildConfiguredPluginRepoDiagnostics(
            activeDto = activeDto,
            bundledDto = bundled,
            userPluginRepoUrls = rawUserPluginRepoUrls,
        )
        val diagnosticExtractors = buildConfiguredExtractorDiagnostics(activeDto, bundled)

        val hasOverride = devAnivexa != null ||
            devMiruro != null ||
            devTmdbProxy != null ||
            devMoviesTv != null ||
            devEnrichment != null ||
            devConfigUrlOverride != null ||
            allowedUserStremioUrls.isNotEmpty() ||
            allowedUserPluginRepoUrls.isNotEmpty()
        val hasRemote = cachedRemoteDto != null ||
            cachedPrimary != null ||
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

        val activeConfigUrl = devConfigUrlOverride
            ?: prefs[KEY_REMOTE_CONFIG_URL_USED]?.takeIf { it.isNotBlank() }
            ?: configUrl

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
            pluginRepositories = mergedPluginRepos,
            subtitleProviders = subtitleEndpoints,
            directEmbedMovieDomains = effectiveDirectEmbeds,
            hindiMovieDomains = effectiveHindiMovies,
            hindiAnimeDomains = effectiveHindiAnime,
            animeMirrorDomains = effectiveAnimeMirrors,
            blacklistedHosts = effectiveFilters.blockedHostKeywords,
            headerRules = effectiveHeaderRules,
            source = source,
            schemaVersion = activeDto?.schemaVersion ?: bundled?.schemaVersion ?: 1,
            updatedAt = activeDto?.updatedAt ?: bundled?.updatedAt.orEmpty(),
            fetchedAtMs = prefs[KEY_FETCHED_AT_MS] ?: 0L,
            activeConfigUrl = activeConfigUrl,
            defaults = effectiveDefaults,
            dnsPresets = effectiveDnsPresets,
            metadata = effectiveMetadata,
            filters = effectiveFilters,
            allConfiguredStremioAddons = diagnosticStremioAddons,
            allConfiguredPluginRepos = diagnosticPluginRepos,
            allConfiguredExtractors = diagnosticExtractors,
        )
    }

    private fun applyFiltersToRuntime(
        filters: ResolvedFilterRules,
        defaults: ResolvedProviderDefaults,
    ) {
        StreamContentFilter.updateDynamicFilters(
            blockedAddonIds = filters.blockedAddonIds,
            blockedHostKeywords = filters.blockedHostKeywords,
            blockedTitleKeywords = filters.blockedTitleKeywords,
            minEpisodeDurationSec = defaults.minEpisodeDurationSec,
            minMovieDurationSec = defaults.minMovieDurationSec,
            probeTimeoutMs = defaults.probeTimeoutMs,
            preferredAudioLanguages = defaults.preferredAudioLanguages,
        )
    }

    private fun resolveDefaults(dto: RemoteDefaultsDto?): ResolvedProviderDefaults {
        val base = ResolvedProviderDefaults()
        if (dto == null) return base
        return ResolvedProviderDefaults(
            preferredAudioLanguages = dto.preferredAudioLanguages
                ?.mapNotNull { it.trim().lowercase().takeIf { l -> l.isNotEmpty() } }
                ?.takeIf { it.isNotEmpty() }
                ?: base.preferredAudioLanguages,
            preferredSubtitleLanguages = dto.preferredSubtitleLanguages
                ?.mapNotNull { it.trim().lowercase().takeIf { l -> l.isNotEmpty() } }
                ?.takeIf { it.isNotEmpty() }
                ?: base.preferredSubtitleLanguages,
            probeTimeoutMs = dto.probeTimeoutMs?.coerceIn(1_500L, 22_000L) ?: base.probeTimeoutMs,
            minEpisodeDurationSec = dto.minEpisodeDurationSec?.coerceIn(30L, 1_800L) ?: base.minEpisodeDurationSec,
            minMovieDurationSec = dto.minMovieDurationSec?.coerceIn(60L, 3_600L) ?: base.minMovieDurationSec,
            dohPreset = dto.dohPreset?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: base.dohPreset,
        )
    }

    private fun resolveDnsPresets(raw: Map<String, RemoteDnsPresetDto>?): Map<String, ResolvedDnsPreset> {
        if (raw.isNullOrEmpty()) return DEFAULT_DNS_PRESETS
        val parsed = buildMap {
            raw.forEach { (key, dto) ->
                val cleanKey = key.trim().lowercase()
                val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.url) ?: return@forEach
                if (cleanKey.isNotEmpty()) {
                    put(
                        cleanKey,
                        ResolvedDnsPreset(
                            id = cleanKey,
                            url = safeUrl,
                            bootstrapIps = dto.bootstrapIps.orEmpty().map { it.trim() }.filter { it.isNotEmpty() },
                        ),
                    )
                }
            }
        }
        return parsed.ifEmpty { DEFAULT_DNS_PRESETS }
    }

    private fun resolveMetadataEndpoints(dto: RemoteMetadataConfigDto?): ResolvedMetadataEndpoints {
        val base = ResolvedMetadataEndpoints()
        if (dto == null) return base
        return ResolvedMetadataEndpoints(
            cinemetaManifest = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(dto.cinemetaManifest) ?: base.cinemetaManifest,
            animeKitsuManifest = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(dto.animeKitsuManifest) ?: base.animeKitsuManifest,
            animeIdMapUrl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(dto.animeIdMapUrl) ?: base.animeIdMapUrl,
            aniListGraphQl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(dto.aniListGraphQl) ?: base.aniListGraphQl,
        )
    }

    private fun resolveFilterRules(
        dto: RemoteProviderConfigDto?,
        extraBlacklistedHosts: List<String>,
    ): ResolvedFilterRules {
        val defaults = ResolvedFilterRules()
        val rawIds = dto?.filters?.blockedAddonIds.orEmpty()
            .mapNotNull { it.trim().lowercase().takeIf { s -> s.isNotEmpty() } }
        val rawHosts = (dto?.filters?.blockedHostKeywords.orEmpty() + dto?.blacklistedHosts.orEmpty() + extraBlacklistedHosts)
            .mapNotNull { it.trim().lowercase().takeIf { s -> s.isNotEmpty() } }
        val rawTitles = dto?.filters?.blockedTitleKeywords.orEmpty()
            .mapNotNull { it.trim().lowercase().takeIf { s -> s.isNotEmpty() } }
        return ResolvedFilterRules(
            blockedAddonIds = (defaults.blockedAddonIds + rawIds).distinct(),
            blockedHostKeywords = (defaults.blockedHostKeywords + rawHosts).distinct(),
            blockedTitleKeywords = (defaults.blockedTitleKeywords + rawTitles).distinct(),
        )
    }

    private data class ExtractedV1Buckets(
        val directEmbeds: List<ResolvedProviderEndpoint> = emptyList(),
        val hindiAnime: List<ResolvedProviderEndpoint> = emptyList(),
        val hindiMovies: List<ResolvedProviderEndpoint> = emptyList(),
        val animeMirrors: List<ResolvedProviderEndpoint> = emptyList(),
    )

    private fun extractActiveEndpointsFromV1(extractors: List<RemoteOnDeviceExtractorDto>?): ExtractedV1Buckets {
        if (extractors.isNullOrEmpty()) return ExtractedV1Buckets()
        val directEmbeds = mutableListOf<ResolvedProviderEndpoint>()
        val hindiAnime = mutableListOf<ResolvedProviderEndpoint>()
        val hindiMovies = mutableListOf<ResolvedProviderEndpoint>()
        val animeMirrors = mutableListOf<ResolvedProviderEndpoint>()

        extractors
            .sortedBy { it.priority ?: 100 }
            .forEachIndexed { idx, dto ->
                if (dto.enabled == false) return@forEachIndexed
                val safeUrl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(dto.baseUrl)?.trimEnd('/')
                    ?: return@forEachIndexed
                val cleanId = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: "extractor_${idx + 1}"
                if (StreamContentFilter.isBlockedAddonEndpoint(cleanId, safeUrl)) return@forEachIndexed
                val adapter = dto.adapter?.trim()?.lowercase().orEmpty()
                val cleanHeaders = dto.headers.orEmpty()
                    .filterKeys { it.isNotBlank() }
                    .mapValues { it.value.trim() }
                    .filterValues { it.isNotEmpty() }
                val cleanTypes = dto.types.orEmpty().mapNotNull { it.trim().lowercase().takeIf { t -> t.isNotEmpty() } }
                val cleanLangs = dto.languages.orEmpty().mapNotNull { it.trim().lowercase().takeIf { l -> l.isNotEmpty() } }
                val priority = dto.priority ?: (idx + 1)

                val targetType = when (adapter) {
                    "direct_embed_id" -> "direct_embed"
                    "hindi_anime_embed" -> "hindi_anime"
                    "hindi_multi_host" -> "hindi_movie"
                    "hianime_hls", "allanime_graphql", "consumet_anime", "gogo_anime" -> "anime_mirror"
                    else -> when {
                        "anime" in cleanTypes && "hi" in cleanLangs -> "hindi_anime"
                        "anime" in cleanTypes -> "anime_mirror"
                        else -> "hindi_movie"
                    }
                }

                val ep = ResolvedProviderEndpoint(
                    id = cleanId,
                    type = targetType,
                    baseUrl = safeUrl,
                    name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: cleanId,
                    searchPath = dto.searchPath?.trim()?.takeIf { it.isNotEmpty() },
                    languages = cleanLangs,
                    types = cleanTypes,
                    priority = priority,
                    adapter = adapter.ifEmpty { null },
                    headers = cleanHeaders,
                )

                when (targetType) {
                    "direct_embed" -> directEmbeds += ep
                    "hindi_anime" -> hindiAnime += ep
                    "hindi_movie" -> hindiMovies += ep
                    else -> animeMirrors += ep
                }
            }

        return ExtractedV1Buckets(
            directEmbeds = directEmbeds,
            hindiAnime = hindiAnime,
            hindiMovies = hindiMovies,
            animeMirrors = animeMirrors,
        )
    }

    private fun extractorHeaderRules(extractors: List<RemoteOnDeviceExtractorDto>?): List<ProviderHeaderRule> =
        extractors.orEmpty().mapNotNull { dto ->
            if (dto.enabled == false) return@mapNotNull null
            val safeUrl = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(dto.baseUrl) ?: return@mapNotNull null
            val host = runCatching { URI(safeUrl).host?.lowercase()?.trimEnd('.') }.getOrNull() ?: return@mapNotNull null
            val headers = dto.headers ?: return@mapNotNull null
            val referer = headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
            val origin = headers.entries.firstOrNull { it.key.equals("Origin", ignoreCase = true) }?.value
            val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
            val cookie = headers.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
            if (referer.isNullOrBlank() && origin.isNullOrBlank() && userAgent.isNullOrBlank() && cookie.isNullOrBlank()) {
                return@mapNotNull null
            }
            ProviderHeaderRule(
                hostPattern = host,
                referer = referer,
                origin = origin,
                userAgent = userAgent,
                cookie = cookie,
            )
        }

    private fun mergeHeaderRules(
        primary: List<ProviderHeaderRule>,
        extractorRules: List<ProviderHeaderRule>,
    ): List<ProviderHeaderRule> = buildList {
        (extractorRules + primary + DEFAULT_HEADER_RULES).forEach { rule ->
            if (none { it.hostPattern.equals(rule.hostPattern, ignoreCase = true) }) {
                add(rule)
            }
        }
    }

    private fun buildConfiguredStremioDiagnostics(
        activeDto: RemoteProviderConfigDto?,
        userStremioUrls: List<String>,
    ): List<ConfiguredProviderDiagnosticEntry> = buildList {
        userStremioUrls.forEachIndexed { idx, url ->
            val id = "stremio_user_${idx + 1}"
            add(
                ConfiguredProviderDiagnosticEntry(
                    id = id,
                    name = "User Addon #${idx + 1}",
                    category = "stremio_addon",
                    url = url,
                    enabled = true,
                    priority = idx,
                    roles = listOf("catalog", "meta", "stream", "subtitles"),
                    isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(url),
                    isBlocked = StreamContentFilter.isBlockedAddonEndpoint(id, url),
                    isUserAdded = true,
                ),
            )
        }
        val rawAddons = activeDto?.stremioAddons.orEmpty()
        if (rawAddons.isEmpty()) {
            DEFAULT_STREMIO_ADDON_ENDPOINTS.forEachIndexed { idx, ep ->
                if (none { it.url.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(
                        ConfiguredProviderDiagnosticEntry(
                            id = ep.id,
                            name = ep.name ?: ep.id,
                            category = "stremio_addon",
                            url = ep.baseUrl,
                            enabled = true,
                            priority = ep.priority.takeIf { it < 100 } ?: (idx + 1),
                            roles = ep.roles,
                            types = ep.types,
                            languages = ep.languages,
                            isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(ep.baseUrl),
                            isBlocked = StreamContentFilter.isBlockedAddonEndpoint(ep.id, ep.baseUrl),
                        ),
                    )
                }
            }
        } else {
            rawAddons.forEachIndexed { idx, raw ->
                val entry = parseDiagnosticStremioEntry(raw, idx) ?: return@forEachIndexed
                if (none { it.id.equals(entry.id, ignoreCase = true) && it.url.equals(entry.url, ignoreCase = true) }) {
                    add(entry)
                }
            }
        }
    }.sortedBy { it.priority }

    private fun parseDiagnosticStremioEntry(raw: Any, idx: Int): ConfiguredProviderDiagnosticEntry? {
        return when (raw) {
            is String -> {
                val url = raw.trim()
                val id = "stremio_${idx + 1}"
                ConfiguredProviderDiagnosticEntry(
                    id = id,
                    name = id,
                    category = "stremio_addon",
                    url = url,
                    enabled = true,
                    priority = idx + 1,
                    isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(url),
                    isBlocked = StreamContentFilter.isBlockedAddonEndpoint(id, url),
                )
            }
            is RemoteProviderEndpointDto -> {
                val url = (raw.manifestUrl ?: raw.baseUrl ?: raw.url).orEmpty().trim()
                val id = raw.id?.trim()?.takeIf { it.isNotEmpty() } ?: "stremio_${idx + 1}"
                ConfiguredProviderDiagnosticEntry(
                    id = id,
                    name = raw.name?.trim()?.takeIf { it.isNotEmpty() } ?: id,
                    category = "stremio_addon",
                    url = url,
                    enabled = raw.enabled ?: true,
                    priority = raw.priority ?: (idx + 1),
                    roles = raw.roles.orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() },
                    types = raw.types.orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() },
                    languages = raw.languages.orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() },
                    isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(url),
                    isBlocked = StreamContentFilter.isBlockedAddonEndpoint(id, url),
                )
            }
            is Map<*, *> -> {
                val url = ((raw["manifestUrl"] as? String)
                    ?: (raw["baseUrl"] as? String)
                    ?: (raw["url"] as? String)).orEmpty().trim()
                val id = (raw["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "stremio_${idx + 1}"
                val name = (raw["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: id
                val enabled = (raw["enabled"] as? Boolean) ?: true
                val priority = (raw["priority"] as? Number)?.toInt() ?: (idx + 1)
                val roles = (raw["roles"] as? List<*>)?.mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { r -> r.isNotEmpty() } }.orEmpty()
                val types = (raw["types"] as? List<*>)?.mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { t -> t.isNotEmpty() } }.orEmpty()
                val languages = (raw["languages"] as? List<*>)?.mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { l -> l.isNotEmpty() } }.orEmpty()
                ConfiguredProviderDiagnosticEntry(
                    id = id,
                    name = name,
                    category = "stremio_addon",
                    url = url,
                    enabled = enabled,
                    priority = priority,
                    roles = roles,
                    types = types,
                    languages = languages,
                    isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(url),
                    isBlocked = StreamContentFilter.isBlockedAddonEndpoint(id, url),
                )
            }
            else -> null
        }
    }

    private fun buildConfiguredPluginRepoDiagnostics(
        activeDto: RemoteProviderConfigDto?,
        bundledDto: RemoteProviderConfigDto?,
        userPluginRepoUrls: List<String>,
    ): List<ConfiguredProviderDiagnosticEntry> = buildList {
        userPluginRepoUrls.forEachIndexed { idx, url ->
            val id = "plugin_repo_user_${idx + 1}"
            add(
                ConfiguredProviderDiagnosticEntry(
                    id = id,
                    name = "Custom Plugin Repo #${idx + 1}",
                    category = "js_plugin_repo",
                    url = url,
                    enabled = true,
                    priority = idx,
                    isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(url),
                    isBlocked = StreamContentFilter.isBlockedAddonEndpoint(id, url),
                    isUserAdded = true,
                ),
            )
        }
        val rawRepos = activeDto?.pluginRepositories ?: bundledDto?.pluginRepositories.orEmpty()
        if (rawRepos.isEmpty()) {
            DEFAULT_PLUGIN_REPOSITORIES.forEachIndexed { idx, ep ->
                if (none { it.url.equals(ep.baseUrl, ignoreCase = true) }) {
                    add(
                        ConfiguredProviderDiagnosticEntry(
                            id = ep.id,
                            name = ep.name ?: ep.id,
                            category = "js_plugin_repo",
                            url = ep.baseUrl,
                            enabled = true,
                            priority = ep.priority.takeIf { it < 100 } ?: (idx + 1),
                            isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(ep.baseUrl),
                            isBlocked = StreamContentFilter.isBlockedAddonEndpoint(ep.id, ep.baseUrl),
                        ),
                    )
                }
            }
        } else {
            rawRepos.forEachIndexed { idx, raw ->
                val parsed = parseDiagnosticStremioEntry(raw, idx)
                    ?.copy(category = "js_plugin_repo")
                    ?: return@forEachIndexed
                if (none { it.url.equals(parsed.url, ignoreCase = true) }) {
                    add(parsed)
                }
            }
        }
    }.sortedBy { it.priority }

    private fun buildConfiguredExtractorDiagnostics(
        activeDto: RemoteProviderConfigDto?,
        bundledDto: RemoteProviderConfigDto? = null,
    ): List<ConfiguredProviderDiagnosticEntry> =
        (activeDto?.onDeviceExtractors ?: bundledDto?.onDeviceExtractors).orEmpty().mapIndexed { idx, dto ->
            val id = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: "extractor_${idx + 1}"
            val url = dto.baseUrl?.trim().orEmpty()
            ConfiguredProviderDiagnosticEntry(
                id = id,
                name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: id,
                category = "on_device_extractor",
                url = url,
                enabled = dto.enabled ?: true,
                priority = dto.priority ?: (idx + 1),
                types = dto.types.orEmpty().mapNotNull { it.trim().lowercase().takeIf { t -> t.isNotEmpty() } },
                languages = dto.languages.orEmpty().mapNotNull { it.trim().lowercase().takeIf { l -> l.isNotEmpty() } },
                adapter = dto.adapter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
                headers = dto.headers.orEmpty(),
                isPlaceholder = UrlSecurity.isPlaceholderProviderUrl(url),
                isBlocked = StreamContentFilter.isBlockedAddonEndpoint(id, url),
            )
        }.sortedBy { it.priority }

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
            roles = dto.roles.orEmpty(),
            types = dto.types.orEmpty(),
            priority = dto.priority ?: 100,
            adapter = dto.adapter,
            headers = dto.headers.orEmpty(),
        )
    }.sortedBy { it.priority }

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
                    priority = idx + 1,
                )
            }

            is RemoteProviderEndpointDto -> {
                if (entry.enabled == false) return@mapIndexedNotNull null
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
                    enabled = true,
                    priority = entry.priority ?: (idx + 1),
                    roles = entry.roles?.mapNotNull { it.trim().lowercase().takeIf { r -> r.isNotEmpty() } },
                    types = entry.types?.mapNotNull { it.trim().lowercase().takeIf { t -> t.isNotEmpty() } },
                    adapter = entry.adapter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
                    headers = entry.headers,
                )
            }

            is Map<*, *> -> {
                val enabled = (entry["enabled"] as? Boolean) ?: true
                if (!enabled) return@mapIndexedNotNull null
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
                val cleanRoles = (entry["roles"] as? List<*>)
                    ?.mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { r -> r.isNotEmpty() } }
                val cleanTypes = (entry["types"] as? List<*>)
                    ?.mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { t -> t.isNotEmpty() } }
                val cleanPriority = (entry["priority"] as? Number)?.toInt() ?: (idx + 1)
                val cleanAdapter = (entry["adapter"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                @Suppress("UNCHECKED_CAST")
                val cleanHeaders = (entry["headers"] as? Map<*, *>)
                    ?.mapNotNull { (k, v) ->
                        val ks = (k as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val vs = (v as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        ks to vs
                    }?.toMap()
                RemoteProviderEndpointDto(
                    id = cleanId,
                    type = cleanType,
                    name = cleanName,
                    baseUrl = safeUrl,
                    searchPath = cleanSearchPath,
                    languages = cleanLangs,
                    enabled = true,
                    priority = cleanPriority,
                    roles = cleanRoles,
                    types = cleanTypes,
                    adapter = cleanAdapter,
                    headers = cleanHeaders,
                )
            }

            else -> null
        }
    }.distinctBy { it.baseUrl?.lowercase() }
        .filterNot { StreamContentFilter.isBlockedAddonEndpoint(it.id, it.baseUrl) }
        .sortedBy { it.priority ?: 100 }

    private fun parseCachedEndpoints(
        rawJson: String?,
        defaultType: String,
    ): List<ResolvedProviderEndpoint> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            endpointListAdapter.fromJson(rawJson).orEmpty().mapIndexedNotNull { idx, dto ->
                if (dto.enabled == false) return@mapIndexedNotNull null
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
                    roles = dto.roles.orEmpty(),
                    types = dto.types.orEmpty(),
                    priority = dto.priority ?: (idx + 1),
                    adapter = dto.adapter,
                    headers = dto.headers.orEmpty(),
                )
            }
        }.getOrDefault(emptyList()).sortedBy { it.priority }
    }

    private fun ResolvedProviderEndpoint.toDto(): RemoteProviderEndpointDto = RemoteProviderEndpointDto(
        id = id,
        type = type,
        name = name,
        baseUrl = baseUrl,
        searchPath = searchPath,
        languages = languages,
        enabled = true,
        priority = priority,
        roles = roles,
        types = types,
        adapter = adapter,
        headers = headers.takeIf { it.isNotEmpty() },
    )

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

    private fun fetchRemoteConfigFromNetwork(
        targetUrl: String,
        ifNoneMatchEtag: String?,
    ): RemoteFetchResult {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(targetUrl) ?: return RemoteFetchResult.Failed
        return try {
            val requestBuilder = Request.Builder()
                .url(safeUrl)
                .header("Accept", "application/json")
                .get()
            if (!ifNoneMatchEtag.isNullOrBlank()) {
                requestBuilder.header("If-None-Match", ifNoneMatchEtag)
            }
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (response.code == 304) {
                    return RemoteFetchResult.NotModified(
                        etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() } ?: ifNoneMatchEtag,
                    )
                }
                if (!response.isSuccessful) {
                    AppLogger.w("RemoteProviderConfig", "Remote config HTTP ${response.code} from $safeUrl")
                    return RemoteFetchResult.Failed
                }
                val body = response.body?.string() ?: return RemoteFetchResult.Failed
                val parsed = configAdapter.fromJson(body) ?: return RemoteFetchResult.Failed
                val responseEtag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                RemoteFetchResult.Updated(dto = parsed, rawJson = body, etag = responseEtag)
            }
        } catch (e: Exception) {
            AppLogger.w("RemoteProviderConfig", "Remote config fetch skipped; using bundled/cached config", e)
            RemoteFetchResult.Failed
        }
    }

    companion object {
        const val BUNDLED_ASSET_FILENAME: String = "providers.json"
        const val DEFAULT_CACHE_TTL_MS: Long = 15L * 60L * 1000L
        const val DEFAULT_ANIVEXA_BASE_URL: String = ""

        fun isLegacyRenderHost(url: String?): Boolean {
            val lower = url?.trim()?.lowercase().orEmpty()
            return lower.contains("onrender.com") || lower.contains("anivexa-api-wd1r")
        }

        val DEFAULT_DNS_PRESETS: Map<String, ResolvedDnsPreset> = mapOf(
            "cloudflare" to ResolvedDnsPreset(
                id = "cloudflare",
                url = "https://cloudflare-dns.com/dns-query",
                bootstrapIps = listOf("1.1.1.1", "1.0.0.1"),
            ),
            "google" to ResolvedDnsPreset(
                id = "google",
                url = "https://dns.google/dns-query",
                bootstrapIps = listOf("8.8.8.8", "8.8.4.4"),
            ),
            "adguard" to ResolvedDnsPreset(
                id = "adguard",
                url = "https://dns.adguard-dns.com/dns-query",
                bootstrapIps = listOf("94.140.14.14", "94.140.15.15"),
            ),
        )

        val DEFAULT_HEADER_RULES: List<ProviderHeaderRule> = listOf(
            ProviderHeaderRule(
                hostPattern = "megacloud",
                referer = "https://megacloud.blog/",
                origin = "https://megacloud.blog",
            ),
            ProviderHeaderRule(
                hostPattern = "vidcloud",
                referer = "https://vidcloud.co/",
                origin = "https://vidcloud.co",
            ),
            ProviderHeaderRule(
                hostPattern = "filemoon",
                referer = "https://filemoon.sx/",
                origin = "https://filemoon.sx",
            ),
            ProviderHeaderRule(
                hostPattern = "streamwish",
                referer = "https://streamwish.to/",
                origin = "https://streamwish.to",
            ),
        )

        val DEFAULT_PLUGIN_REPOSITORIES: List<ResolvedProviderEndpoint> = listOf(
            ResolvedProviderEndpoint(
                id = "cb_providers",
                type = "js_plugin_repo",
                baseUrl = "https://raw.githubusercontent.com/SA7ANI/cb-providers/main/manifest.json",
                name = "CB Providers (Nuvio JS)",
                priority = 1,
            ),
            ResolvedProviderEndpoint(
                id = "all_in_one_nuvio",
                type = "js_plugin_repo",
                baseUrl = "https://raw.githubusercontent.com/NuvioPlugin/All-in-One-Nuvio/refs/heads/main/manifest.json",
                name = "All-in-One Nuvio (Nuvio JS)",
                priority = 2,
            ),
        )

        val DEFAULT_STREMIO_ADDON_ENDPOINTS: List<ResolvedProviderEndpoint> = listOf(
            ResolvedProviderEndpoint(
                id = "webstreamr_mbg",
                type = "stremio",
                baseUrl = "https://87d6a6ef6b58-webstreamrmbg.baby-beamup.club/manifest.json",
                name = "WebStreamr MBG",
                languages = listOf("hi", "en", "ja"),
                roles = listOf("stream"),
                types = listOf("movie", "series", "anime"),
                priority = 1,
            ),
            ResolvedProviderEndpoint(
                id = "india_streams",
                type = "stremio",
                baseUrl = "https://indiastreams.rdata.in/manifest.json",
                name = "IndiaStreams",
                languages = listOf("hi", "en", "ta", "te"),
                roles = listOf("catalog"),
                types = listOf("movie", "series"),
                priority = 1,
            ),
            ResolvedProviderEndpoint(
                id = "desiflix",
                type = "stremio",
                baseUrl = "https://manifest.desitvhub.eu.org/manifest.json",
                name = "DesiFlix",
                languages = listOf("hi", "en"),
                roles = listOf("catalog", "meta", "stream"),
                types = listOf("movie", "series"),
                priority = 2,
            ),
            ResolvedProviderEndpoint(
                id = "opensubtitles_v3",
                type = "stremio",
                baseUrl = "https://opensubtitles-v3.strem.io/manifest.json",
                name = "OpenSubtitles v3",
                languages = listOf("en", "hi"),
                roles = listOf("subtitles"),
                types = listOf("movie", "series", "anime"),
                priority = 1,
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

        private val KEY_RAW_REMOTE_CONFIG_JSON = stringPreferencesKey("remote_provider_raw_config_json")
        private val KEY_REMOTE_CONFIG_URL_USED = stringPreferencesKey("remote_provider_config_url_used")
        private val KEY_REMOTE_CONFIG_ETAG = stringPreferencesKey("remote_provider_config_etag")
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
        private val KEY_PLUGIN_REPOS_JSON = stringPreferencesKey("remote_plugin_repos_json")
        private val KEY_SUBTITLE_PROVIDERS_JSON = stringPreferencesKey("remote_subtitle_providers_json")
        private val KEY_HINDI_MOVIE_DOMAINS_JSON = stringPreferencesKey("remote_hindi_movie_domains_json")
        private val KEY_HINDI_ANIME_DOMAINS_JSON = stringPreferencesKey("remote_hindi_anime_domains_json")
        private val KEY_ANIME_MIRROR_DOMAINS_JSON = stringPreferencesKey("remote_anime_mirror_domains_json")
        private val KEY_BLACKLISTED_HOSTS_JSON = stringPreferencesKey("remote_blacklisted_hosts_json")
        private val KEY_HEADER_RULES_JSON = stringPreferencesKey("remote_header_rules_json")
        private val KEY_FETCHED_AT_MS = longPreferencesKey("remote_config_fetched_at_ms")
    }
}
