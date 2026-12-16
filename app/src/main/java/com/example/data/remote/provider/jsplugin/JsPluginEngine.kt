package com.example.data.remote.provider.jsplugin

import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.quickJs
import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.data.remote.provider.AnimeStreamProvider
import com.example.anime.data.remote.provider.ProviderResult
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.AppLogger
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderManager
import com.example.data.remote.provider.StreamCandidate
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamProvider
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.toResolvedPlaybackOrNull
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject

data class JsPluginScriptOutcome(
    val rawOutput: String?,
    val consoleLogs: List<String> = emptyList(),
    val errorMessage: String? = null,
)

/**
 * Executes a single Nuvio-compatible JS scraper script's `getStreams(tmdbId, mediaType, season, episode)`
 * and returns the serialized JSON array output.
 */
interface JsPluginScriptExecutor {
    suspend fun executeGetStreams(
        plugin: NuvioPluginDescriptor,
        scriptSource: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        timeoutMs: Long,
    ): String?

    suspend fun executeGetStreamsWithLogs(
        plugin: NuvioPluginDescriptor,
        scriptSource: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        timeoutMs: Long,
    ): JsPluginScriptOutcome = JsPluginScriptOutcome(
        rawOutput = executeGetStreams(
            plugin = plugin,
            scriptSource = scriptSource,
            tmdbId = tmdbId,
            mediaType = mediaType,
            season = season,
            episode = episode,
            timeoutMs = timeoutMs,
        ),
    )
}

/**
 * Embedded QuickJS (`io.github.dokar3:quickjs-kt`) sandbox executor running strictly on
 * [Dispatchers.IO] with DoH-enabled OkHttp `fetch`, Jsoup-backed `cheerio`, `CryptoJS`,
 * `atob`/`btoa`, `URL`/`URLSearchParams`, `axios`, and a strict per-plugin timeout.
 */
