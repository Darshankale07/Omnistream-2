package com.example.data.remote.provider.jsplugin

import android.content.Context
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.provider.awaitCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class JsPluginRepoEndpoint(
    val id: String,
    val manifestUrl: String,
    val priority: Int = 1,
    val isUserAdded: Boolean = false,
    val fallbackUrl: String? = null,
)

sealed interface ScriptLoadResult {
    data class Success(val script: String, val fromCache: Boolean) : ScriptLoadResult
    data class Failed(val errorMessage: String) : ScriptLoadResult
}

/**
 * Fetches Nuvio-compatible JS plugin repository manifests (`SA7ANI/cb-providers`,
 * plus custom user-added GitHub repos) with automatic jsDelivr mirror fallback and caches
 * downloaded `.js` scraper scripts locally in `filesDir/js_plugins/` with a 12-hour TTL.
 */
class JsPluginRepository(
    private val cacheRootDir: File,
    baseHttpClient: OkHttpClient,
    private val repoEndpointsProvider: suspend () -> List<JsPluginRepoEndpoint>,
    private val disabledPluginIdsProvider: suspend () -> Set<String> = { emptySet() },
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        httpClient: OkHttpClient,
        remoteProviderConfigRepository: RemoteProviderConfigRepository,
        disabledPluginIdsProvider: suspend () -> Set<String>,
        userAddedRepoUrlsProvider: suspend () -> List<String>,
    ) : this(
        cacheRootDir = File(context.filesDir, "js_plugins"),
        baseHttpClient = httpClient,
        repoEndpointsProvider = {
            val userUrls = userAddedRepoUrlsProvider()
                .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it) }
                .toSet()
            remoteProviderConfigRepository.getPluginRepositoryEndpoints().map { ep ->
                JsPluginRepoEndpoint(
                    id = ep.id,
                    manifestUrl = ep.baseUrl,
                    priority = ep.priority,
                    isUserAdded = ep.baseUrl in userUrls || ep.id.startsWith("user_plugin_repo"),
                    fallbackUrl = ep.fallbackUrl,
                )
            }
        },
        disabledPluginIdsProvider = disabledPluginIdsProvider,
    )

    private val fetchClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(6_000L, TimeUnit.MILLISECONDS)
        .readTimeout(10_000L, TimeUnit.MILLISECONDS)
        .callTimeout(10_000L, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(false)
        .build()

    private val catalogMutex = Mutex()
    private val scriptMemoryCache = ConcurrentHashMap<String, CachedTextEntry>()

    @Volatile
    private var cachedSnapshot: JsPluginCatalogSnapshot? = null

    @Volatile
    private var lastCatalogLoadedAtMs: Long = 0L

    private data class CachedTextEntry(
        val content: String,
        val fetchedAtMs: Long,
    )

    suspend fun loadCatalog(forceRefresh: Boolean = false): JsPluginCatalogSnapshot = withContext(Dispatchers.IO) {
        val now = clock()
        val disabledIds = try {
            disabledPluginIdsProvider()
                .map { it.trim().lowercase() }
                .toSet()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLogger.w("JsPluginRepository", "Failed reading disabled plugin IDs", e)
            emptySet()
        }

        if (!forceRefresh) {
            val existing = cachedSnapshot
            if (existing != null && (now - lastCatalogLoadedAtMs) < cacheTtlMs) {
                return@withContext applyDisabledState(existing, disabledIds)
            }
        }

        catalogMutex.withLock {
            val recheckNow = clock()
            if (!forceRefresh) {
                val existing = cachedSnapshot
                if (existing != null && (recheckNow - lastCatalogLoadedAtMs) < cacheTtlMs) {
                    return@withLock applyDisabledState(existing, disabledIds)
                }
            }

            ensureCacheDir()
            val endpoints = try {
                repoEndpointsProvider().sortedBy { it.priority }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val detail = formatErrorReason(e, fallback = "Failed to load plugin repository list")
                AppLogger.w("JsPluginRepository", "Failed loading JS plugin repository endpoints: $detail", e)
                return@withLock JsPluginCatalogSnapshot(
                    repositories = listOf(
                        JsPluginRepoStatus(
                            repoId = "repo_endpoints_error",
                            displayName = "Plugin Repositories",
                            manifestUrl = "",
                            isLoaded = false,
                            errorMessage = detail,
                        ),
                    ),
                    plugins = emptyList(),
                )
            }

            val results = coroutineScope {
                endpoints.map { endpoint ->
                    async(Dispatchers.IO) {
                        fetchRepositoryManifest(endpoint, forceRefresh, recheckNow)
                    }
                }.awaitAll()
            }

            val repoStatuses = mutableListOf<JsPluginRepoStatus>()
            val allPlugins = mutableListOf<LoadedJsPluginInfo>()
            val seenScriptUrls = HashSet<String>()
            val seenPluginIds = HashSet<String>()
            val seenPluginNames = HashSet<String>()

            results.forEach { (status, manifest) ->
                val manifestPlugins = manifest?.plugins.orEmpty()
                var enabledCount = 0
                manifestPlugins.forEach { desc ->
                    val idKey = desc.normalizedIdKey()
                    val nameKey = desc.normalizedNameKey()
                    if (desc.scriptUrl in seenScriptUrls ||
                        (idKey.isNotEmpty() && idKey in seenPluginIds) ||
                        (nameKey.isNotEmpty() && nameKey in seenPluginNames)
                    ) {
                        return@forEach
                    }
                    if (desc.enabledInManifest) {
                        seenScriptUrls.add(desc.scriptUrl)
                        if (idKey.isNotEmpty()) seenPluginIds.add(idKey)
                        if (nameKey.isNotEmpty()) seenPluginNames.add(nameKey)
                    }
                    val enabledByUser = !isPluginDisabled(desc, disabledIds)
                    if (desc.enabledInManifest && enabledByUser) enabledCount++
                    allPlugins += LoadedJsPluginInfo(
                        descriptor = desc,
                        isEnabledByUser = enabledByUser,
                        isScriptCached = scriptFileFor(desc.scriptUrl).isFile,
                    )
                }
                repoStatuses += status.copy(
                    pluginCount = manifestPlugins.size,
                    enabledPluginCount = enabledCount,
                )
            }

            val sortedPlugins = allPlugins.sortedWith(
                compareBy<LoadedJsPluginInfo> { it.descriptor.priorityRank() }
                    .thenBy { it.descriptor.name.lowercase() },
            )

            val snapshot = JsPluginCatalogSnapshot(
                repositories = repoStatuses,
                plugins = sortedPlugins,
            )
            cachedSnapshot = snapshot
            lastCatalogLoadedAtMs = recheckNow
            snapshot
        }
    }

    suspend fun getActivePlugins(forceRefresh: Boolean = false): List<NuvioPluginDescriptor> =
        loadCatalog(forceRefresh = forceRefresh).plugins
            .filter { it.isActive }
            .map { it.descriptor }

    suspend fun loadScriptSource(
        plugin: NuvioPluginDescriptor,
        forceRefresh: Boolean = false,
    ): String? = (loadScriptSourceDetailed(plugin, forceRefresh) as? ScriptLoadResult.Success)?.script

    suspend fun loadScriptSourceDetailed(
        plugin: NuvioPluginDescriptor,
        forceRefresh: Boolean = false,
    ): ScriptLoadResult = withContext(Dispatchers.IO) {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(plugin.scriptUrl)
            ?: return@withContext ScriptLoadResult.Failed("Invalid or non-HTTPS script URL")
        val now = clock()

        if (!forceRefresh) {
            scriptMemoryCache[safeUrl]?.let { mem ->
                if ((now - mem.fetchedAtMs) < cacheTtlMs && mem.content.isNotBlank()) {
                    return@withContext ScriptLoadResult.Success(mem.content, fromCache = true)
                }
            }
            val diskFile = scriptFileFor(safeUrl)
            if (diskFile.isFile && (now - diskFile.lastModified()) < cacheTtlMs) {
                val cached = try {
                    diskFile.readText()
                } catch (e: Exception) {
                    AppLogger.w("JsPluginRepository", "Failed reading cached script for ${plugin.id}", e)
                    null
                }
                if (!cached.isNullOrBlank()) {
                    scriptMemoryCache[safeUrl] = CachedTextEntry(cached, diskFile.lastModified())
                    return@withContext ScriptLoadResult.Success(cached, fromCache = true)
                }
            }
        }

        val networkError: String? = try {
            val fetched = downloadTextOrThrow(safeUrl)
            ensureCacheDir()
            val diskFile = scriptFileFor(safeUrl)
            try {
                diskFile.writeText(fetched)
                diskFile.setLastModified(now)
            } catch (e: Exception) {
                AppLogger.w("JsPluginRepository", "Failed writing script cache file for ${plugin.id}", e)
            }
            scriptMemoryCache[safeUrl] = CachedTextEntry(fetched, now)
            return@withContext ScriptLoadResult.Success(fetched, fromCache = false)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val reason = formatErrorReason(e, fallback = "Failed to fetch script")
            AppLogger.w("JsPluginRepository", "Script fetch failed for $safeUrl: $reason", e)
            reason
        }

        // Offline fallback: return stale cached script if present
        val staleFile = scriptFileFor(safeUrl)
        if (staleFile.isFile) {
            val staleText = try {
                staleFile.readText().takeIf { it.isNotBlank() }
            } catch (e: Exception) {
                AppLogger.w("JsPluginRepository", "Failed reading stale script cache for ${plugin.id}", e)
                null
            }
            if (staleText != null) {
                return@withContext ScriptLoadResult.Success(staleText, fromCache = true)
            }
        }
        val staleMem = scriptMemoryCache[safeUrl]?.content?.takeIf { it.isNotBlank() }
        if (staleMem != null) {
            return@withContext ScriptLoadResult.Success(staleMem, fromCache = true)
        }
        ScriptLoadResult.Failed(networkError ?: "Script download failed")
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        scriptMemoryCache.clear()
        cachedSnapshot = null
        lastCatalogLoadedAtMs = 0L
        runCatching {
            if (cacheRootDir.exists()) {
                cacheRootDir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    private suspend fun fetchRepositoryManifest(
        endpoint: JsPluginRepoEndpoint,
        forceRefresh: Boolean,
        nowMs: Long,
    ): Pair<JsPluginRepoStatus, NuvioRepoManifest?> {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.manifestUrl)
            ?: return JsPluginRepoStatus(
                repoId = endpoint.id,
                displayName = endpoint.id,
                manifestUrl = endpoint.manifestUrl,
                isUserAdded = endpoint.isUserAdded,
                isLoaded = false,
                errorMessage = "Invalid or non-HTTPS manifest URL",
            ) to null

        val manifestFile = manifestFileFor(safeUrl)
        val safeFallbackUrl = UrlSecurity.sanitizeHttpsUrlOrNull(endpoint.fallbackUrl)
            ?.takeUnless { it.equals(safeUrl, ignoreCase = true) }
        var effectiveManifestUrl = safeUrl
        var rawJson: String? = null
        var syncedAt = nowMs
        var fetchError: String? = null

        if (!forceRefresh && manifestFile.isFile && (nowMs - manifestFile.lastModified()) < cacheTtlMs) {
            rawJson = try {
                manifestFile.readText().takeIf { it.isNotBlank() }
            } catch (e: Exception) {
                AppLogger.w("JsPluginRepository", "Failed reading cached manifest for ${endpoint.id}", e)
                null
            }
            syncedAt = manifestFile.lastModified()
        }

        if (rawJson == null) {
            try {
                rawJson = downloadTextOrThrow(safeUrl)
                ensureCacheDir()
                try {
                    manifestFile.writeText(rawJson)
                    manifestFile.setLastModified(nowMs)
                } catch (e: Exception) {
                    AppLogger.w("JsPluginRepository", "Failed caching manifest for ${endpoint.id}", e)
                }
                syncedAt = nowMs
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                fetchError = formatErrorReason(e, fallback = "Failed to fetch manifest")
                AppLogger.w("JsPluginRepository", "Manifest fetch failed for $safeUrl: $fetchError", e)
                if (safeFallbackUrl != null) {
                    try {
                        rawJson = downloadTextOrThrow(safeFallbackUrl)
                        effectiveManifestUrl = safeFallbackUrl
                        fetchError = null
                        ensureCacheDir()
                        try {
                            manifestFile.writeText(rawJson)
                            manifestFile.setLastModified(nowMs)
                        } catch (eWrite: Exception) {
                            AppLogger.w("JsPluginRepository", "Failed caching fallback manifest for ${endpoint.id}", eWrite)
                        }
                        syncedAt = nowMs
                    } catch (ce2: CancellationException) {
                        throw ce2
                    } catch (e2: Exception) {
                        val fallbackErr = formatErrorReason(e2, fallback = "Fallback failed")
                        AppLogger.w("JsPluginRepository", "Fallback manifest fetch failed for $safeFallbackUrl: $fallbackErr", e2)
                        fetchError = "$fetchError (fallback: $fallbackErr)"
                    }
                }
                // Offline fallback to stale disk manifest
                if (rawJson == null && manifestFile.isFile) {
                    rawJson = try {
                        manifestFile.readText().takeIf { it.isNotBlank() }
                    } catch (eRead: Exception) {
                        AppLogger.w("JsPluginRepository", "Failed reading stale manifest for ${endpoint.id}", eRead)
                        null
                    }
                    syncedAt = manifestFile.lastModified()
                }
            }
        }

        if (rawJson.isNullOrBlank()) {
            return JsPluginRepoStatus(
                repoId = endpoint.id,
                displayName = endpoint.id,
                manifestUrl = safeUrl,
                isUserAdded = endpoint.isUserAdded,
                isLoaded = false,
                errorMessage = fetchError ?: "Empty manifest response",
            ) to null
        }

        return try {
            val parsed = NuvioManifestParser.parseRepositoryManifest(
                repoId = endpoint.id,
                manifestUrl = effectiveManifestUrl,
                rawJson = rawJson,
            )
            JsPluginRepoStatus(
                repoId = endpoint.id,
                displayName = parsed.name,
                manifestUrl = safeUrl,
                isUserAdded = endpoint.isUserAdded,
                isLoaded = true,
                pluginCount = parsed.plugins.size,
                lastSyncedAtMs = syncedAt,
                errorMessage = fetchError?.let { "Using cached manifest ($it)" },
            ) to parsed
        } catch (e: Exception) {
            AppLogger.w("JsPluginRepository", "Manifest parse failed for $effectiveManifestUrl", e)
            JsPluginRepoStatus(
                repoId = endpoint.id,
                displayName = endpoint.id,
                manifestUrl = safeUrl,
                isUserAdded = endpoint.isUserAdded,
                isLoaded = false,
                errorMessage = "Invalid manifest JSON: ${e.message}",
            ) to null
        }
    }

    private fun formatErrorReason(e: Throwable, fallback: String): String {
        val msg = e.message?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
        return msg ?: e.javaClass.simpleName.ifBlank { fallback }
    }

    private suspend fun downloadTextOrThrow(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        fetchClient.newCall(request).awaitCancellable().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) throw IllegalStateException("Empty response")
            return body
        }
    }

    private fun applyDisabledState(
        snapshot: JsPluginCatalogSnapshot,
        disabledIds: Set<String>,
    ): JsPluginCatalogSnapshot {
        val updatedPlugins = snapshot.plugins.map { info ->
            info.copy(
                isEnabledByUser = !isPluginDisabled(info.descriptor, disabledIds),
                isScriptCached = scriptFileFor(info.descriptor.scriptUrl).isFile,
            )
        }
        val enabledPerRepo = updatedPlugins
            .filter { it.isActive }
            .groupingBy { it.descriptor.repoId }
            .eachCount()
        val updatedRepos = snapshot.repositories.map { repo ->
            repo.copy(enabledPluginCount = enabledPerRepo[repo.repoId] ?: 0)
        }
        return JsPluginCatalogSnapshot(
            repositories = updatedRepos,
            plugins = updatedPlugins,
        )
    }

    private fun isPluginDisabled(descriptor: NuvioPluginDescriptor, disabledIds: Set<String>): Boolean =
        descriptor.qualifiedId in disabledIds || descriptor.id.lowercase() in disabledIds

    private fun ensureCacheDir() {
        if (!cacheRootDir.exists()) {
            cacheRootDir.mkdirs()
        }
    }

    private fun manifestFileFor(url: String): File =
        File(cacheRootDir, "manifest_${sha256Short(url)}.json")

    private fun scriptFileFor(url: String): File =
        File(cacheRootDir, "script_${sha256Short(url)}.js")

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS: Long = 12L * 60L * 60L * 1000L
    }
}
