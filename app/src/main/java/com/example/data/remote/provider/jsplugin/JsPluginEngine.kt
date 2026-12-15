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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject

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
    ): String? = withContext(Dispatchers.IO) {
        val domRegistry = JsoupDomRegistry()
        try {
            withTimeoutOrNull(timeoutMs) {
                quickJs(Dispatchers.IO) {
                    asyncFunction("__omniFetch") { args ->
                        val url = args.getOrNull(0)?.toString().orEmpty()
                        val opts = args.getOrNull(1)?.toString()
                        httpBridge.fetch(url, opts)
                    }

                    function("__omniLog") { args ->
                        val level = args.getOrNull(0)?.toString().orEmpty()
                        val msg = args.getOrNull(1)?.toString().orEmpty()
                        when (level) {
                            "E" -> AppLogger.w("JsPlugin[${plugin.id}]", msg)
                            "W" -> AppLogger.w("JsPlugin[${plugin.id}]", msg)
                            else -> AppLogger.d("JsPlugin[${plugin.id}]", msg)
                        }
                        Unit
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
                        Unit
                    }
                    function("__omniReject") { args ->
                        val errMsg = args.getOrNull(0)?.toString()?.take(300) ?: "JS plugin execution failed"
                        resultDeferred.complete(Result.failure(RuntimeException(errMsg)))
                        Unit
                    }

                    // 1. Install sandbox runtime shims
                    evaluate<Any?>(JsPluginBootstrapScript.SOURCE)

                    // 2. Load plugin in CommonJS scope and invoke getStreams(tmdbId, mediaType, season, episode)
                    val safeTmdbArg = JSONObject.quote(tmdbId)
                    val safeTypeArg = JSONObject.quote(mediaType)
                    val seasonArg = season?.toString() ?: "null"
                    val episodeArg = episode?.toString() ?: "null"

                    val runnerScript =
                        "(async function() {\n" +
                            "  try {\n" +
                            "    var module = { exports: {} };\n" +
                            "    var exports = module.exports;\n" +
                            "    (function(module, exports, require) {\n" +
                            scriptSource + "\n" +
                            "      if (typeof getStreams === 'function' && !module.exports.getStreams) {\n" +
                            "        module.exports.getStreams = getStreams;\n" +
                            "      }\n" +
                            "    })(module, exports, globalThis.require);\n" +
                            "    var fn = null;\n" +
                            "    if (module.exports && typeof module.exports.getStreams === 'function') {\n" +
                            "      fn = module.exports.getStreams;\n" +
                            "    } else if (module.exports && module.exports.default && typeof module.exports.default.getStreams === 'function') {\n" +
                            "      fn = module.exports.default.getStreams;\n" +
                            "    } else if (typeof module.exports === 'function') {\n" +
                            "      fn = module.exports;\n" +
                            "    } else if (typeof globalThis.getStreams === 'function') {\n" +
                            "      fn = globalThis.getStreams;\n" +
                            "    }\n" +
                            "    if (!fn) {\n" +
                            "      throw new Error('Plugin does not export getStreams(tmdbId, mediaType, season, episode)');\n" +
                            "    }\n" +
                            "    var result = await fn($safeTmdbArg, $safeTypeArg, $seasonArg, $episodeArg);\n" +
                            "    __omniResolve(JSON.stringify(result || []));\n" +
                            "  } catch (err) {\n" +
                            "    var msg = (err && (err.message || err.stack)) ? String(err.message || err.stack) : String(err);\n" +
                            "    __omniReject(msg);\n" +
                            "  }\n" +
                            "})();"

                    evaluate<Any?>(runnerScript)
                    resultDeferred.await().getOrThrow()
                }
            }
        } finally {
            domRegistry.clear()
        }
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
)

/**
 * On-device Nuvio-compatible JavaScript plugin execution engine implementing [StreamProvider].
 * Runs compatible plugins concurrently in priority batches (prioritizing Hindi/Anime scrapers)
 * with a strict 10-second execution timeout per plugin.
 */
