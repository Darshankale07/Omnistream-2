package com.example.data.remote.provider

import com.example.anime.data.remote.config.ConfiguredProviderDiagnosticEntry
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.data.remote.config.ResolvedFilterRules
import com.example.anime.data.remote.config.ResolvedProviderDefaults
import com.example.core.UrlSecurity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class ProviderHealthItemStatus {
    HEALTHY,
    DEGRADED,
    OFFLINE,
    DISABLED,
    NEEDS_DOMAIN,
    BLOCKED,
}

enum class ProviderHealthCategory(val displayTitle: String) {
    DNS("Encrypted DNS"),
    METADATA("Metadata Sources"),
    STREMIO_ADDON("Stremio Addons"),
    ON_DEVICE_EXTRACTOR("On-Device Extractors"),
}

data class ProviderHealthCheckItem(
    val id: String,
    val name: String,
    val category: ProviderHealthCategory,
    val status: ProviderHealthItemStatus,
    val url: String,
    val latencyMs: Long? = null,
    val httpStatus: Int? = null,
    val detail: String,
    val roles: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val priority: Int? = null,
    val adapter: String? = null,
    val healthScore: Double? = null,
    val isUserAdded: Boolean = false,
    val isTimeout: Boolean = false,
) {
    val compactStatusBadge: String
        get() = when (status) {
            ProviderHealthItemStatus.HEALTHY,
            ProviderHealthItemStatus.DEGRADED,
            -> "OK"
            ProviderHealthItemStatus.OFFLINE -> when {
                isTimeout || detail.contains("Timed out", ignoreCase = true) -> "Timeout"
                httpStatus != null -> httpStatus.toString()
                else -> "Error"
            }
            ProviderHealthItemStatus.DISABLED -> "Disabled"
            ProviderHealthItemStatus.NEEDS_DOMAIN -> "Needs Domain"
            ProviderHealthItemStatus.BLOCKED -> "Blocked"
        }
}

data class ProviderHealthReport(
    val configSource: ProviderConfigSource,
    val schemaVersion: Int,
    val updatedAt: String,
    val lastSyncedAtMs: Long,
    val activeConfigUrl: String,
    val activeDohPreset: String,
    val defaults: ResolvedProviderDefaults,
    val filters: ResolvedFilterRules,
    val items: List<ProviderHealthCheckItem>,
    val checkedAtMs: Long,
) {
    val healthyCount: Int
        get() = items.count { it.status == ProviderHealthItemStatus.HEALTHY || it.status == ProviderHealthItemStatus.DEGRADED }

    val offlineCount: Int
        get() = items.count { it.status == ProviderHealthItemStatus.OFFLINE }

    val inactiveOrPlaceholderCount: Int
        get() = items.count { it.status == ProviderHealthItemStatus.DISABLED || it.status == ProviderHealthItemStatus.NEEDS_DOMAIN }

    val blockedCount: Int
        get() = items.count { it.status == ProviderHealthItemStatus.BLOCKED }

    val providerItems: List<ProviderHealthCheckItem>
        get() = items.filter {
            it.category == ProviderHealthCategory.STREMIO_ADDON ||
                it.category == ProviderHealthCategory.ON_DEVICE_EXTRACTOR
        }
}

/**
 * Runs concurrent, bounded-timeout live health diagnostics across:
 * - Active Encrypted DNS (DoH) preset
 * - Metadata endpoints (Cinemeta, Anime Kitsu, AniList GraphQL, Anime ID Map)
 * - Configured & user-added Stremio addons
 * - Configured on-device extractors
 *
 * Classifies disabled, placeholder (`NEEDS_DOMAIN`), and dynamically `BLOCKED` entries without
 * making unnecessary network requests to them.
 */