class QuickJsPluginExecutor(
    httpClient: OkHttpClient,
) : JsPluginScriptExecutor {

    private val httpBridge = JsPluginHttpBridge(httpClient)

    override suspend fun executeGetStreams(
        plugin: NuvioPluginDescriptor,
        scriptSource: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        timeoutMs: Long,
    ): String? {
        val outcome = executeGetStreamsWithLogs(
            plugin = plugin,
            scriptSource = scriptSource,
            tmdbId = tmdbId,
            mediaType = mediaType,
            season = season,
            episode = episode,
            timeoutMs = timeoutMs,
        )
        if (outcome.errorMessage != null) {
            throw RuntimeException(outcome.errorMessage)
        }
        return outcome.rawOutput
    }

    override suspend fun executeGetStreamsWithLogs(
        plugin: NuvioPluginDescriptor,
        scriptSource: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        timeoutMs: Long,
    ): JsPluginScriptOutcome = withContext(Dispatchers.IO) {
        val domRegistry = JsoupDomRegistry()
        val callTracker = JsPluginCallTracker()
        val consoleLogBuffer = ArrayDeque<String>(MAX_CAPTURED_CONSOLE_LOGS + 1)

        fun recordConsoleLog(level: String, rawMsg: String) {
            val cleaned = rawMsg.replace(Regex("\\s+"), " ").trim().take(160)
            if (cleaned.isEmpty()) return
            val formatted = when (level) {
                "E" -> "[ERR] $cleaned"
                "W" -> "[WARN] $cleaned"
                else -> cleaned
            }
            synchronized(consoleLogBuffer) {
                if (consoleLogBuffer.size >= MAX_CAPTURED_CONSOLE_LOGS) {
                    consoleLogBuffer.removeFirst()
                }
                consoleLogBuffer.addLast(formatted)
            }
        }

        fun snapshotConsoleLogs(): List<String> = synchronized(consoleLogBuffer) {
            consoleLogBuffer.toList()
        }

        try {
            val rawOutput = coroutineScope {
                val watchdog = launch(Dispatchers.IO) {
                    delay(timeoutMs)
                    callTracker.cancelAll()
                }
                try {
                    withTimeoutOrNull(timeoutMs) {
                        quickJs(Dispatchers.IO) {
                            asyncFunction("__nativeFetch") { args ->
                                val requestJson = args.getOrNull(0)?.toString().orEmpty()
                                httpBridge.fetchFromRequestJson(requestJson, callTracker)
                            }

                            asyncFunction("__omniFetch") { args ->
                                val url = args.getOrNull(0)?.toString().orEmpty()
                                val opts = args.getOrNull(1)?.toString()
                                httpBridge.fetch(url, opts, callTracker)
                            }

                            asyncFunction("__omniDelay") { args ->
                                val ms = ((args.getOrNull(0) as? Number)?.toLong() ?: 0L)
                                    .coerceIn(0L, timeoutMs.coerceAtMost(15_000L))
                                delay(ms)
                                true
                            }

                            function("__omniAbortFetch") { args ->
                                val reqId = args.getOrNull(0)?.toString().orEmpty()
                                callTracker.cancelByRequestId(reqId)
                                true
                            }

                            function("__nativeHtmlQuery") { args ->
                                val html = args.getOrNull(0)?.toString().orEmpty()
                                val selector = args.getOrNull(1)?.toString().orEmpty()
                                val op = args.getOrNull(2)?.toString().orEmpty()
                                val arg = args.getOrNull(3)?.toString().orEmpty()
                                domRegistry.queryHtmlJson(html, selector, op, arg)
                            }

                            function("__omniLog") { args ->
                                val level = args.getOrNull(0)?.toString().orEmpty()
                                val msg = args.getOrNull(1)?.toString().orEmpty()
                                recordConsoleLog(level, msg)
                                when (level) {
                                    "E" -> AppLogger.w("JsPlugin[${plugin.id}]", msg)
                                    "W" -> AppLogger.w("JsPlugin[${plugin.id}]", msg)
                                    else -> AppLogger.d("JsPlugin[${plugin.id}]", msg)
                                }
                                true
                            }

                            function("__omniAtob") { args ->
                                runCatching { JsPluginCryptoBridge.atob(args.getOrNull(0)?.toString().orEmpty()) }.getOrDefault("")
                            }
                            function("__omniBtoa") { args ->
                                runCatching { JsPluginCryptoBridge.btoa(args.getOrNull(0)?.toString().orEmpty()) }.getOrDefault("")
                            }
                            function("__omniB64Enc") { args ->
                                runCatching { JsPluginCryptoBridge.base64EncodeUtf8(args.getOrNull(0)?.toString().orEmpty()) }.getOrDefault("")
                            }
                            function("__omniB64Dec") { args ->
                                runCatching { JsPluginCryptoBridge.base64DecodeUtf8(args.getOrNull(0)?.toString().orEmpty()) }.getOrDefault("")
                            }
                            function("__omniHashHex") { args ->
                                val alg = args.getOrNull(0)?.toString().orEmpty()
                                val input = args.getOrNull(1)?.toString().orEmpty()
                                runCatching { JsPluginCryptoBridge.hashHex(alg, input) }.getOrDefault("")
                            }
                            function("__omniAesDecrypt") { args ->
                                val ct = args.getOrNull(0)?.toString().orEmpty()
                                val key = args.getOrNull(1)?.toString().orEmpty()
                                val isRaw = (args.getOrNull(2) as? Boolean) == true
                                val iv = args.getOrNull(3)?.toString()
                                val mode = args.getOrNull(4)?.toString() ?: "CBC"
                                val pad = args.getOrNull(5)?.toString() ?: "PKCS5Padding"
                                JsPluginCryptoBridge.aesDecrypt(ct, key, isRaw, iv, mode, pad)
                            }
                            function("__omniAesEncrypt") { args ->
                                val pt = args.getOrNull(0)?.toString().orEmpty()
                                val key = args.getOrNull(1)?.toString().orEmpty()
                                val isRaw = (args.getOrNull(2) as? Boolean) == true
                                val iv = args.getOrNull(3)?.toString()
                                val mode = args.getOrNull(4)?.toString() ?: "CBC"
                                val pad = args.getOrNull(5)?.toString() ?: "PKCS5Padding"
                                JsPluginCryptoBridge.aesEncrypt(pt, key, isRaw, iv, mode, pad)
                            }

                            // Jsoup-backed Cheerio bridge functions
                            function("__omniCheerioLoad") { args ->
                                domRegistry.load(args.getOrNull(0)?.toString().orEmpty())
                            }
                            function("__omniCheerioSelect") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val ctxId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val sel = args.getOrNull(2)?.toString().orEmpty()
                                domRegistry.select(docId, ctxId, sel)
                            }
                            function("__omniCheerioAttr") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val name = args.getOrNull(2)?.toString().orEmpty()
                                domRegistry.attr(docId, nodeId, name)
                            }
                            function("__omniCheerioText") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                domRegistry.text(docId, nodeId)
                            }
                            function("__omniCheerioHtml") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                domRegistry.html(docId, nodeId)
                            }
                            function("__omniCheerioChildren") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val sel = args.getOrNull(2)?.toString()
                                domRegistry.children(docId, nodeId, sel)
                            }
                            function("__omniCheerioParent") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                domRegistry.parent(docId, nodeId)
                            }
                            function("__omniCheerioClosest") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val sel = args.getOrNull(2)?.toString().orEmpty()
                                domRegistry.closest(docId, nodeId, sel)
                            }
                            function("__omniCheerioFilter") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val idsJson = args.getOrNull(1)?.toString().orEmpty()
                                val sel = args.getOrNull(2)?.toString().orEmpty()
                                domRegistry.filter(docId, idsJson, sel)
                            }
                            function("__omniCheerioHasClass") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val cls = args.getOrNull(2)?.toString().orEmpty()
                                domRegistry.hasClass(docId, nodeId, cls)
                            }
                            function("__omniCheerioNext") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                domRegistry.next(docId, nodeId)
                            }
                            function("__omniCheerioPrev") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                domRegistry.prev(docId, nodeId)
                            }

                            val resultDeferred = CompletableDeferred<Result<String>>()
                            function("__omniResolve") { args ->
                                resultDeferred.complete(Result.success(args.getOrNull(0)?.toString() ?: "[]"))
                                true
                            }
                            function("__omniReject") { args ->
                                val errMsg = args.getOrNull(0)?.toString()?.trim()?.take(240)
                                    ?: "JS plugin execution failed"
                                resultDeferred.complete(Result.failure(RuntimeException(errMsg)))
                                true
                            }

                            // 1. Install sandbox runtime shims (returns primitive String 'ok')
                            evaluate<String?>(JsPluginBootstrapScript.SOURCE)

                            // 2. Load plugin in CommonJS scope and invoke getStreams(tmdbId, mediaType, season, episode)
                            val safeTmdbArg = JSONObject.quote(tmdbId)
                            val safeTypeArg = JSONObject.quote(mediaType)
                            val seasonArg = season?.toString() ?: "null"
                            val episodeArg = episode?.toString() ?: "null"

                            val runnerScript =
                                "(function() {\n" +
                                    "  (async function() {\n" +
                                    "    try {\n" +
                                    "      var module = { exports: {} };\n" +
                                    "      var exports = module.exports;\n" +
                                    "      (function(module, exports, require) {\n" +
                                    scriptSource + "\n" +
                                    "        if (typeof getStreams === 'function' && !module.exports.getStreams) {\n" +
                                    "          module.exports.getStreams = getStreams;\n" +
                                    "        }\n" +
                                    "      })(module, exports, globalThis.require);\n" +
                                    "      var fn = null;\n" +
                                    "      if (module.exports && typeof module.exports.getStreams === 'function') {\n" +
                                    "        fn = module.exports.getStreams;\n" +
                                    "      } else if (module.exports && module.exports.default && typeof module.exports.default.getStreams === 'function') {\n" +
                                    "        fn = module.exports.default.getStreams;\n" +
                                    "      } else if (typeof module.exports === 'function') {\n" +
                                    "        fn = module.exports;\n" +
                                    "      } else if (typeof globalThis.getStreams === 'function') {\n" +
                                    "        fn = globalThis.getStreams;\n" +
                                    "      }\n" +
                                    "      if (!fn) {\n" +
                                    "        throw new Error('Plugin does not export getStreams(tmdbId, mediaType, season, episode)');\n" +
                                    "      }\n" +
                                    "      var result = await fn($safeTmdbArg, $safeTypeArg, $seasonArg, $episodeArg);\n" +
                                    "      __omniResolve(JSON.stringify(result || []));\n" +
                                    "    } catch (err) {\n" +
                                    "      var baseMsg = (err && err.message) ? String(err.message) : String(err);\n" +
                                    "      var stackTxt = (err && err.stack) ? String(err.stack).replace(/\\s+/g, ' ').trim() : '';\n" +
                                    "      var combined = stackTxt && stackTxt.indexOf(baseMsg) === -1 ? (baseMsg + ' | ' + stackTxt) : (stackTxt || baseMsg);\n" +
                                    "      __omniReject(combined.slice(0, 200));\n" +
                                    "    }\n" +
                                    "  })();\n" +
                                    "  return 'started';\n" +
                                    "})();"

                            try {
                                evaluate<String?>(runnerScript)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (evalErr: Throwable) {
                                val trace = buildString {
                                    append(evalErr.message?.trim().orEmpty().ifBlank { evalErr.javaClass.simpleName })
                                    val causeMsg = evalErr.cause?.message?.trim()
                                    if (!causeMsg.isNullOrBlank() && !contains(causeMsg)) {
                                        append(" | ").append(causeMsg)
                                    }
                                }.take(200)
                                resultDeferred.complete(
                                    Result.failure(
                                        RuntimeException(trace, evalErr),
                                    ),
                                )
                            }
                            resultDeferred.await().getOrThrow()
                        }
                    }
                } finally {
                    watchdog.cancel()
                    callTracker.cancelAll()
                }
            }
            JsPluginScriptOutcome(
                rawOutput = rawOutput,
                consoleLogs = snapshotConsoleLogs(),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            if (callTracker.isCancelled) {
                return@withContext JsPluginScriptOutcome(
                    rawOutput = null,
                    consoleLogs = snapshotConsoleLogs(),
                    errorMessage = null,
                )
            }
            val detail = e.message?.replace(Regex("\\s+"), " ")?.trim()?.take(200)?.takeIf { it.isNotEmpty() }
                ?: e.javaClass.simpleName
            JsPluginScriptOutcome(
                rawOutput = null,
                consoleLogs = snapshotConsoleLogs(),
                errorMessage = detail,
            )
        } finally {
            callTracker.cancelAll()
            domRegistry.clear()
        }
    }

    companion object {
        private const val MAX_CAPTURED_CONSOLE_LOGS: Int = 3
    }
}