class JsPluginEngine(
    val repository: JsPluginRepository,
    private val scriptExecutor: JsPluginScriptExecutor,
    private val perPluginTimeoutMs: Long = DEFAULT_PLUGIN_TIMEOUT_MS,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val tmdbIdLookup: suspend (exactId: String, source: MediaSource) -> String? = { _, _ -> null },
    private val clock: () -> Long = { System.currentTimeMillis() },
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
        val activePlugins = repository.getActivePlugins(forceRefresh = false)
            .filter { it.supportsMediaSource(query.source) }
            .sortedWith(
                compareBy<NuvioPluginDescriptor> { plugin ->
                    if (query.source == MediaSource.ANIME && plugin.isAnimeFocusedPlugin()) 0 else 1
                }.thenBy { it.priorityRank() }
                    .thenBy { it.name.lowercase() },
            )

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

        val collected = mutableListOf<StreamCandidate>()
        // Execute in prioritized concurrent batches so Hindi/Anime scrapers resolve first
        for (batch in activePlugins.chunked(batchSize.coerceAtLeast(1))) {
            val batchResults = coroutineScope {
                batch.map { plugin ->
                    async(Dispatchers.IO) {
                        executeSinglePlugin(
                            plugin = plugin,
                            tmdbId = resolvedTmdbId,
                            mediaType = nuvioMediaType,
                            season = season,
                            episode = episode,
                        )
                    }
                }.awaitAll()
            }
            batchResults.forEach { res ->
                collected += res.candidates
            }
            // If we already have strong multi-source candidates including preferred audio, stop early to stay snappy
            val preferredMatches = collected.count { cand ->
                query.preferredAudioLanguage == AudioLanguagePreference.HINDI && cand.hasHindiAudio
            }
            if (collected.size >= 8 && (preferredMatches >= 2 || query.preferredAudioLanguage != AudioLanguagePreference.HINDI)) {
                break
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
            val rawOutput = scriptExecutor.executeGetStreams(
                plugin = plugin,
                scriptSource = script,
                tmdbId = tmdbId,
                mediaType = mediaType,
                season = season,
                episode = episode,
                timeoutMs = perPluginTimeoutMs,
            )
            val latency = (clock() - started).coerceAtLeast(1L)
            if (rawOutput == null) {
                return@withContext JsPluginExecutionResult(
                    plugin = plugin,
                    latencyMs = latency,
                    errorMessage = "Timed out after ${perPluginTimeoutMs / 1000}s",
                )
            }
            val candidates = NuvioManifestParser.parseJsStreamOutput(rawOutput, plugin)
            JsPluginExecutionResult(
                plugin = plugin,
                candidates = candidates,
                latencyMs = latency,
                errorMessage = if (candidates.isEmpty()) "0 playable streams returned" else null,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val latency = (clock() - started).coerceAtLeast(1L)
            AppLogger.w("JsPluginEngine", "Plugin ${plugin.id} execution failed: ${e.message}")
            JsPluginExecutionResult(
                plugin = plugin,
                latencyMs = latency,
                errorMessage = e.message?.take(120) ?: "JS execution error",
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
                    if (query.source == MediaSource.ANIME && plugin.isAnimeFocusedPlugin()) 0 else 1
                }.thenBy { it.priorityRank() }
                    .thenBy { it.name.lowercase() },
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
            activePlugins.map { plugin ->
                async(Dispatchers.IO) {
                    val exec = executeSinglePlugin(
                        plugin = plugin,
                        tmdbId = resolvedTmdbId,
                        mediaType = nuvioMediaType,
                        season = season,
                        episode = episode,
                    )
                    var verifiedCount = 0
                    var verifyErr: String? = null
                    if (verifier != null && exec.candidates.isNotEmpty()) {
                        for (cand in exec.candidates.take(3)) {
                            when (val probe = verifier.verify(cand.url, cand.headers)) {
                                is StreamProbeResult.Verified -> verifiedCount++
                                is StreamProbeResult.Rejected -> {
                                    if (verifyErr == null) verifyErr = probe.reason
                                }
                            }
                        }
                    } else {
                        verifiedCount = exec.candidates.size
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
            if (anilistId <= 0) return ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)
            val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
            val count = mapping?.knownEpisodeCount ?: 24
            val episodes = (1..count.coerceIn(1, 200)).map { ep ->
                AnimeEpisode(
                    episodeId = "jsplugin:$anilistId:$ep",
                    number = ep,
                    title = "Episode $ep",
                    hasHindiDub = mapping?.hasHindiDub == true,
                )
            }
            return ProviderResult.Success(episodes)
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
            val query = StreamQuery(
                exactId = mapping?.imdbId ?: anilistId.toString(),
                source = MediaSource.ANIME,
                title = title,
                imdbId = mapping?.imdbId,
                tmdbId = mapping?.tmdbId?.toString(),
                anilistId = anilistId,
                malId = mapping?.malId,
                kitsuId = mapping?.kitsuId,
                seasonNumber = 1,
                episodeNumber = episodeNumber,
                preferredAudioLanguage = preferredLang,
            )
            val candidates = resolveStreams(query)
            if (candidates.isEmpty()) {
                return ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
            }
            val primary = candidates.first()
            val sources = candidates.take(6).map { c ->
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
        const val DEFAULT_PLUGIN_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_BATCH_SIZE: Int = 4
    }
}