class ProviderHealthDiagnosticsService(
    private val remoteProviderConfigRepository: RemoteProviderConfigRepository,
    baseHttpClient: OkHttpClient,
    private val activeDohPresetProvider: suspend () -> String = { "cloudflare" },
    private val mirrorHealthScorer: MirrorHealthScorer? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val baseClient: OkHttpClient = baseHttpClient.newBuilder()
        .apply {
            interceptors().removeAll { it.javaClass.simpleName.contains("Retry", ignoreCase = true) }
        }
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun runDiagnostics(forceRefreshConfig: Boolean = false): ProviderHealthReport =
        withContext(Dispatchers.IO) {
            val config = remoteProviderConfigRepository.refreshIfStale(forceRefresh = forceRefreshConfig)
            val timeoutMs = config.defaults.probeTimeoutMs.coerceIn(2_000L, 12_000L)
            val probeClient = baseClient.newBuilder()
                .connectTimeout(timeoutMs.coerceAtMost(4_500L), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()

            val activePresetKey = activeDohPresetProvider()
                .trim()
                .lowercase()
                .ifEmpty { config.defaults.dohPreset }
            val activePreset = config.dnsPresets[activePresetKey]
                ?: config.dnsPresets[config.defaults.dohPreset]
                ?: config.dnsPresets.values.firstOrNull()

            val items = coroutineScope {
                val jobs = buildList {
                    // 1. Active Encrypted DNS preset
                    if (activePreset != null) {
                        add(
                            async {
                                probeDohPreset(
                                    client = probeClient,
                                    presetId = activePreset.id,
                                    dohUrl = activePreset.url,
                                    bootstrapIps = activePreset.bootstrapIps,
                                    timeoutMs = timeoutMs,
                                )
                            },
                        )
                    }

                    // 2. Metadata endpoints
                    add(
                        async {
                            probeStremioManifestUrl(
                                client = probeClient,
                                id = "meta_cinemeta",
                                name = "Cinemeta",
                                url = config.metadata.cinemetaManifest,
                                category = ProviderHealthCategory.METADATA,
                                timeoutMs = timeoutMs,
                                roles = listOf("catalog", "meta"),
                            )
                        },
                    )
                    add(
                        async {
                            probeStremioManifestUrl(
                                client = probeClient,
                                id = "meta_anime_kitsu",
                                name = "Anime Kitsu",
                                url = config.metadata.animeKitsuManifest,
                                category = ProviderHealthCategory.METADATA,
                                timeoutMs = timeoutMs,
                                roles = listOf("catalog", "meta"),
                            )
                        },
                    )
                    add(
                        async {
                            probeAniListGraphQl(
                                client = probeClient,
                                url = config.metadata.aniListGraphQl,
                                timeoutMs = timeoutMs,
                            )
                        },
                    )
                    add(
                        async {
                            probeLightweightUrl(
                                client = probeClient,
                                id = "meta_anime_id_map",
                                name = "Anime ID Map",
                                url = config.metadata.animeIdMapUrl,
                                category = ProviderHealthCategory.METADATA,
                                timeoutMs = timeoutMs,
                            )
                        },
                    )

                    // 3. Stremio addons (enabled, disabled, placeholder, blocked, and user-added)
                    config.allConfiguredStremioAddons.forEach { entry ->
                        add(
                            async {
                                diagnoseStremioAddon(
                                    client = probeClient,
                                    entry = entry,
                                    timeoutMs = timeoutMs,
                                )
                            },
                        )
                    }

                    // 4. On-Device Extractors
                    config.allConfiguredExtractors.forEach { entry ->
                        add(
                            async {
                                diagnoseOnDeviceExtractor(
                                    client = probeClient,
                                    entry = entry,
                                    timeoutMs = timeoutMs,
                                )
                            },
                        )
                    }
                }
                jobs.awaitAll()
            }

            ProviderHealthReport(
                configSource = config.source,
                schemaVersion = config.schemaVersion,
                updatedAt = config.updatedAt,
                lastSyncedAtMs = config.fetchedAtMs,
                activeConfigUrl = config.activeConfigUrl,
                activeDohPreset = activePreset?.id ?: activePresetKey,
                defaults = config.defaults,
                filters = config.filters,
                items = items,
                checkedAtMs = clock(),
            )
        }

    private suspend fun probeDohPreset(
        client: OkHttpClient,
        presetId: String,
        dohUrl: String,
        bootstrapIps: List<String>,
        timeoutMs: Long,
    ): ProviderHealthCheckItem {
        val displayName = when (presetId.lowercase()) {
            "cloudflare" -> "Cloudflare DoH (1.1.1.1)"
            "google" -> "Google DoH (8.8.8.8)"
            "adguard" -> "AdGuard DoH"
            else -> "DoH ($presetId)"
        }
        val queryUrl = if (dohUrl.contains('?')) {
            "$dohUrl&name=example.com&type=A"
        } else {
            "$dohUrl?name=example.com&type=A"
        }
        val started = clock()
        return withTimeoutOrNull(timeoutMs) {
            try {
                val request = Request.Builder()
                    .url(queryUrl)
                    .header("Accept", "application/dns-json")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    val latency = (clock() - started).coerceAtLeast(1L)
                    if (response.isSuccessful) {
                        val status = if (latency > DEGRADED_LATENCY_MS) {
                            ProviderHealthItemStatus.DEGRADED
                        } else {
                            ProviderHealthItemStatus.HEALTHY
                        }
                        val ipsSuffix = bootstrapIps.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { " • $it" }.orEmpty()
                        ProviderHealthCheckItem(
                            id = "dns_$presetId",
                            name = displayName,
                            category = ProviderHealthCategory.DNS,
                            status = status,
                            url = dohUrl,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "Encrypted DNS online (${latency}ms)$ipsSuffix",
                        )
                    } else {
                        ProviderHealthCheckItem(
                            id = "dns_$presetId",
                            name = displayName,
                            category = ProviderHealthCategory.DNS,
                            status = ProviderHealthItemStatus.OFFLINE,
                            url = dohUrl,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "HTTP ${response.code} from DoH resolver",
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                ProviderHealthCheckItem(
                    id = "dns_$presetId",
                    name = displayName,
                    category = ProviderHealthCategory.DNS,
                    status = ProviderHealthItemStatus.OFFLINE,
                    url = dohUrl,
                    detail = e.message?.take(80) ?: "Unreachable",
                )
            }
        } ?: ProviderHealthCheckItem(
            id = "dns_$presetId",
            name = displayName,
            category = ProviderHealthCategory.DNS,
            status = ProviderHealthItemStatus.OFFLINE,
            url = dohUrl,
            detail = "Timed out after ${timeoutMs}ms",
        )
    }

    private suspend fun probeAniListGraphQl(
        client: OkHttpClient,
        url: String,
        timeoutMs: Long,
    ): ProviderHealthCheckItem {
        val started = clock()
        return withTimeoutOrNull(timeoutMs) {
            try {
                val body = """{"query":"{ __typename }"}""".toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .post(body)
                    .build()
                client.newCall(request).execute().use { response ->
                    val latency = (clock() - started).coerceAtLeast(1L)
                    if (response.isSuccessful) {
                        ProviderHealthCheckItem(
                            id = "meta_anilist",
                            name = "AniList GraphQL",
                            category = ProviderHealthCategory.METADATA,
                            status = if (latency > DEGRADED_LATENCY_MS) ProviderHealthItemStatus.DEGRADED else ProviderHealthItemStatus.HEALTHY,
                            url = url,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "GraphQL API healthy (${latency}ms)",
                            roles = listOf("catalog", "meta"),
                        )
                    } else {
                        ProviderHealthCheckItem(
                            id = "meta_anilist",
                            name = "AniList GraphQL",
                            category = ProviderHealthCategory.METADATA,
                            status = ProviderHealthItemStatus.OFFLINE,
                            url = url,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "HTTP ${response.code}",
                            roles = listOf("catalog", "meta"),
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                ProviderHealthCheckItem(
                    id = "meta_anilist",
                    name = "AniList GraphQL",
                    category = ProviderHealthCategory.METADATA,
                    status = ProviderHealthItemStatus.OFFLINE,
                    url = url,
                    detail = e.message?.take(80) ?: "Unreachable",
                    roles = listOf("catalog", "meta"),
                )
            }
        } ?: ProviderHealthCheckItem(
            id = "meta_anilist",
            name = "AniList GraphQL",
            category = ProviderHealthCategory.METADATA,
            status = ProviderHealthItemStatus.OFFLINE,
            url = url,
            detail = "Timed out after ${timeoutMs}ms",
            roles = listOf("catalog", "meta"),
        )
    }

    private suspend fun probeLightweightUrl(
        client: OkHttpClient,
        id: String,
        name: String,
        url: String,
        category: ProviderHealthCategory,
        timeoutMs: Long,
        headers: Map<String, String> = emptyMap(),
        roles: List<String> = emptyList(),
        types: List<String> = emptyList(),
        languages: List<String> = emptyList(),
        priority: Int? = null,
        adapter: String? = null,
        score: Double? = null,
    ): ProviderHealthCheckItem {
        val started = clock()
        return withTimeoutOrNull(timeoutMs) {
            try {
                val headReq = Request.Builder()
                    .url(url)
                    .apply {
                        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) }
                    }
                    .head()
                    .build()
                val headResult = client.newCall(headReq).execute().use { response ->
                    val latency = (clock() - started).coerceAtLeast(1L)
                    response.code to latency
                }
                val (code, latency) = if (headResult.first == 405 || headResult.first == 403 || headResult.first == 501) {
                    val getReq = Request.Builder()
                        .url(url)
                        .header("Range", "bytes=0-255")
                        .apply {
                            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) }
                        }
                        .get()
                        .build()
                    client.newCall(getReq).execute().use { response ->
                        val getLatency = (clock() - started).coerceAtLeast(1L)
                        response.code to getLatency
                    }
                } else {
                    headResult
                }

                if (code in 200..299) {
                    ProviderHealthCheckItem(
                        id = id,
                        name = name,
                        category = category,
                        status = if (latency > DEGRADED_LATENCY_MS) ProviderHealthItemStatus.DEGRADED else ProviderHealthItemStatus.HEALTHY,
                        url = url,
                        latencyMs = latency,
                        httpStatus = code,
                        detail = "Online (${latency}ms)",
                        roles = roles,
                        types = types,
                        languages = languages,
                        priority = priority,
                        adapter = adapter,
                        healthScore = score,
                    )
                } else {
                    ProviderHealthCheckItem(
                        id = id,
                        name = name,
                        category = category,
                        status = ProviderHealthItemStatus.OFFLINE,
                        url = url,
                        latencyMs = latency,
                        httpStatus = code,
                        detail = "HTTP $code",
                        roles = roles,
                        types = types,
                        languages = languages,
                        priority = priority,
                        adapter = adapter,
                        healthScore = score,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val timedOut = e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException
                ProviderHealthCheckItem(
                    id = id,
                    name = name,
                    category = category,
                    status = ProviderHealthItemStatus.OFFLINE,
                    url = url,
                    detail = if (timedOut) "Timed out after ${timeoutMs}ms" else e.message?.take(80) ?: "Unreachable",
                    roles = roles,
                    types = types,
                    languages = languages,
                    priority = priority,
                    adapter = adapter,
                    healthScore = score,
                    isTimeout = timedOut,
                )
            }
        } ?: ProviderHealthCheckItem(
            id = id,
            name = name,
            category = category,
            status = ProviderHealthItemStatus.OFFLINE,
            url = url,
            detail = "Timed out after ${timeoutMs}ms",
            roles = roles,
            types = types,
            languages = languages,
            priority = priority,
            adapter = adapter,
            healthScore = score,
            isTimeout = true,
        )
    }

    private suspend fun diagnoseStremioAddon(
        client: OkHttpClient,
        entry: ConfiguredProviderDiagnosticEntry,
        timeoutMs: Long,
    ): ProviderHealthCheckItem {
        val score = mirrorHealthScorer?.effectiveHealthScore(entry.id)
        if (entry.isBlocked || StreamContentFilter.isBlockedAddonEndpoint(entry.id, entry.url)) {
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.STREMIO_ADDON,
                status = ProviderHealthItemStatus.BLOCKED,
                url = entry.url,
                detail = "Blocked by dynamic filter rules",
                roles = entry.roles,
                types = entry.types,
                languages = entry.languages,
                priority = entry.priority,
                healthScore = score,
                isUserAdded = entry.isUserAdded,
            )
        }
        if (entry.isPlaceholder || UrlSecurity.isPlaceholderProviderUrl(entry.url)) {
            val detail = if (!entry.enabled) {
                "Disabled • Set active domain in providers.json"
            } else {
                "Needs active domain in providers.json"
            }
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.STREMIO_ADDON,
                status = ProviderHealthItemStatus.NEEDS_DOMAIN,
                url = entry.url,
                detail = detail,
                roles = entry.roles,
                types = entry.types,
                languages = entry.languages,
                priority = entry.priority,
                healthScore = score,
                isUserAdded = entry.isUserAdded,
            )
        }
        if (!entry.enabled) {
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.STREMIO_ADDON,
                status = ProviderHealthItemStatus.DISABLED,
                url = entry.url,
                detail = "Disabled in providers.json",
                roles = entry.roles,
                types = entry.types,
                languages = entry.languages,
                priority = entry.priority,
                healthScore = score,
                isUserAdded = entry.isUserAdded,
            )
        }

        val normalizedManifest = StremioAddonProvider.normalizeManifestUrl(entry.url) ?: entry.url
        return probeStremioManifestUrl(
            client = client,
            id = entry.id,
            name = entry.name,
            url = normalizedManifest,
            category = ProviderHealthCategory.STREMIO_ADDON,
            timeoutMs = timeoutMs,
            roles = entry.roles,
            types = entry.types,
            languages = entry.languages,
            priority = entry.priority,
            score = score,
            isUserAdded = entry.isUserAdded,
        )
    }

    private suspend fun probeStremioManifestUrl(
        client: OkHttpClient,
        id: String,
        name: String,
        url: String,
        category: ProviderHealthCategory,
        timeoutMs: Long,
        roles: List<String> = emptyList(),
        types: List<String> = emptyList(),
        languages: List<String> = emptyList(),
        priority: Int? = null,
        score: Double? = null,
        isUserAdded: Boolean = false,
    ): ProviderHealthCheckItem {
        val started = clock()
        return withTimeoutOrNull(timeoutMs) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    val latency = (clock() - started).coerceAtLeast(1L)
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withTimeoutOrNull ProviderHealthCheckItem(
                            id = id,
                            name = name,
                            category = category,
                            status = ProviderHealthItemStatus.OFFLINE,
                            url = url,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "HTTP ${response.code}",
                            roles = roles,
                            types = types,
                            languages = languages,
                            priority = priority,
                            healthScore = score,
                            isUserAdded = isUserAdded,
                        )
                    }
                    val manifestJson = runCatching { JSONObject(body) }.getOrNull()
                    val manifestId = manifestJson?.optString("id").orEmpty()
                    val manifestVersion = manifestJson?.optString("version").orEmpty()
                    if (manifestJson == null || (manifestId.isBlank() && manifestJson.optString("name").isBlank())) {
                        return@withTimeoutOrNull ProviderHealthCheckItem(
                            id = id,
                            name = name,
                            category = category,
                            status = ProviderHealthItemStatus.OFFLINE,
                            url = url,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "Invalid manifest payload",
                            roles = roles,
                            types = types,
                            languages = languages,
                            priority = priority,
                            healthScore = score,
                            isUserAdded = isUserAdded,
                        )
                    }
                    val versionLabel = manifestVersion.takeIf { it.isNotBlank() }?.let { "v$it • " }.orEmpty()
                    ProviderHealthCheckItem(
                        id = id,
                        name = name,
                        category = category,
                        status = if (latency > DEGRADED_LATENCY_MS) ProviderHealthItemStatus.DEGRADED else ProviderHealthItemStatus.HEALTHY,
                        url = url,
                        latencyMs = latency,
                        httpStatus = response.code,
                        detail = "${versionLabel}Manifest healthy (${latency}ms)",
                        roles = roles,
                        types = types,
                        languages = languages,
                        priority = priority,
                        healthScore = score,
                        isUserAdded = isUserAdded,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val timedOut = e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException
                ProviderHealthCheckItem(
                    id = id,
                    name = name,
                    category = category,
                    status = ProviderHealthItemStatus.OFFLINE,
                    url = url,
                    detail = if (timedOut) "Timed out after ${timeoutMs}ms" else e.message?.take(80) ?: "Unreachable",
                    roles = roles,
                    types = types,
                    languages = languages,
                    priority = priority,
                    healthScore = score,
                    isUserAdded = isUserAdded,
                    isTimeout = timedOut,
                )
            }
        } ?: ProviderHealthCheckItem(
            id = id,
            name = name,
            category = category,
            status = ProviderHealthItemStatus.OFFLINE,
            url = url,
            detail = "Timed out after ${timeoutMs}ms",
            roles = roles,
            types = types,
            languages = languages,
            priority = priority,
            healthScore = score,
            isUserAdded = isUserAdded,
            isTimeout = true,
        )
    }

    private suspend fun diagnoseOnDeviceExtractor(
        client: OkHttpClient,
        entry: ConfiguredProviderDiagnosticEntry,
        timeoutMs: Long,
    ): ProviderHealthCheckItem {
        val score = mirrorHealthScorer?.effectiveHealthScore(entry.id)
        if (entry.isBlocked || StreamContentFilter.isBlockedAddonEndpoint(entry.id, entry.url)) {
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
                status = ProviderHealthItemStatus.BLOCKED,
                url = entry.url,
                detail = "Blocked by dynamic filter rules",
                types = entry.types,
                languages = entry.languages,
                priority = entry.priority,
                adapter = entry.adapter,
                healthScore = score,
            )
        }
        if (entry.isPlaceholder || UrlSecurity.isPlaceholderProviderUrl(entry.url)) {
            val detail = if (!entry.enabled) {
                "Disabled • Update domain in GitHub providers.json"
            } else {
                "Needs active domain in GitHub providers.json"
            }
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
                status = ProviderHealthItemStatus.NEEDS_DOMAIN,
                url = entry.url,
                detail = detail,
                types = entry.types,
                languages = entry.languages,
                priority = entry.priority,
                adapter = entry.adapter,
                healthScore = score,
            )
        }
        if (!entry.enabled) {
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
                status = ProviderHealthItemStatus.DISABLED,
                url = entry.url,
                detail = "Disabled in providers.json",
                types = entry.types,
                languages = entry.languages,
                priority = entry.priority,
                adapter = entry.adapter,
                healthScore = score,
            )
        }

        return probeLightweightUrl(
            client = client,
            id = entry.id,
            name = entry.name,
            url = entry.url,
            category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
            timeoutMs = timeoutMs,
            headers = entry.headers,
            types = entry.types,
            languages = entry.languages,
            priority = entry.priority,
            adapter = entry.adapter,
            score = score,
        )
    }

    companion object {
        private const val DEGRADED_LATENCY_MS: Long = 2_500L
    }
}