data class JsPluginDiagnosticResult(
    val pluginId: String,
    val pluginName: String,
    val repoName: String,
    val rawCandidateCount: Int,
    val verifiedCount: Int,
    val latencyMs: Long,
    val errorMessage: String? = null,
    val softFallbackCount: Int = 0,
    val errorDetailSnippet: String? = null,
    val consoleLogs: List<String> = emptyList(),
    val statusBadge: String = classifyPluginStatus(verifiedCount, rawCandidateCount, errorMessage, softFallbackCount),
) {
    companion object {
        fun classifyPluginStatus(
            verifiedCount: Int,
            rawCandidateCount: Int,
            errorMessage: String?,
            softFallbackCount: Int = 0,
        ): String {
            if (verifiedCount > 0) return "OK"
            if (softFallbackCount > 0) return "403"
            val err = errorMessage?.lowercase().orEmpty()
            return when {
                err.contains("timed out") || err.contains("timeout") -> "Timeout"
                err.contains("403") || err.contains("429") || err.contains("blocked") || err.contains("cloudflare") -> "403"
                err.contains("js ") || err.contains("syntax") || err.contains("referenceerror") ||
                    err.contains("typeerror") || err.contains("does not export") || err.contains("exception") -> "JS Error"
                rawCandidateCount == 0 && (err.isBlank() || err.contains("0 ") || err.contains("no stream")) -> "0 results"
                err.isNotBlank() -> "JS Error"
                else -> "0 results"
            }
        }
    }
}

