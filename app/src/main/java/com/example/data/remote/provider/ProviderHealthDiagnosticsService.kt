package com.example.data.remote.provider

import com.example.anime.data.remote.config.ConfiguredProviderDiagnosticEntry
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.data.remote.config.ResolvedFilterRules
import com.example.anime.data.remote.config.ResolvedProviderDefaults
import com.example.core.UrlSecurity
import com.example.data.remote.provider.jsplugin.JsPluginEngine
import com.example.data.remote.provider.jsplugin.NuvioManifestParser
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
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
    JS_PLUGIN_REPO("JS Plugin Repositories"),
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
            it.category == ProviderHealthCategory.JS_PLUGIN_REPO ||
                it.category == ProviderHealthCategory.STREMIO_ADDON ||
                it.category == ProviderHealthCategory.ON_DEVICE_EXTRACTOR
        }
}

data class ProviderStreamResolutionRow(
    val providerId: String,
    val providerName: String,
    val category: ProviderHealthCategory,
    val queriedTargets: List<String>,
    val rawCandidatesCount: Int,
    val verifiedPlayableCount: Int,
    val latencyMs: Long,
    val sampleStreamSummary: String? = null,
    val failureReason: String? = null,
    val explicitStatusBadge: String? = null,
    val softFallbackCount: Int = 0,
    val errorDetailSnippet: String? = null,
    val consoleLogs: List<String> = emptyList(),
) {
    val statusBadge: String
        get() = explicitStatusBadge?.takeIf { it.isNotBlank() }
            ?: classifyStreamStatusBadge(
                verifiedPlayableCount = verifiedPlayableCount,
                rawCandidatesCount = rawCandidatesCount,
                failureReason = failureReason,
            )

    val oneLineReason: String
        get() = when {
            verifiedPlayableCount > 0 ->
                sampleStreamSummary?.takeIf { it.isNotBlank() }
                    ?: "$verifiedPlayableCount verified playable ($rawCandidatesCount raw)"
            !failureReason.isNullOrBlank() ->
                failureReason.replace('\n', ' ').replace(Regex("\\s+"), " ").trim().take(200)
            rawCandidatesCount == 0 ->
                "No playable streams returned"
            else ->
                "0/$rawCandidatesCount candidates passed verification"
        }

    companion object {
        fun classifyStreamStatusBadge(
            verifiedPlayableCount: Int,
            rawCandidatesCount: Int,
            failureReason: String?,
        ): String {
            if (verifiedPlayableCount > 0) return "OK"
            val msg = failureReason.orEmpty()
            return when {
                msg.contains("timed out", ignoreCase = true) ||
                    msg.contains("timeout", ignoreCase = true) -> "Timeout"
                msg.contains("403", ignoreCase = true) ||
                    msg.contains("forbidden", ignoreCase = true) ||
                    msg.contains("cloudflare", ignoreCase = true) -> "403"
                msg.contains("js error", ignoreCase = true) ||
                    msg.contains("js runtime", ignoreCase = true) ||
                    msg.contains("syntaxerror", ignoreCase = true) ||
                    msg.contains("referenceerror", ignoreCase = true) ||
                    msg.contains("typeerror", ignoreCase = true) ||
                    msg.contains("quickjs", ignoreCase = true) ||
                    msg.contains("script error", ignoreCase = true) ||
                    msg.contains("download failed", ignoreCase = true) -> "JS Error"
                rawCandidatesCount == 0 -> "0 results"
                else -> "0 results"
            }
        }
    }
}

