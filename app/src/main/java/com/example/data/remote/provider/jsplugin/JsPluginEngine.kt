package com.example.data.remote.provider.jsplugin

import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.quickJs
import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.core.AppLogger
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.StreamCandidate
import com.example.data.remote.provider.StreamCandidateRanker
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamLanguageDetector
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamQuery
import com.example.data.remote.provider.prioritizeFailureReason
import com.example.data.remote.provider.raceWithGraceWindow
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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

        val watchdogTriggered = AtomicBoolean(false)
        try {
            val rawOutput = coroutineScope {
                val watchdog = launch(Dispatchers.IO) {
                    delay(timeoutMs)
                    watchdogTriggered.set(true)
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
                                    .coerceIn(0L, timeoutMs.coerceAtMost(18_000L))
                                val timerId = args.getOrNull(1)?.toString().orEmpty()
                                callTracker.awaitDelay(ms, timerId)
                            }

                            function("__omniCancelDelay") { args ->
                                val timerId = args.getOrNull(0)?.toString().orEmpty()
                                callTracker.cancelDelay(timerId)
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
                            function("__omniHashBytesHex") { args ->
                                val alg = args.getOrNull(0)?.toString().orEmpty()
                                val dataHex = args.getOrNull(1)?.toString().orEmpty()
                                runCatching { JsPluginCryptoBridge.hashBytesHex(alg, dataHex) }.getOrDefault("")
                            }
                            function("__omniHmacHex") { args ->
                                val alg = args.getOrNull(0)?.toString().orEmpty()
                                val dataHex = args.getOrNull(1)?.toString().orEmpty()
                                val keyHex = args.getOrNull(2)?.toString().orEmpty()
                                runCatching { JsPluginCryptoBridge.hmacBytesHex(alg, dataHex, keyHex) }.getOrDefault("")
                            }
                            function("__omniRandomHex") { args ->
                                val count = ((args.getOrNull(0) as? Number)?.toInt() ?: 16).coerceIn(0, 4096)
                                JsPluginCryptoBridge.randomHex(count)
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
                            function("__omniCheerioAttribs") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                domRegistry.attribsJson(docId, nodeId)
                            }
                            function("__omniCheerioTagName") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                domRegistry.tagName(docId, nodeId)
                            }
                            function("__omniCheerioIs") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val sel = args.getOrNull(2)?.toString().orEmpty()
                                domRegistry.matchesSelector(docId, nodeId, sel)
                            }
                            function("__omniCheerioSiblings") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val sel = args.getOrNull(2)?.toString()
                                domRegistry.siblings(docId, nodeId, sel)
                            }
                            function("__omniCheerioNextAll") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val sel = args.getOrNull(2)?.toString()
                                domRegistry.nextAll(docId, nodeId, sel)
                            }
                            function("__omniCheerioPrevAll") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val sel = args.getOrNull(2)?.toString()
                                domRegistry.prevAll(docId, nodeId, sel)
                            }
                            function("__omniCheerioSetAttr") { args ->
                                val docId = (args.getOrNull(0) as? Number)?.toInt() ?: -1
                                val nodeId = (args.getOrNull(1) as? Number)?.toInt() ?: -1
                                val name = args.getOrNull(2)?.toString().orEmpty()
                                val value = args.getOrNull(3)?.toString()
                                domRegistry.setAttr(docId, nodeId, name, value)
                                true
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
            if (watchdogTriggered.get()) {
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
    val errorDetailSnippet: String? = null,
    val consoleLogs: List<String> = emptyList(),
    val statusBadge: String = classifyPluginStatus(verifiedCount, rawCandidateCount, errorMessage),
) {
    companion object {
        fun classifyPluginStatus(
            verifiedCount: Int,
            rawCandidateCount: Int,
            errorMessage: String?,
        ): String {
            if (verifiedCount > 0) return "OK"
            val err = errorMessage?.lowercase().orEmpty()
            return when {
                err.contains("timed out") || err.contains("timeout") -> "Timeout"
                err.contains("429") || err.contains("rate limit") || err.contains("too many requests") -> "429"
                err.contains("403") || err.contains("blocked") || err.contains("cloudflare") -> "403"
                err.contains("js ") || err.contains("syntax") || err.contains("referenceerror") ||
                    err.contains("typeerror") || err.contains("does not export") || err.contains("exception") -> "JS Error"
                rawCandidateCount == 0 && (err.isBlank() || err.contains("0 ") || err.contains("no stream")) -> "0 results"
                err.isNotBlank() -> "JS Error"
                else -> "0 results"
            }
        }
    }
}

data class JsPluginBatchResolution(
    val candidates: List<StreamCandidate>,
    val failureReason: PlaybackErrorReason? = null,
)

/**
 * On-device Nuvio-compatible JavaScript plugin execution engine.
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
) {

    constructor(
        repository: JsPluginRepository,
        httpClient: OkHttpClient,
        tmdbIdLookup: suspend (exactId: String, source: MediaSource) -> String? = { _, _ -> null },
    ) : this(
        repository = repository,
        scriptExecutor = QuickJsPluginExecutor(httpClient),
        tmdbIdLookup = tmdbIdLookup,
    )

    val providerId: String = PROVIDER_ID
    val displayName: String = "JS Scraper Plugins"
    val supportsHindiAudio: Boolean = true

    suspend fun isEnabled(): Boolean =
        repository.getActivePlugins(forceRefresh = false).isNotEmpty()

    suspend fun resolveStreams(query: StreamQuery): List<StreamCandidate> =
        resolveStreamsDetailed(query).candidates

    suspend fun resolveStreamsDetailed(query: StreamQuery): JsPluginBatchResolution = withContext(Dispatchers.IO) {
        val activePlugins = repository.getActivePlugins(forceRefresh = false)
            .filter { it.enabledInManifest && it.supportsMediaSource(query.source) }
            .sortedWith(
                compareBy<NuvioPluginDescriptor> { plugin ->
                    plugin.priorityRankFor(query.source)
                }.thenBy { it.name.lowercase() },
            )
            .take(maxPluginsPerQuery.coerceAtLeast(1))

        if (activePlugins.isEmpty()) {
            return@withContext JsPluginBatchResolution(
                candidates = emptyList(),
                failureReason = PlaybackErrorReason.PROVIDER_UNCONFIGURED,
            )
        }

        val resolvedTmdbId = resolveEffectiveTmdbId(query)
            ?: return@withContext JsPluginBatchResolution(
                candidates = emptyList(),
                failureReason = PlaybackErrorReason.ID_MISMATCH,
            )

        val nuvioMediaType = toNuvioMediaType(query.source)
        val (season, episode) = if (query.source.isEpisodic) {
            if (query.seasonNumber != null) {
                query.seasonNumber.coerceAtLeast(1) to (query.episodeNumber ?: 1).coerceAtLeast(1)
            } else {
                StreamQuery.parseSeasonAndEpisodeFromId(
                    episodeId = query.episodeId,
                    fallbackEpisode = query.episodeNumber ?: 1,
                )
            }
        } else {
            null to null
        }

        val concurrency = Semaphore(batchSize.coerceIn(2, 6))
        val candidateTotal = AtomicInteger(0)
        val outcomes = raceWithGraceWindow(
            items = activePlugins,
            perItemTimeoutMs = perPluginTimeoutMs,
            overallTimeoutMs = overallTimeoutMs,
            graceWindowMs = PROGRESSIVE_GRACE_MS,
            hasSuccess = { res -> res.candidates.isNotEmpty() },
            shouldFinishImmediately = { res ->
                if (res.candidates.isEmpty()) {
                    false
                } else {
                    val newTotal = candidateTotal.addAndGet(res.candidates.size)
                    val hasPreferred = query.preferredAudioLanguage == AudioLanguagePreference.AUTO ||
                        res.candidates.any { StreamLanguageDetector.matchesPreference(it, query.preferredAudioLanguage) }
                    newTotal >= 4 && hasPreferred
                }
            },
            worker = { plugin ->
                concurrency.withPermit {
                    executeSinglePlugin(
                        plugin = plugin,
                        tmdbId = resolvedTmdbId,
                        mediaType = nuvioMediaType,
                        season = season,
                        episode = episode,
                    )
                }
            },
        )

        val ranked = StreamCandidateRanker.filterAndRankCandidates(
            candidates = outcomes.flatMap { it.candidates },
            preferredAudioLanguage = query.preferredAudioLanguage,
        )
        if (ranked.isNotEmpty()) {
            return@withContext JsPluginBatchResolution(candidates = ranked, failureReason = null)
        }

        val failureReasons = outcomes.mapNotNull(::classifyExecutionFailure)
        val aggregatedReason = if (failureReasons.isNotEmpty()) {
            prioritizeFailureReason(failureReasons)
        } else {
            PlaybackErrorReason.NO_PLAYABLE_STREAM
        }
        JsPluginBatchResolution(
            candidates = emptyList(),
            failureReason = aggregatedReason,
        )
    }

    private fun classifyExecutionFailure(exec: JsPluginExecutionResult): PlaybackErrorReason? {
        if (exec.candidates.isNotEmpty()) return null
        val err = exec.errorMessage?.lowercase().orEmpty()
        return when {
            err.contains("403") ||
                err.contains("429") ||
                err.contains("blocked") ||
                err.contains("cloudflare") -> PlaybackErrorReason.ANTI_BOT_OR_BLOCKED

            err.contains("timed out") ||
                err.contains("timeout") ||
                err.contains("script download failed") ||
                err.contains("network") ||
                err.contains("socket") ||
                err.contains("connect") ||
                err.contains("js error:") -> PlaybackErrorReason.NETWORK_ERROR

            else -> PlaybackErrorReason.NO_PLAYABLE_STREAM
        }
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
        if (!plugin.enabledInManifest) {
            return@withContext JsPluginExecutionResult(
                plugin = plugin,
                latencyMs = (clock() - started).coerceAtLeast(1L),
                errorMessage = "Disabled in manifest.json",
            )
        }
        try {
            val script = when (val scriptRes = repository.loadScriptSourceDetailed(plugin, forceRefresh = forceRefreshScript)) {
                is ScriptLoadResult.Success -> scriptRes.script
                is ScriptLoadResult.Failed -> {
                    return@withContext JsPluginExecutionResult(
                        plugin = plugin,
                        latencyMs = (clock() - started).coerceAtLeast(1L),
                        errorMessage = "Script download failed: ${scriptRes.errorMessage}",
                    )
                }
            }
            if (script.isBlank()) {
                return@withContext JsPluginExecutionResult(
                    plugin = plugin,
                    latencyMs = (clock() - started).coerceAtLeast(1L),
                    errorMessage = "Script download failed: Empty script",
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
            .filter { it.enabledInManifest && it.supportsMediaSource(query.source) }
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
            val concurrency = Semaphore(batchSize.coerceIn(2, 6))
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
                    var verifyErr: String? = null
                    var detailSnippet: String? = exec.errorMessage
                        ?.takeIf { it.startsWith("JS Error:", ignoreCase = true) }
                        ?.removePrefix("JS Error:")
                        ?.trim()
                        ?.take(200)
                    if (verifier != null && exec.candidates.isNotEmpty()) {
                        for (cand in exec.candidates) {
                            if (verifiedCount >= 2) break
                            when (val probe = verifier.verify(cand.url, cand.headers)) {
                                is StreamProbeResult.Verified -> verifiedCount++
                                is StreamProbeResult.Rejected -> {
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

                    JsPluginDiagnosticResult(
                        pluginId = plugin.id,
                        pluginName = plugin.name,
                        repoName = plugin.repoName,
                        rawCandidateCount = exec.candidates.size,
                        verifiedCount = verifiedCount,
                        latencyMs = exec.latencyMs,
                        errorMessage = when {
                            exec.candidates.isEmpty() -> exec.errorMessage ?: "0 streams"
                            verifiedCount == 0 && verifyErr != null -> "Verify failed: $verifyErr"
                            else -> null
                        },
                        errorDetailSnippet = detailSnippet?.take(200),
                        consoleLogs = capturedLogs,
                    )
                }
            }.awaitAll()
        }
    }

    /**
     * Wraps this [JsPluginEngine] as a [MediaStreamProvider] for [com.example.data.remote.provider.StreamOrchestrator].
     * Preserves Movies, Series, and Anime cross-IDs, parsed episode season/number, and user audio preference.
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

        override suspend fun resolveByQuery(query: StreamQuery): PlaybackResolutionResult {
            val cleanId = query.exactId.trim()
            if (cleanId.isEmpty()) {
                return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
            }
            val parsedSeasonEp = if (query.source.isEpisodic) {
                val rawEp = query.episodeNumber ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                if (rawEp <= 0) {
                    return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                }
                if (query.seasonNumber != null) {
                    if (query.seasonNumber <= 0) {
                        return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                    }
                    query.seasonNumber to rawEp
                } else {
                    StreamQuery.parseSeasonAndEpisodeFromId(
                        episodeId = query.episodeId,
                        fallbackEpisode = rawEp,
                    )
                }
            } else {
                null
            }

            val anilistId = query.anilistId ?: if (query.source == MediaSource.ANIME) cleanId.toIntOrNull() else null
            val mapping = when {
                anilistId != null && anilistId > 0 -> AnimeIdMappingRepository.findByAnilistId(anilistId)
                query.source == MediaSource.ANIME && query.effectiveImdbId != null ->
                    AnimeIdMappingRepository.findByImdbId(query.effectiveImdbId)
                else -> null
            }
            val resolvedTitle = query.title.trim().takeIf { it.isNotEmpty() }
                ?: runCatching { titleLookup(cleanId, query.source) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: mapping?.canonicalTitle.orEmpty()

            val enrichedQuery = query.copy(
                exactId = cleanId,
                title = resolvedTitle,
                imdbId = query.imdbId ?: mapping?.imdbId ?: cleanId.takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = query.tmdbId
                    ?: mapping?.tmdbId?.toString()
                    ?: cleanId.removePrefix("tmdb:").takeIf {
                        query.source != MediaSource.ANIME && it.isNotEmpty() && it.all(Char::isDigit)
                    },
                anilistId = anilistId ?: mapping?.anilistId,
                malId = query.malId ?: mapping?.malId?.takeIf { it > 0 },
                kitsuId = query.kitsuId ?: mapping?.kitsuId,
                seasonNumber = parsedSeasonEp?.first,
                episodeNumber = parsedSeasonEp?.second,
            )

            val detailed = resolveStreamsDetailed(enrichedQuery)
            val playback = detailed.candidates.toResolvedPlaybackOrNull(
                exactId = cleanId,
                source = enrichedQuery.source,
                title = enrichedQuery.searchTitle,
                providerId = PROVIDER_ID,
                seasonNumber = parsedSeasonEp?.first,
                episodeNumber = parsedSeasonEp?.second,
            )
            return if (playback != null) {
                PlaybackResolutionResult.Success(playback)
            } else {
                PlaybackResolutionResult.Failure(detailed.failureReason ?: PlaybackErrorReason.NO_PLAYABLE_STREAM)
            }
        }

        override suspend fun resolveMovieByExactId(
            exactId: String,
            source: MediaSource,
        ): PlaybackResolutionResult = resolveByQuery(
            StreamQuery(
                exactId = exactId,
                source = source,
                imdbId = exactId.trim().takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = exactId.trim().removePrefix("tmdb:").takeIf {
                    source != MediaSource.ANIME && it.isNotEmpty() && it.all(Char::isDigit)
                },
                anilistId = if (source == MediaSource.ANIME) exactId.trim().toIntOrNull() else null,
                preferredAudioLanguage = AudioLanguagePreference.AUTO,
            ),
        )

        override suspend fun resolveEpisodeByExactId(
            exactId: String,
            source: MediaSource,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult = resolveByQuery(
            StreamQuery(
                exactId = exactId,
                source = source,
                imdbId = exactId.trim().takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = exactId.trim().removePrefix("tmdb:").takeIf {
                    source != MediaSource.ANIME && it.isNotEmpty() && it.all(Char::isDigit)
                },
                anilistId = if (source == MediaSource.ANIME) exactId.trim().toIntOrNull() else null,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                preferredAudioLanguage = AudioLanguagePreference.AUTO,
            ),
        )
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
        const val MAX_PLUGINS_PER_QUERY: Int = 6
        const val DEFAULT_PLUGIN_TIMEOUT_MS: Long = 18_000L
        const val DEFAULT_OVERALL_TIMEOUT_MS: Long = 18_000L
        const val DEFAULT_BATCH_SIZE: Int = 6
        private const val PROGRESSIVE_GRACE_MS: Long = 350L

        internal fun parseSeasonAndEpisodeFromId(episodeId: String, fallbackEpisode: Int): Pair<Int, Int> =
            StreamQuery.parseSeasonAndEpisodeFromId(episodeId, fallbackEpisode)
    }
}