/**
 * On-device Nuvio-compatible JavaScript plugin execution engine implementing [StreamProvider].
 * Runs at most the top 5 priority-ranked compatible plugins concurrently with a strict
 * 12-second per-plugin & overall timeout, cancelling slow in-flight sockets immediately.
 */
class JsPluginEngine(
    val repository: JsPluginRepository,
    private val scriptExecutor: JsPluginScriptExecutor,
    private val perPluginTimeoutMs: Long = DEFAULT_PLUGIN_TIMEOUT_MS,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val tmdbIdLookup: suspend (exactId: String, source: MediaSource) -> String? = { _, _ -> null },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
    private val maxPluginsPerQuery: Int = MAX_PLUGINS_PER_QUERY,
) : StreamProvider {

    constructor(
        repository: JsPluginRepository,
        httpClient: OkHttpClient,
        tmdbIdLookup: suspend (exactId: String, source: MediaSource) -> String? = { _, _ -> null },
    ) : this(
        repository = repository,
        scriptExecutor = QuickJsPluginExecutor(httpClient),
        tmdbIdLookup = tmdbIdLookup,
    )

    override val providerId: String = PROVIDER_ID
    override val displayName: String = "JS Scraper Plugins"
    override val supportsHindiAudio: Boolean = true

    override suspend fun isEnabled(): Boolean =
        repository.getActivePlugins(forceRefresh = false).isNotEmpty()

    override suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<StreamCandidate>()
        withTimeoutOrNull(overallTimeoutMs) {
            val activePlugins = repository.getActivePlugins(forceRefresh = false)
                .filter { it.supportsMediaSource(query.source) }
                .sortedWith(
                    compareBy<NuvioPluginDescriptor> { plugin ->
                        plugin.priorityRankFor(query.source)
                    }.thenBy { it.name.lowercase() },
                )
                .take(maxPluginsPerQuery.coerceAtLeast(1))

            if (activePlugins.isEmpty()) return@withTimeoutOrNull

            val resolvedTmdbId = resolveEffectiveTmdbId(query) ?: return@withTimeoutOrNull
            val nuvioMediaType = toNuvioMediaType(query.source)
            val season = if (query.source.isSeries || query.source == MediaSource.ANIME) {
                (query.seasonNumber ?: 1).coerceAtLeast(1)
            } else {
                null
            }
            val episode = if (query.source.isSeries || query.source == MediaSource.ANIME) {
                (query.episodeNumber ?: 1).coerceAtLeast(1)
            } else {
                null
            }

            // Launch prioritized plugins concurrently with bounded parallelism (4-5 at a time)
            // and return progressively as soon as usable streams arrive.
            coroutineScope {
                val concurrency = Semaphore(batchSize.coerceIn(2, 5))
                val resultsChannel = Channel<JsPluginExecutionResult>(capacity = activePlugins.size)

                val workers = activePlugins.map { plugin ->
                    launch(Dispatchers.IO) {
                        val res = concurrency.withPermit {
                            executeSinglePlugin(
                                plugin = plugin,
                                tmdbId = resolvedTmdbId,
                                mediaType = nuvioMediaType,
                                season = season,
                                episode = episode,
                            )
                        }
                        resultsChannel.trySend(res)
                    }
                }

                var received = 0
                var graceDeadlineMs: Long? = null
                while (received < activePlugins.size) {
                    val waitMs = graceDeadlineMs?.let { (it - clock()).coerceAtLeast(1L) }
                    val next = if (waitMs != null) {
                        withTimeoutOrNull(waitMs) { resultsChannel.receive() }
                    } else {
                        resultsChannel.receive()
                    }
                    if (next == null) {
                        // Grace window elapsed after getting usable streams; stop waiting on slow plugins
                        break
                    }
                    received++
                    if (next.candidates.isNotEmpty()) {
                        collected += next.candidates
                        val hasPreferred = query.preferredAudioLanguage != AudioLanguagePreference.HINDI ||
                            collected.any { it.hasHindiAudio }
                        if (collected.size >= 4 && hasPreferred) {
                            break
                        }
                        if (graceDeadlineMs == null) {
                            graceDeadlineMs = clock() + PROGRESSIVE_GRACE_MS
                        }
                    }
                }

                workers.forEach { it.cancel() }
                resultsChannel.close()
                coroutineContext.cancelChildren()
            }
        }

        ProviderManager.filterAndRankCandidates(
            candidates = collected,
            preferredAudioLanguage = query.preferredAudioLanguage,
        )
    }

    suspend fun executeSinglePlugin(
        plugin: NuvioPluginDescriptor,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        forceRefreshScript: Boolean = false,
    ): JsPluginExecutionResult = withContext(Dispatchers.IO) {
        val started = clock()
        try {
            val script = repository.loadScriptSource(plugin, forceRefresh = forceRefreshScript)
            if (script.isNullOrBlank()) {
                return@withContext JsPluginExecutionResult(
                    plugin = plugin,
                    latencyMs = (clock() - started).coerceAtLeast(1L),
                    errorMessage = "Script download failed",
                )
            }
            val outcome = scriptExecutor.executeGetStreamsWithLogs(
                plugin = plugin,
                scriptSource = script,
                tmdbId = tmdbId,
                mediaType = mediaType,
                season = season,
                episode = episode,
                timeoutMs = perPluginTimeoutMs,
            )
            val latency = (clock() - started).coerceAtLeast(1L)
            if (outcome.errorMessage != null) {
                return@withContext JsPluginExecutionResult(
                    plugin = plugin,
                    latencyMs = latency,
                    errorMessage = "JS Error: ${outcome.errorMessage}",
                    consoleLogs = outcome.consoleLogs,
                )
            }
            val rawOutput = outcome.rawOutput
            if (rawOutput == null) {
                return@withContext JsPluginExecutionResult(
                    plugin = plugin,
                    latencyMs = latency,
                    errorMessage = "Timed out after ${perPluginTimeoutMs / 1000}s",
                    consoleLogs = outcome.consoleLogs,
                )
            }
            val candidates = NuvioManifestParser.parseJsStreamOutput(rawOutput, plugin)
            JsPluginExecutionResult(
                plugin = plugin,
                candidates = candidates,
                latencyMs = latency,
                errorMessage = if (candidates.isEmpty()) "0 playable streams returned" else null,
                consoleLogs = outcome.consoleLogs,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            val latency = (clock() - started).coerceAtLeast(1L)
            val detail = e.message?.replace(Regex("\\s+"), " ")?.trim()?.take(200)?.takeIf { it.isNotEmpty() }
                ?: e.javaClass.simpleName
            AppLogger.w("JsPluginEngine", "Plugin ${plugin.id} execution failed: $detail")
            JsPluginExecutionResult(
                plugin = plugin,
                latencyMs = latency,
                errorMessage = "JS Error: $detail",
            )
        }
    }

    /**
     * Runs each enabled compatible JS plugin against [query] for Settings -> Provider Health
     * "Test Stream Resolution", optionally verifying returned stream URLs via [verifier].
     */
    suspend fun runDiagnosticsForQuery(
        query: StreamQuery,
        verifier: StreamCandidateVerifier? = null,
        maxPluginsToTest: Int = 8,
    ): List<JsPluginDiagnosticResult> = withContext(Dispatchers.IO) {
        val activePlugins = repository.getActivePlugins(forceRefresh = false)
            .filter { it.supportsMediaSource(query.source) }
            .sortedWith(
                compareBy<NuvioPluginDescriptor> { plugin ->
                    plugin.priorityRankFor(query.source)
                }.thenBy { it.name.lowercase() },
            )
            .take(maxPluginsToTest)

        if (activePlugins.isEmpty()) return@withContext emptyList()
        val resolvedTmdbId = resolveEffectiveTmdbId(query) ?: return@withContext emptyList()
        val nuvioMediaType = toNuvioMediaType(query.source)
        val season = if (query.source.isSeries || query.source == MediaSource.ANIME) {
            (query.seasonNumber ?: 1).coerceAtLeast(1)
        } else {
            null
        }
        val episode = if (query.source.isSeries || query.source == MediaSource.ANIME) {
            (query.episodeNumber ?: 1).coerceAtLeast(1)
        } else {
            null
        }

        coroutineScope {
            val concurrency = Semaphore(batchSize.coerceIn(2, 5))
            activePlugins.map { plugin ->
                async(Dispatchers.IO) {
                    val exec = concurrency.withPermit {
                        executeSinglePlugin(
                            plugin = plugin,
                            tmdbId = resolvedTmdbId,
                            mediaType = nuvioMediaType,
                            season = season,
                            episode = episode,
                        )
                    }
                    var verifiedCount = 0
                    var softFallbackCount = 0
                    var verifyErr: String? = null
                    var detailSnippet: String? = exec.errorMessage
                        ?.takeIf { it.startsWith("JS Error:", ignoreCase = true) }
                        ?.removePrefix("JS Error:")
                        ?.trim()
                        ?.take(200)
                    if (verifier != null && exec.candidates.isNotEmpty()) {
                        for (cand in exec.candidates.take(3)) {
                            when (val probe = verifier.verify(cand.url, cand.headers)) {
                                is StreamProbeResult.Verified -> verifiedCount++
                                is StreamProbeResult.Rejected -> {
                                    if (probe.isSoftFallback403Eligible) {
                                        softFallbackCount++
                                    }
                                    if (verifyErr == null) {
                                        val statusPrefix = probe.httpStatus?.let { "HTTP $it — " }.orEmpty()
                                        verifyErr = "$statusPrefix${probe.reason}"
                                    }
                                    if (detailSnippet == null && !probe.errorBodySnippet.isNullOrBlank()) {
                                        detailSnippet = probe.errorBodySnippet.take(200)
                                    }
                                }
                            }
                        }
                    } else {
                        verifiedCount = exec.candidates.size
                    }

                    val capturedLogs = if (verifiedCount == 0 || exec.candidates.isEmpty()) {
                        exec.consoleLogs.takeLast(3)
                    } else {
                        emptyList()
                    }
                    if (detailSnippet == null && capturedLogs.isNotEmpty()) {
                        detailSnippet = "console: ${capturedLogs.joinToString(" | ")}".take(200)
                    }

                    val softFallbackSuffix = if (verifiedCount == 0 && softFallbackCount > 0) {
                        " ($softFallbackCount soft-fallback queued)"
                    } else {
                        ""
                    }
                    JsPluginDiagnosticResult(
                        pluginId = plugin.id,
                        pluginName = plugin.name,
                        repoName = plugin.repoName,
                        rawCandidateCount = exec.candidates.size,
                        verifiedCount = verifiedCount,
                        latencyMs = exec.latencyMs,
                        errorMessage = when {
                            exec.candidates.isEmpty() -> exec.errorMessage ?: "0 streams"
                            verifiedCount == 0 && verifyErr != null -> "Verify failed: $verifyErr$softFallbackSuffix"
                            else -> null
                        },
                        softFallbackCount = softFallbackCount,
                        errorDetailSnippet = detailSnippet?.take(200),
                        consoleLogs = capturedLogs,
                    )
                }
            }.awaitAll()
        }
    }

    /**
     * Wraps this [JsPluginEngine] as a [MediaStreamProvider] for [com.example.data.remote.provider.StreamOrchestrator].
     * Never fabricates placeholder/dummy URLs when zero streams are returned.
     */
    fun asMediaStreamProvider(
        titleLookup: suspend (exactId: String, source: MediaSource) -> String? = { _, _ -> null },
    ): MediaStreamProvider = object : MediaStreamProvider {
        override val providerId: String = PROVIDER_ID

        override suspend fun isConfigured(): Boolean = this@JsPluginEngine.isEnabled()

        override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
            resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

        override suspend fun resolveEpisodeStream(
            tmdbId: Long,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult = resolveEpisodeByExactId(
            exactId = tmdbId.toString(),
            source = MediaSource.TMDB_TV,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        override suspend fun resolveMovieByExactId(
            exactId: String,
            source: MediaSource,
        ): PlaybackResolutionResult {
            val cleanId = exactId.trim()
            if (cleanId.isEmpty()) return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
            val title = runCatching { titleLookup(cleanId, source) }.getOrNull().orEmpty()
            val query = StreamQuery(
                exactId = cleanId,
                source = source,
                title = title,
                imdbId = cleanId.takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = cleanId.removePrefix("tmdb:").takeIf { it.all(Char::isDigit) && it.isNotEmpty() },
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            )
            val candidates = resolveStreams(query)
            val playback = candidates.toResolvedPlaybackOrNull(
                exactId = cleanId,
                source = source,
                title = title.ifBlank { cleanId },
                providerId = PROVIDER_ID,
            ) ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            return PlaybackResolutionResult.Success(playback)
        }

        override suspend fun resolveEpisodeByExactId(
            exactId: String,
            source: MediaSource,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult {
            val cleanId = exactId.trim()
            if (cleanId.isEmpty() || seasonNumber <= 0 || episodeNumber <= 0) {
                return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
            }
            val title = runCatching { titleLookup(cleanId, source) }.getOrNull().orEmpty()
            val query = StreamQuery(
                exactId = cleanId,
                source = source,
                title = title,
                imdbId = cleanId.takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = cleanId.removePrefix("tmdb:").takeIf { it.all(Char::isDigit) && it.isNotEmpty() },
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                preferredAudioLanguage = AudioLanguagePreference.HINDI,
            )
            val candidates = resolveStreams(query)
            val playback = candidates.toResolvedPlaybackOrNull(
                exactId = cleanId,
                source = source,
                title = title.ifBlank { cleanId },
                providerId = PROVIDER_ID,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            ) ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            return PlaybackResolutionResult.Success(playback)
        }
    }

    /**
     * Wraps anime-capable JS plugins (e.g. AnimeSalt, AnimeWorld, ToonStream, HiAnime)
     * as an [AnimeStreamProvider] for [com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator].
     */
    fun asAnimeStreamProvider(
        titleByAnilistIdProvider: suspend (Int) -> String? = { null },
    ): AnimeStreamProvider = object : AnimeStreamProvider {
        override val providerId: String = ANIME_PROVIDER_ID

        override suspend fun isConfigured(): Boolean = this@JsPluginEngine.isEnabled()

        override suspend fun getEpisodes(
            anilistId: Int,
            audioTrack: AnimeAudioTrack,
        ): ProviderResult<List<AnimeEpisode>> {
            // JS stream scraper plugins resolve playable streams on demand and do not provide
            // authoritative season/episode metadata. Defer episode lists to real metadata
            // hydrators (TMDB / Cinemeta / TVmaze / Jikan / Kitsu) instead of fabricating
            // placeholder "Episode 1..200" stubs.
            return ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
        }

        override suspend fun getEpisodeStream(
            anilistId: Int,
            episodeNumber: Int,
            episodeId: String,
            audioTrack: AnimeAudioTrack,
        ): ProviderResult<AnimeResolvedStream> {
            if (anilistId <= 0 || episodeNumber <= 0) {
                return ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
            }
            val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
            val title = runCatching { titleByAnilistIdProvider(anilistId) }.getOrNull()
                ?: mapping?.canonicalTitle
                ?: ""
            val preferredLang = when (audioTrack) {
                AnimeAudioTrack.HINDI -> AudioLanguagePreference.HINDI
                AnimeAudioTrack.DUB -> AudioLanguagePreference.ENGLISH
                AnimeAudioTrack.SUB -> AudioLanguagePreference.JAPANESE
            }
            val parsedSeasonEpisode = parseSeasonAndEpisodeFromId(episodeId, fallbackEpisode = episodeNumber)
            val query = StreamQuery(
                exactId = mapping?.imdbId ?: anilistId.toString(),
                source = MediaSource.ANIME,
                title = title,
                imdbId = mapping?.imdbId,
                tmdbId = mapping?.tmdbId?.toString(),
                anilistId = anilistId,
                malId = mapping?.malId,
                kitsuId = mapping?.kitsuId,
                seasonNumber = parsedSeasonEpisode.first,
                episodeNumber = parsedSeasonEpisode.second,
                preferredAudioLanguage = preferredLang,
            )
            val candidates = resolveStreams(query)
            if (candidates.isEmpty()) {
                return ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
            }
            val primary = candidates.first()
            val sources = candidates.take(36).map { c ->
                AnimeStreamQualitySource(
                    url = c.url,
                    quality = c.quality,
                    isM3u8 = c.mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
                        c.url.contains(".m3u8", ignoreCase = true),
                )
            }
            val animeSubs = primary.subtitles.map { sub ->
                AnimeSubtitleTrack(
                    url = sub.url,
                    lang = sub.language ?: "en",
                    label = sub.label,
                    mimeType = sub.mimeType,
                )
            }
            return ProviderResult.Success(
                AnimeResolvedStream(
                    anilistId = anilistId,
                    episodeNumber = episodeNumber,
                    episodeId = episodeId.ifBlank { "jsplugin:$anilistId:$episodeNumber" },
                    audioTrack = audioTrack,
                    providerId = primary.providerId,
                    primaryUrl = primary.url,
                    sources = sources,
                    headers = AnimeStreamHeaders.fromRawMap(primary.headers),
                    subtitles = animeSubs,
                    requestHeaders = primary.headers,
                    audioLanguages = primary.audioLanguages,
                ),
            )
        }

        override suspend fun testConnection(overrideBaseUrl: String?): ProviderHealthResult {
            val started = clock()
            val catalog = repository.loadCatalog(forceRefresh = false)
            val active = catalog.plugins.count { it.isActive }
            val latency = (clock() - started).coerceAtLeast(1L)
            return ProviderHealthResult(
                providerId = providerId,
                isHealthy = active > 0,
                latencyMs = latency,
                statusReason = if (active > 0) ProviderHealthStatus.CONNECTED else ProviderHealthStatus.NOT_CONFIGURED,
            )
        }
    }

    private suspend fun resolveEffectiveTmdbId(query: StreamQuery): String? {
        query.effectiveTmdbId?.let { return it }
        query.anilistId?.let { id ->
            AnimeIdMappingRepository.findByAnilistId(id)?.tmdbId?.toString()?.let { return it }
        }
        query.effectiveImdbId?.let { imdb ->
            AnimeIdMappingRepository.findByImdbId(imdb)?.tmdbId?.toString()?.let { return it }
        }
        val lookedUp = runCatching { tmdbIdLookup(query.exactId, query.source) }.getOrNull()
            ?.trim()
            ?.removePrefix("tmdb:")
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        if (lookedUp != null) return lookedUp
        // Fall back to IMDb ID (some plugins accept tt... IDs directly if TMDB ID isn't available)
        return query.effectiveImdbId
    }

    private fun toNuvioMediaType(source: MediaSource): String = when (source) {
        MediaSource.CINEMETA_MOVIE, MediaSource.TMDB_MOVIE, MediaSource.ARCHIVE_MOVIE -> "movie"
        MediaSource.CINEMETA_SERIES, MediaSource.TMDB_TV, MediaSource.TVMAZE_TV, MediaSource.ANIME -> "tv"
        MediaSource.IPTV_CHANNEL -> "tv"
    }

    companion object {
        const val PROVIDER_ID = "js_plugin_engine"
        const val ANIME_PROVIDER_ID = "js_plugins_anime"
        const val MAX_PLUGINS_PER_QUERY: Int = 5
        const val DEFAULT_PLUGIN_TIMEOUT_MS: Long = 12_000L
        const val DEFAULT_OVERALL_TIMEOUT_MS: Long = 12_000L
        const val DEFAULT_BATCH_SIZE: Int = 5
        private const val PROGRESSIVE_GRACE_MS: Long = 350L

        private val COLON_SEASON_EP_REGEX = Regex("""(?:^|:)(?:tt\d+|tmdb:\d+|\d+):(\d+):(\d+)$""", RegexOption.IGNORE_CASE)
        private val S_E_REGEX = Regex("""s(\d+)[\s:._-]*e(\d+)""", RegexOption.IGNORE_CASE)

        internal fun parseSeasonAndEpisodeFromId(episodeId: String, fallbackEpisode: Int): Pair<Int, Int> {
            val trimmed = episodeId.trim()
            COLON_SEASON_EP_REGEX.find(trimmed)?.let { m ->
                val s = m.groupValues[1].toIntOrNull()
                val e = m.groupValues[2].toIntOrNull()
                if (s != null && s > 0 && e != null && e > 0) return s to e
            }
            S_E_REGEX.find(trimmed)?.let { m ->
                val s = m.groupValues[1].toIntOrNull()
                val e = m.groupValues[2].toIntOrNull()
                if (s != null && s > 0 && e != null && e > 0) return s to e
            }
            return 1 to fallbackEpisode.coerceAtLeast(1)
        }
    }
}