data class StreamResolutionDiagnosticReport(
    val testQuerySummary: String,
    val testedAtMs: Long,
    val rows: List<ProviderStreamResolutionRow>,
) {
    val totalRawCandidates: Int
        get() = rows.sumOf { it.rawCandidatesCount }

    val totalVerifiedPlayable: Int
        get() = rows.sumOf { it.verifiedPlayableCount }

    val totalSoftFallbackQueued: Int
        get() = rows.sumOf { it.softFallbackCount }

    val passingProviderCount: Int
        get() = rows.count { it.statusBadge == "OK" }

    fun toPlainTextLog(): String = buildString {
        appendLine("OmniStream Stream Resolution Diagnostics")
        appendLine("Tested: $testQuerySummary")
        val softSummary = if (totalSoftFallbackQueued > 0) " • $totalSoftFallbackQueued soft-fallback" else ""
        appendLine("Summary: $passingProviderCount/${rows.size} OK • $totalVerifiedPlayable verified / $totalRawCandidates raw$softSummary")
        appendLine("----------------------------------------")
        rows.forEach { row ->
            append("[${row.statusBadge}] ${row.providerName} (${row.latencyMs}ms)")
            if (row.rawCandidatesCount > 0 || row.verifiedPlayableCount > 0 || row.softFallbackCount > 0) {
                val softPart = if (row.softFallbackCount > 0) ", soft-fallback=${row.softFallbackCount}" else ""
                append(" [raw=${row.rawCandidatesCount}, ok=${row.verifiedPlayableCount}$softPart]")
            }
            appendLine()
            appendLine("  -> ${row.oneLineReason}")
            val detail = row.errorDetailSnippet
                ?.replace('\n', ' ')
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.take(200)
                ?.takeIf { it.isNotBlank() && it != row.oneLineReason }
            if (detail != null) {
                appendLine("  detail: $detail")
            }
            if (row.verifiedPlayableCount == 0 && row.consoleLogs.isNotEmpty()) {
                row.consoleLogs.takeLast(3).forEach { logLine ->
                    val clean = logLine.replace('\n', ' ').replace(Regex("\\s+"), " ").trim().take(160)
                    if (clean.isNotEmpty()) {
                        appendLine("  console: $clean")
                    }
                }
            }
        }
    }.trimEnd()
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
    private val jsPluginEngine: JsPluginEngine? = null,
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
            val timeoutMs = config.defaults.probeTimeoutMs.coerceIn(2_000L, 10_000L)
            val probeClient = baseClient.newBuilder()
                .connectTimeout(timeoutMs.coerceAtMost(5_000L), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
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

                    // 2b. Nuvio-compatible JS Plugin Repositories
                    config.allConfiguredPluginRepos.forEach { entry ->
                        add(
                            async {
                                diagnoseJsPluginRepository(
                                    client = probeClient,
                                    entry = entry,
                                    timeoutMs = timeoutMs,
                                )
                            },
                        )
                    }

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
                client.newCall(request).awaitCancellable().use { response ->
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
                client.newCall(request).awaitCancellable().use { response ->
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
                val headResult = client.newCall(headReq).awaitCancellable().use { response ->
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
                    client.newCall(getReq).awaitCancellable().use { response ->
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

    private suspend fun diagnoseJsPluginRepository(
        client: OkHttpClient,
        entry: ConfiguredProviderDiagnosticEntry,
        timeoutMs: Long,
    ): ProviderHealthCheckItem {
        if (entry.isBlocked || StreamContentFilter.isBlockedAddonEndpoint(entry.id, entry.url)) {
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.JS_PLUGIN_REPO,
                status = ProviderHealthItemStatus.BLOCKED,
                url = entry.url,
                detail = "Blocked by dynamic filter rules",
                priority = entry.priority,
                isUserAdded = entry.isUserAdded,
            )
        }
        if (!entry.enabled) {
            return ProviderHealthCheckItem(
                id = entry.id,
                name = entry.name,
                category = ProviderHealthCategory.JS_PLUGIN_REPO,
                status = ProviderHealthItemStatus.DISABLED,
                url = entry.url,
                detail = "Disabled in providers.json",
                priority = entry.priority,
                isUserAdded = entry.isUserAdded,
            )
        }
        val started = clock()
        return withTimeoutOrNull(timeoutMs) {
            try {
                val request = Request.Builder()
                    .url(entry.url)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                client.newCall(request).awaitCancellable().use { response ->
                    val latency = (clock() - started).coerceAtLeast(1L)
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withTimeoutOrNull ProviderHealthCheckItem(
                            id = entry.id,
                            name = entry.name,
                            category = ProviderHealthCategory.JS_PLUGIN_REPO,
                            status = ProviderHealthItemStatus.OFFLINE,
                            url = entry.url,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "HTTP ${response.code}",
                            priority = entry.priority,
                            isUserAdded = entry.isUserAdded,
                        )
                    }
                    val parsed = runCatching {
                        NuvioManifestParser.parseRepositoryManifest(entry.id, entry.url, body)
                    }.getOrNull()
                    if (parsed == null || parsed.plugins.isEmpty()) {
                        return@withTimeoutOrNull ProviderHealthCheckItem(
                            id = entry.id,
                            name = entry.name,
                            category = ProviderHealthCategory.JS_PLUGIN_REPO,
                            status = ProviderHealthItemStatus.OFFLINE,
                            url = entry.url,
                            latencyMs = latency,
                            httpStatus = response.code,
                            detail = "Invalid or empty JS plugin manifest",
                            priority = entry.priority,
                            isUserAdded = entry.isUserAdded,
                        )
                    }
                    ProviderHealthCheckItem(
                        id = entry.id,
                        name = parsed.name.ifBlank { entry.name },
                        category = ProviderHealthCategory.JS_PLUGIN_REPO,
                        status = if (latency > DEGRADED_LATENCY_MS) ProviderHealthItemStatus.DEGRADED else ProviderHealthItemStatus.HEALTHY,
                        url = entry.url,
                        latencyMs = latency,
                        httpStatus = response.code,
                        detail = "${parsed.plugins.size} JS plugins available (${latency}ms)",
                        roles = listOf("js-plugins"),
                        priority = entry.priority,
                        isUserAdded = entry.isUserAdded,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val timedOut = e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException
                ProviderHealthCheckItem(
                    id = entry.id,
                    name = entry.name,
                    category = ProviderHealthCategory.JS_PLUGIN_REPO,
                    status = ProviderHealthItemStatus.OFFLINE,
                    url = entry.url,
                    detail = if (timedOut) "Timed out after ${timeoutMs}ms" else e.message?.take(80) ?: "Unreachable",
                    priority = entry.priority,
                    isUserAdded = entry.isUserAdded,
                    isTimeout = timedOut,
                )
            }
        } ?: ProviderHealthCheckItem(
            id = entry.id,
            name = entry.name,
            category = ProviderHealthCategory.JS_PLUGIN_REPO,
            status = ProviderHealthItemStatus.OFFLINE,
            url = entry.url,
            detail = "Timed out after ${timeoutMs}ms",
            priority = entry.priority,
            isUserAdded = entry.isUserAdded,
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
                client.newCall(request).awaitCancellable().use { response ->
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

    /**
     * Runs a live end-to-end stream resolution test across active Stremio addons and
     * on-device extractors against known Movie, Series, and Anime IDs, probing raw candidates
     * with [streamVerifier] and reporting raw candidate counts vs. verified playable counts
     * along with the exact failure reason whenever zero candidates pass.
     */
    suspend fun runStreamResolutionDiagnostic(
        stremioAddons: List<StremioAddonProvider>,
        onDeviceExtractors: List<StreamProvider>,
        streamVerifier: StreamCandidateVerifier,
        testQueries: List<StreamQuery> = DEFAULT_STREAM_TEST_QUERIES,
    ): StreamResolutionDiagnosticReport = withContext(Dispatchers.IO) {
        val config = runCatching { remoteProviderConfigRepository.getResolvedConfig() }.getOrNull()
        val perProviderTimeoutMs = (config?.defaults?.probeTimeoutMs ?: 15_000L).coerceIn(6_000L, 15_000L)
        val movieQuery = testQueries.firstOrNull { !it.source.isSeries && it.source != MediaSource.ANIME }
            ?: testQueries.first()
        val hindiMovieQuery = testQueries.firstOrNull {
            !it.source.isSeries && it.source != MediaSource.ANIME && it.preferredAudioLanguage == AudioLanguagePreference.HINDI
        } ?: movieQuery
        val seriesQuery = testQueries.firstOrNull { it.source.isSeries && it.source != MediaSource.ANIME }
            ?: movieQuery
        val animeQuery = testQueries.firstOrNull { it.source == MediaSource.ANIME }
            ?: seriesQuery

        val rows = coroutineScope {
            val jsRepoRowsDeferred = async {
                if (jsPluginEngine == null) return@async emptyList<ProviderStreamResolutionRow>()
                val repoEntries = config?.allConfiguredPluginRepos.orEmpty()
                if (repoEntries.isEmpty()) return@async emptyList<ProviderStreamResolutionRow>()
                val probeClient = baseClient.newBuilder()
                    .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
                    .readTimeout(perProviderTimeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
                    .callTimeout(perProviderTimeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
                    .build()
                repoEntries.map { diagEntry ->
                    async {
                        val check = diagnoseJsPluginRepository(probeClient, diagEntry, perProviderTimeoutMs)
                        val repoBadge = when {
                            check.status == ProviderHealthItemStatus.HEALTHY ||
                                check.status == ProviderHealthItemStatus.DEGRADED -> "OK"
                            check.isTimeout -> "Timeout"
                            check.httpStatus == 403 -> "403"
                            check.status == ProviderHealthItemStatus.DISABLED -> "Disabled"
                            check.status == ProviderHealthItemStatus.BLOCKED -> "Blocked"
                            else -> "JS Error"
                        }
                        ProviderStreamResolutionRow(
                            providerId = "jsrepo_${diagEntry.id}",
                            providerName = "Repo: ${check.name}",
                            category = ProviderHealthCategory.JS_PLUGIN_REPO,
                            queriedTargets = listOf(diagEntry.url),
                            rawCandidatesCount = 0,
                            verifiedPlayableCount = 0,
                            latencyMs = check.latencyMs ?: 0L,
                            sampleStreamSummary = if (repoBadge == "OK") check.detail else null,
                            failureReason = if (repoBadge == "OK") null else check.detail,
                            explicitStatusBadge = repoBadge,
                        )
                    }
                }.awaitAll()
            }
            val jsPluginRowsDeferred = async {
                val engine = jsPluginEngine ?: return@async emptyList<ProviderStreamResolutionRow>()
                val movieDiag = runCatching {
                    engine.runDiagnosticsForQuery(movieQuery, streamVerifier, maxPluginsToTest = 12)
                }.getOrDefault(emptyList())
                val animeDiag = runCatching {
                    engine.runDiagnosticsForQuery(animeQuery, streamVerifier, maxPluginsToTest = 6)
                }.getOrDefault(emptyList())
                val merged = LinkedHashMap<String, ProviderStreamResolutionRow>()
                movieDiag.forEach { d ->
                    merged[d.pluginId] = ProviderStreamResolutionRow(
                        providerId = "js_${d.pluginId}",
                        providerName = "${d.pluginName} (JS • ${d.repoName})",
                        category = ProviderHealthCategory.JS_PLUGIN_REPO,
                        queriedTargets = listOf("movie/tmdb:${movieQuery.effectiveTmdbId ?: movieQuery.exactId}"),
                        rawCandidatesCount = d.rawCandidateCount,
                        verifiedPlayableCount = d.verifiedCount,
                        latencyMs = d.latencyMs,
                        sampleStreamSummary = if (d.verifiedCount > 0) "${d.verifiedCount} playable (${d.latencyMs}ms)" else null,
                        failureReason = d.errorMessage,
                        explicitStatusBadge = d.statusBadge,
                        softFallbackCount = d.softFallbackCount,
                        errorDetailSnippet = d.errorDetailSnippet,
                        consoleLogs = d.consoleLogs,
                    )
                }
                animeDiag.forEach { d ->
                    val existing = merged[d.pluginId]
                    val target = "anime/tmdb:${animeQuery.effectiveTmdbId ?: animeQuery.exactId} S1E${animeQuery.episodeNumber ?: 1}"
                    if (existing == null || d.verifiedCount > existing.verifiedPlayableCount) {
                        merged[d.pluginId] = ProviderStreamResolutionRow(
                            providerId = "js_${d.pluginId}",
                            providerName = "${d.pluginName} (JS • ${d.repoName})",
                            category = ProviderHealthCategory.JS_PLUGIN_REPO,
                            queriedTargets = listOf(target),
                            rawCandidatesCount = d.rawCandidateCount,
                            verifiedPlayableCount = d.verifiedCount,
                            latencyMs = d.latencyMs,
                            sampleStreamSummary = if (d.verifiedCount > 0) "${d.verifiedCount} playable (${d.latencyMs}ms)" else null,
                            failureReason = d.errorMessage,
                            explicitStatusBadge = d.statusBadge,
                            softFallbackCount = d.softFallbackCount,
                            errorDetailSnippet = d.errorDetailSnippet,
                            consoleLogs = d.consoleLogs,
                        )
                    }
                }
                merged.values.toList()
            }
            val addonJobs = stremioAddons.map { addon ->
                async {
                    diagnoseStremioStreamResolution(
                        addon = addon,
                        movieQuery = movieQuery,
                        seriesQuery = seriesQuery,
                        animeQuery = animeQuery,
                        streamVerifier = streamVerifier,
                        timeoutMs = perProviderTimeoutMs,
                    )
                }
            }
            val extractorJobs = onDeviceExtractors.map { extractor ->
                async {
                    val chosenQuery = when (extractor) {
                        is HindiAnimeSiteExtractor,
                        is OnDeviceAnimeMirrorProvider,
                        -> animeQuery
                        is HindiMovieSiteExtractor -> hindiMovieQuery
                        else -> movieQuery
                    }
                    diagnoseExtractorStreamResolution(
                        extractor = extractor,
                        query = chosenQuery,
                        streamVerifier = streamVerifier,
                        timeoutMs = perProviderTimeoutMs,
                    )
                }
            }
            jsRepoRowsDeferred.await() + jsPluginRowsDeferred.await() + (addonJobs + extractorJobs).awaitAll()
        }

        val summary = testQueries.joinToString(" • ") { q ->
            when {
                q.source == MediaSource.ANIME -> "${q.searchTitle} Ep ${q.episodeNumber ?: 1}"
                q.source.isSeries -> "${q.searchTitle} S${q.seasonNumber ?: 1}E${q.episodeNumber ?: 1}"
                else -> "${q.searchTitle} (${q.exactId})"
            }
        }
        StreamResolutionDiagnosticReport(
            testQuerySummary = summary,
            testedAtMs = clock(),
            rows = rows,
        )
    }

    private suspend fun diagnoseStremioStreamResolution(
        addon: StremioAddonProvider,
        movieQuery: StreamQuery,
        seriesQuery: StreamQuery,
        animeQuery: StreamQuery,
        streamVerifier: StreamCandidateVerifier,
        timeoutMs: Long,
    ): ProviderStreamResolutionRow {
        val started = clock()
        val outcome = withTimeoutOrNull(timeoutMs) {
            try {
                val manifest = addon.fetchManifest(forceRefresh = false)
                val displayName = manifest?.name?.takeIf { it.isNotBlank() } ?: addon.providerId
                val query = when {
                    manifest == null -> movieQuery
                    manifest.supportsType("movie") -> movieQuery
                    manifest.supportsType("series") -> seriesQuery
                    manifest.supportsType("anime") -> animeQuery
                    else -> movieQuery
                }
                val rawDiag = addon.fetchRawCandidatesForDiagnostic(query)
                val targetLabels = rawDiag.queriedTargets.map { "${it.stremioType}/${it.contentId}" }
                val elapsedAfterFetch = (clock() - started).coerceAtLeast(1L)
                if (rawDiag.rawCandidates.isEmpty()) {
                    return@withTimeoutOrNull ProviderStreamResolutionRow(
                        providerId = addon.providerId,
                        providerName = displayName,
                        category = ProviderHealthCategory.STREMIO_ADDON,
                        queriedTargets = targetLabels,
                        rawCandidatesCount = 0,
                        verifiedPlayableCount = 0,
                        latencyMs = elapsedAfterFetch,
                        failureReason = rawDiag.failureReason ?: "0 playable stream URLs returned",
                    )
                }
                verifyDiagnosticCandidates(
                    providerId = addon.providerId,
                    providerName = displayName,
                    category = ProviderHealthCategory.STREMIO_ADDON,
                    queriedTargets = targetLabels,
                    rawCandidates = rawDiag.rawCandidates,
                    streamVerifier = streamVerifier,
                    startedMs = started,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                ProviderStreamResolutionRow(
                    providerId = addon.providerId,
                    providerName = addon.providerId,
                    category = ProviderHealthCategory.STREMIO_ADDON,
                    queriedTargets = emptyList(),
                    rawCandidatesCount = 0,
                    verifiedPlayableCount = 0,
                    latencyMs = (clock() - started).coerceAtLeast(1L),
                    failureReason = e.message?.take(100) ?: "Resolution threw an exception",
                )
            }
        }
        return outcome ?: ProviderStreamResolutionRow(
            providerId = addon.providerId,
            providerName = addon.providerId,
            category = ProviderHealthCategory.STREMIO_ADDON,
            queriedTargets = emptyList(),
            rawCandidatesCount = 0,
            verifiedPlayableCount = 0,
            latencyMs = (clock() - started).coerceAtLeast(1L),
            failureReason = "Timed out after ${timeoutMs}ms",
        )
    }

    private suspend fun diagnoseExtractorStreamResolution(
        extractor: StreamProvider,
        query: StreamQuery,
        streamVerifier: StreamCandidateVerifier,
        timeoutMs: Long,
    ): ProviderStreamResolutionRow {
        val started = clock()
        val targetLabel = if (query.source == MediaSource.ANIME) {
            "anime/${query.searchTitle} Ep ${query.episodeNumber ?: 1}"
        } else {
            "${if (query.source.isSeries) "series" else "movie"}/${query.searchTitle}"
        }
        val outcome = withTimeoutOrNull(timeoutMs) {
            try {
                if (!extractor.isEnabled()) {
                    return@withTimeoutOrNull ProviderStreamResolutionRow(
                        providerId = extractor.providerId,
                        providerName = extractor.displayName,
                        category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
                        queriedTargets = listOf(targetLabel),
                        rawCandidatesCount = 0,
                        verifiedPlayableCount = 0,
                        latencyMs = (clock() - started).coerceAtLeast(1L),
                        failureReason = "Extractor disabled or blocked",
                    )
                }
                val rawCandidates = extractor.resolveStreams(query)
                if (rawCandidates.isEmpty()) {
                    return@withTimeoutOrNull ProviderStreamResolutionRow(
                        providerId = extractor.providerId,
                        providerName = extractor.displayName,
                        category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
                        queriedTargets = listOf(targetLabel),
                        rawCandidatesCount = 0,
                        verifiedPlayableCount = 0,
                        latencyMs = (clock() - started).coerceAtLeast(1L),
                        failureReason = "0 direct stream URLs extracted from $targetLabel",
                    )
                }
                verifyDiagnosticCandidates(
                    providerId = extractor.providerId,
                    providerName = extractor.displayName,
                    category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
                    queriedTargets = listOf(targetLabel),
                    rawCandidates = rawCandidates,
                    streamVerifier = streamVerifier,
                    startedMs = started,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                ProviderStreamResolutionRow(
                    providerId = extractor.providerId,
                    providerName = extractor.displayName,
                    category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
                    queriedTargets = listOf(targetLabel),
                    rawCandidatesCount = 0,
                    verifiedPlayableCount = 0,
                    latencyMs = (clock() - started).coerceAtLeast(1L),
                    failureReason = e.message?.take(100) ?: "Extractor threw an exception",
                )
            }
        }
        return outcome ?: ProviderStreamResolutionRow(
            providerId = extractor.providerId,
            providerName = extractor.displayName,
            category = ProviderHealthCategory.ON_DEVICE_EXTRACTOR,
            queriedTargets = listOf(targetLabel),
            rawCandidatesCount = 0,
            verifiedPlayableCount = 0,
            latencyMs = (clock() - started).coerceAtLeast(1L),
            failureReason = "Timed out after ${timeoutMs}ms",
        )
    }

    private suspend fun verifyDiagnosticCandidates(
        providerId: String,
        providerName: String,
        category: ProviderHealthCategory,
        queriedTargets: List<String>,
        rawCandidates: List<StreamCandidate>,
        streamVerifier: StreamCandidateVerifier,
        startedMs: Long,
    ): ProviderStreamResolutionRow {
        val sampleToProbe = rawCandidates.take(MAX_DIAGNOSTIC_CANDIDATES_TO_PROBE)
        val probeResults = coroutineScope {
            sampleToProbe.map { cand ->
                async {
                    cand to streamVerifier.verify(
                        streamUrl = cand.url,
                        headers = cand.headers,
                        expectedDurationSeconds = null,
                        isLive = false,
                    )
                }
            }.awaitAll()
        }
        val verified = probeResults.filter { it.second is StreamProbeResult.Verified }
        val rejected = probeResults.mapNotNull { it.second as? StreamProbeResult.Rejected }
        val softFallbackCount = rejected.count { it.isSoftFallback403Eligible }
        val errorDetailSnippet = rejected.firstNotNullOfOrNull { it.errorBodySnippet }?.take(200)
        val elapsed = (clock() - startedMs).coerceAtLeast(1L)
        val sampleSummary = verified.firstOrNull()?.let { (cand, res) ->
            val ok = res as StreamProbeResult.Verified
            val mime = ok.detectedMimeType ?: cand.mimeType
            "${cand.quality} • $mime (${ok.latencyMs}ms)"
        }
        val failureReason = if (verified.isEmpty()) {
            val firstRej = rejected.firstOrNull()
            val statusPart = firstRej?.httpStatus?.let { "HTTP $it — " }.orEmpty()
            val softNote = if (softFallbackCount > 0) " ($softFallbackCount soft-fallback queued)" else ""
            "0/${sampleToProbe.size} probed passed: $statusPart${firstRej?.reason ?: "Verification rejected"}$softNote"
        } else {
            null
        }
        return ProviderStreamResolutionRow(
            providerId = providerId,
            providerName = providerName,
            category = category,
            queriedTargets = queriedTargets,
            rawCandidatesCount = rawCandidates.size,
            verifiedPlayableCount = verified.size,
            latencyMs = elapsed,
            sampleStreamSummary = sampleSummary,
            failureReason = failureReason,
            softFallbackCount = softFallbackCount,
            errorDetailSnippet = errorDetailSnippet,
        )
    }

    companion object {
        private const val DEGRADED_LATENCY_MS: Long = 2_500L
        private const val MAX_DIAGNOSTIC_CANDIDATES_TO_PROBE: Int = 3

        fun formatFullDiagnosticLog(
            healthReport: ProviderHealthReport?,
            streamReport: StreamResolutionDiagnosticReport?,
        ): String = buildString {
            appendLine("=== OmniStream Provider Diagnostics ===")
            if (healthReport != null) {
                appendLine("Config: ${healthReport.configSource.name} (v${healthReport.schemaVersion}, updated ${healthReport.updatedAt})")
                appendLine("DoH: ${healthReport.activeDohPreset} | URL: ${healthReport.activeConfigUrl}")
                appendLine("Endpoints: ${healthReport.healthyCount} OK, ${healthReport.offlineCount} Offline, ${healthReport.blockedCount} Blocked")
                healthReport.providerItems.forEach { item ->
                    val lat = item.latencyMs?.let { "${it}ms" } ?: "-"
                    appendLine("  [${item.compactStatusBadge}] ${item.name} ($lat) — ${item.detail}")
                }
                appendLine()
            }
            if (streamReport != null) {
                appendLine(streamReport.toPlainTextLog())
            }
            if (healthReport == null && streamReport == null) {
                appendLine("No diagnostics run yet.")
            }
        }.trimEnd()

        val DEFAULT_STREAM_TEST_QUERIES: List<StreamQuery> = listOf(
            StreamQuery(
                exactId = "tt0133093",
                source = MediaSource.CINEMETA_MOVIE,
                title = "The Matrix",
                imdbId = "tt0133093",
                tmdbId = "603",
                preferredAudioLanguage = AudioLanguagePreference.AUTO,
            ),
            StreamQuery(
                exactId = "tt15354916",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Jawan",
                imdbId = "tt15354916",
                tmdbId = "872906",
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
            StreamQuery(
                exactId = "21",
                source = MediaSource.ANIME,
                title = "One Piece",
                imdbId = "tt0388629",
                tmdbId = "37854",
                anilistId = 21,
                malId = 21,
                kitsuId = 12,
                seasonNumber = 1,
                episodeNumber = 1,
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            ),
        )
    }
}
