package com.example.core

import android.content.Context
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.repository.AnimeRepository
import com.example.data.download.DownloadTrackInspector
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.OmniDownloadEngine
import com.example.data.local.OmniDatabase
import com.example.data.remote.NetworkModule
import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.data.remote.enrichment.EnrichmentProxyClient
import com.example.data.remote.provider.DebridUnrestrictor
import com.example.data.remote.provider.DirectEmbedMovieSeriesExtractor
import com.example.data.remote.provider.HindiAnimeSiteExtractor
import com.example.data.remote.provider.HindiMovieSiteExtractor
import com.example.data.remote.provider.HttpMediaStreamProvider
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamCoordinator
import com.example.data.remote.provider.MirrorHealthScorer
import com.example.data.remote.provider.MovieBoxStreamProvider
import com.example.data.remote.provider.OnDeviceAnimeMirrorProvider
import com.example.data.remote.provider.ProviderCircuitBreaker
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.ProviderManager
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StremioAddonEngine
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.remote.provider.StremioAnimeStreamProviderAdapter
import com.example.data.remote.provider.jsplugin.JsPluginEngine
import com.example.data.remote.provider.jsplugin.JsPluginRepository
import com.example.data.remote.subtitles.OnlineSubtitleSearchRepository
import com.example.data.remote.subtitles.OpenSubtitlesV3Client
import com.example.data.remote.subtitles.SkipSegmentsRepository
import com.example.data.local.LocalVideoScanner
import com.example.data.repository.AiringScheduleRepository
import com.example.data.repository.CatalogRepository
import com.example.data.repository.CinemetaRepository
import com.example.data.repository.DeepMetadataHydrator
import com.example.data.repository.ImdbSuggestionRepository
import com.example.data.repository.LibraryRepository
import com.example.data.repository.MediaRatingsRepository
import com.example.data.repository.ProgressiveSearchEngine
import com.example.data.repository.RecommendationRepository
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.clips.ClipsRepository
import com.example.ui.livetv.RadioBrowserRepository
import com.example.ui.player.PipActionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val settingsStore: SecureSettingsStore = SecureSettingsStore(appContext)
    val database: OmniDatabase = OmniDatabase.build(appContext)
    val providerCircuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker()
    val mirrorHealthScorer: MirrorHealthScorer = MirrorHealthScorer(
        mirrorHealthDao = database.mirrorHealthDao(),
    )

    private var remoteConfigRef: RemoteProviderConfigRepository? = null

    val networkModule: NetworkModule = NetworkModule(
        settingsStore = settingsStore,
        tmdbProxyBaseUrlProvider = {
            remoteConfigRef?.getTmdbProxyBaseUrl()?.takeIf { it.isNotBlank() }
                ?: settingsStore.getTmdbProxyBaseUrlOverride()
                ?: com.example.BuildConfig.TMDB_PROXY_DEFAULT_URL.takeIf { it.isNotBlank() }
        },
    )

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        appScope.launch {
            runCatching {
                settingsStore.dohProvider.collect { option ->
                    networkModule.dnsResolver.setProvider(option)
                }
            }
        }
    }

    val remoteProviderConfigRepository: RemoteProviderConfigRepository =
        RemoteProviderConfigRepository(
            context = appContext,
            httpClient = networkModule.mediaHttpClient,
            moshi = networkModule.moshi,
            developerAnivexaOverride = { settingsStore.getAnivexaBaseUrlOverride() },
            developerMiruroOverride = { settingsStore.getMiruroBaseUrlOverride() },
            developerTmdbProxyOverride = { settingsStore.getTmdbProxyBaseUrlOverride() },
            developerMoviesAndTvOverride = { settingsStore.getMoviesAndTvPrimaryUrlOverride() },
            developerEnrichmentProxyOverride = { settingsStore.getEnrichmentProxyBaseUrlOverride() },
            developerStremioAddonsProvider = { settingsStore.getStremioAddonManifestUrls() },
            developerPluginReposProvider = { settingsStore.getCustomJsPluginRepoUrls() },
            developerProvidersConfigUrlOverride = { settingsStore.getProvidersConfigUrlOverride() },
        ).also { repo ->
            remoteConfigRef = repo
            appScope.launch {
                runCatching { repo.refreshIfStale(forceRefresh = false) }
            }
        }

    val jsPluginRepository: JsPluginRepository = JsPluginRepository(
        context = appContext,
        httpClient = networkModule.mediaHttpClient,
        remoteProviderConfigRepository = remoteProviderConfigRepository,
        disabledPluginIdsProvider = { settingsStore.getDisabledJsPluginIds() },
        userAddedRepoUrlsProvider = { settingsStore.getCustomJsPluginRepoUrls() },
    ).also { pluginRepo ->
        appScope.launch {
            runCatching { pluginRepo.loadCatalog(forceRefresh = false) }
        }
    }

    val jsPluginEngine: JsPluginEngine = JsPluginEngine(
        repository = jsPluginRepository,
        httpClient = networkModule.mediaHttpClient,
        tmdbIdLookup = { exactId, source -> lookupTmdbIdForPlugin(exactId, source) },
    )

    val providerHealthDiagnosticsService: ProviderHealthDiagnosticsService =
        ProviderHealthDiagnosticsService(
            remoteProviderConfigRepository = remoteProviderConfigRepository,
            baseHttpClient = networkModule.mediaHttpClient,
            activeDohPresetProvider = { settingsStore.dohProvider.first().name.lowercase() },
            mirrorHealthScorer = mirrorHealthScorer,
            jsPluginEngine = jsPluginEngine,
        )

    val openSubtitlesV3Client: OpenSubtitlesV3Client = OpenSubtitlesV3Client(
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
    )

    val onlineSubtitleSearchRepository: OnlineSubtitleSearchRepository = OnlineSubtitleSearchRepository(
        httpClient = networkModule.mediaHttpClient,
        openSubtitlesV3Client = openSubtitlesV3Client,
        archiveApi = networkModule.archiveApi,
        openSubtitlesApiKeyProvider = { settingsStore.getOpenSubtitlesApiKey() },
        moshi = networkModule.moshi,
    )

    val skipSegmentsRepository: SkipSegmentsRepository = SkipSegmentsRepository(
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
        responseCacheDao = database.networkResponseCacheDao(),
        animeIdMapUrlProvider = { remoteProviderConfigRepository.getResolvedConfig().metadata.animeIdMapUrl },
    )

    val debridUnrestrictor: DebridUnrestrictor = DebridUnrestrictor(
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
        tokenProvider = { service -> settingsStore.getDebridToken(service) },
    )

    suspend fun getStremioAddonProviders(): List<StremioAddonProvider> =
        remoteProviderConfigRepository.getStreamCapableStremioAddonEndpoints().map { ep ->
            StremioAddonProvider(
                httpClient = networkModule.mediaHttpClient,
                moshi = networkModule.moshi,
                manifestUrlProvider = { ep.baseUrl },
                providerId = ep.id,
                debridUnrestrictor = debridUnrestrictor,
                animeIdMapUrlProvider = { remoteProviderConfigRepository.getResolvedConfig().metadata.animeIdMapUrl },
            )
        }

    val mediaStreamCoordinator: MediaStreamCoordinator = MediaStreamCoordinator(
        primaryProvider = HttpMediaStreamProvider(
            httpClient = networkModule.mediaHttpClient,
            moshi = networkModule.moshi,
            baseUrlProvider = { remoteProviderConfigRepository.getMoviesAndTvPrimaryBaseUrl() },
        ),
        streamCacheDao = database.mediaStreamCacheDao(),
        moshi = networkModule.moshi,
    )

    val streamProbeVerifier: HttpStreamProbeVerifier = HttpStreamProbeVerifier(
        baseHttpClient = networkModule.mediaHttpClient,
    )

    val stremioAddonEngine: StremioAddonEngine = StremioAddonEngine(
        addonsSupplier = { getStremioAddonProviders() },
    )

    val providerManager: ProviderManager = ProviderManager(
        providersSupplier = {
            buildList {
                add(jsPluginEngine)
                add(stremioAddonEngine)
                remoteProviderConfigRepository.getDirectEmbedMovieDomainEndpoints().forEach { ep ->
                    add(
                        DirectEmbedMovieSeriesExtractor(
                            endpoint = ep,
                            httpClient = networkModule.mediaHttpClient,
                        ),
                    )
                }
                remoteProviderConfigRepository.getHindiMovieDomainEndpoints().forEach { ep ->
                    add(
                        HindiMovieSiteExtractor(
                            endpoint = ep,
                            httpClient = networkModule.mediaHttpClient,
                            titleLookup = { id, src -> lookupTitleForExtractor(id, src) },
                        ),
                    )
                }
                remoteProviderConfigRepository.getHindiAnimeDomainEndpoints().forEach { ep ->
                    add(
                        HindiAnimeSiteExtractor(
                            endpoint = ep,
                            httpClient = networkModule.mediaHttpClient,
                            titleByAnilistIdProvider = { id -> lookupAnimeTitleForExtractor(id) },
                        ),
                    )
                }
                remoteProviderConfigRepository.getAnimeMirrorDomainEndpoints().forEach { ep ->
                    add(
                        OnDeviceAnimeMirrorProvider(
                            endpoint = ep,
                            httpClient = networkModule.mediaHttpClient,
                            moshi = networkModule.moshi,
                            titleByAnilistIdProvider = { id -> lookupAnimeTitleForExtractor(id) },
                        ),
                    )
                }
            }
        },
    )

    private suspend fun lookupTitleForExtractor(exactId: String, source: com.example.domain.model.MediaSource): String? {
        database.catalogCacheDao().findByMediaKey("${source.name}:$exactId")?.title?.takeIf { it.isNotBlank() }?.let { return it }
        if (exactId.startsWith("tt", ignoreCase = true)) {
            val details = runCatching {
                cinemetaRepository.getDetails(
                    imdbId = exactId,
                    isSeries = source.isSeries,
                )
            }.getOrNull()
            details?.item?.title?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private suspend fun lookupAnimeTitleForExtractor(anilistId: Int): String? {
        database.animeMetadataCacheDao().getDetail(anilistId)?.title?.takeIf { it.isNotBlank() }?.let { return it }
        return AnimeIdMappingRepository.findByAnilistId(anilistId)?.canonicalTitle
    }

    private suspend fun lookupTmdbIdForPlugin(
        exactId: String,
        source: com.example.domain.model.MediaSource,
    ): String? {
        val clean = exactId.trim().removePrefix("tmdb:")
        if (source != com.example.domain.model.MediaSource.ANIME && clean.isNotEmpty() && clean.all(Char::isDigit)) {
            return clean
        }
        if (clean.startsWith("tt", ignoreCase = true)) {
            AnimeIdMappingRepository.findByImdbId(clean)?.tmdbId?.toString()?.let { return it }
            cinemetaRepository.resolveTmdbIdForImdb(
                imdbId = clean,
                isSeries = source.isSeries || source == com.example.domain.model.MediaSource.ANIME,
            )?.let { return it }
        }
        clean.toIntOrNull()?.let { numeric ->
            AnimeIdMappingRepository.findByAnilistId(numeric)?.tmdbId?.toString()?.let { return it }
        }
        return null
    }

    val streamOrchestrator: StreamOrchestrator = StreamOrchestrator(
        providersSupplier = {
            val endpoints = remoteProviderConfigRepository.getMovieTvProviderEndpoints()
            buildList {
                add(
                    jsPluginEngine.asMediaStreamProvider(
                        titleLookup = { id, src -> lookupTitleForExtractor(id, src) },
                    ),
                )
                endpoints.forEach { ep ->
                    add(
                        when {
                            ep.type.equals("direct_embed", ignoreCase = true) -> {
                                DirectEmbedMovieSeriesExtractor(
                                    endpoint = ep,
                                    httpClient = networkModule.mediaHttpClient,
                                )
                            }
                            ep.type.equals("hindi_movie", ignoreCase = true) -> {
                                HindiMovieSiteExtractor(
                                    endpoint = ep,
                                    httpClient = networkModule.mediaHttpClient,
                                    titleLookup = { id, src -> lookupTitleForExtractor(id, src) },
                                )
                            }
                            ep.type.equals("moviebox", ignoreCase = true) -> {
                                MovieBoxStreamProvider(
                                    httpClient = networkModule.mediaHttpClient,
                                    moshi = networkModule.moshi,
                                    baseUrlProvider = { ep.baseUrl },
                                    providerId = ep.id,
                                )
                            }
                            ep.type.equals("stremio", ignoreCase = true) -> {
                                StremioAddonProvider(
                                    httpClient = networkModule.mediaHttpClient,
                                    moshi = networkModule.moshi,
                                    manifestUrlProvider = { ep.baseUrl },
                                    providerId = ep.id,
                                    debridUnrestrictor = debridUnrestrictor,
                                    animeIdMapUrlProvider = { remoteProviderConfigRepository.getResolvedConfig().metadata.animeIdMapUrl },
                                )
                            }
                            else -> {
                                HttpMediaStreamProvider(
                                    httpClient = networkModule.mediaHttpClient,
                                    moshi = networkModule.moshi,
                                    baseUrlProvider = { ep.baseUrl },
                                    providerId = ep.id,
                                )
                            }
                        },
                    )
                }
            }
        },
        streamCacheDao = database.mediaStreamCacheDao(),
        moshi = networkModule.moshi,
        circuitBreaker = providerCircuitBreaker,
        mirrorHealthScorer = mirrorHealthScorer,
        streamVerifier = streamProbeVerifier,
        maxVideoHeightCapProvider = {
            val enabled = settingsStore.getMobileDataSaverEnabled()
            val capHeight = settingsStore.getMobileDataSaverMaxQuality()
            val isMetered = MobileDataSaverPolicy.inspectCurrentNetwork(appContext).isMeteredOrCellular
            MobileDataSaverPolicy.resolveMaxVideoHeight(
                dataSaverEnabled = enabled,
                configuredCapHeight = capHeight,
                isMeteredOrCellular = isMetered,
            )
        },
    )

    val playbackResolver: PlaybackResolver = PlaybackResolver(
        archiveApi = networkModule.archiveApi,
        iptvApi = networkModule.iptvApi,
        mediaStreamCoordinator = mediaStreamCoordinator,
        streamOrchestrator = streamOrchestrator,
    )

    val cinemetaRepository: CinemetaRepository = CinemetaRepository(
        primaryApi = networkModule.cinemetaApi,
        liveApi = networkModule.cinemetaLiveApi,
    )

    val imdbSuggestionRepository: ImdbSuggestionRepository = ImdbSuggestionRepository(
        api = networkModule.imdbSuggestionApi,
    )

    val aniListService: AniListService = AniListService(
        api = networkModule.aniListApi,
    )

    val enrichmentProxyClient: EnrichmentProxyClient = EnrichmentProxyClient(
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
        baseUrlProvider = { remoteProviderConfigRepository.getEnrichmentProxyBaseUrl() },
    )

    val mediaRatingsRepository: MediaRatingsRepository = MediaRatingsRepository(
        enrichmentProxyClient = enrichmentProxyClient,
        ratingsCacheDao = database.mediaRatingsCacheDao(),
        watchAvailabilityCacheDao = database.watchAvailabilityCacheDao(),
        imdbChartCacheDao = database.imdbChartCacheDao(),
        moshi = networkModule.moshi,
    )

    val airingScheduleRepository: AiringScheduleRepository = AiringScheduleRepository(
        aniListService = aniListService,
        enrichmentProxyClient = enrichmentProxyClient,
        tvMazeApi = networkModule.tvMazeApi,
        airingScheduleCacheDao = database.airingScheduleCacheDao(),
        moshi = networkModule.moshi,
    )

    val deepMetadataHydrator: DeepMetadataHydrator = DeepMetadataHydrator(
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
        cinemetaRepository = cinemetaRepository,
        tvMazeApi = networkModule.tvMazeApi,
        tmdbApi = networkModule.tmdbApi,
        isTmdbConfigured = {
            !settingsStore.getTmdbApiKey().isNullOrBlank() ||
                remoteProviderConfigRepository.getTmdbProxyBaseUrl().isNotBlank()
        },
    )

    val progressiveSearchEngine: ProgressiveSearchEngine = ProgressiveSearchEngine.createDefault(
        imdbSuggestionRepository = imdbSuggestionRepository,
        cinemetaRepository = cinemetaRepository,
        tvMazeApi = networkModule.tvMazeApi,
        aniListService = aniListService,
        archiveApi = networkModule.archiveApi,
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
    )

    val catalogRepository: CatalogRepository = CatalogRepository(
        tmdbApi = networkModule.tmdbApi,
        archiveApi = networkModule.archiveApi,
        iptvApi = networkModule.iptvApi,
        catalogCacheDao = database.catalogCacheDao(),
        playbackResolver = playbackResolver,
        tvMazeApi = networkModule.tvMazeApi,
        watchRegionProvider = { settingsStore.getWatchRegion() },
        mediaRatingsRepository = mediaRatingsRepository,
        airingScheduleRepository = airingScheduleRepository,
        cinemetaRepository = cinemetaRepository,
        imdbSuggestionRepository = imdbSuggestionRepository,
        deepMetadataHydrator = deepMetadataHydrator,
        networkResponseCacheDao = database.networkResponseCacheDao(),
        moshi = networkModule.moshi,
        isTmdbConfigured = {
            !settingsStore.getTmdbApiKey().isNullOrBlank() ||
                remoteProviderConfigRepository.getTmdbProxyBaseUrl().isNotBlank()
        },
    )

    val libraryRepository: LibraryRepository = LibraryRepository(
        watchlistDao = database.watchlistDao(),
        playbackHistoryDao = database.playbackHistoryDao(),
        mediaCollectionDao = database.mediaCollectionDao(),
        episodeProgressDao = database.episodeProgressDao(),
    )

    val animeStreamCoordinator: FallbackAnimeStreamCoordinator = FallbackAnimeStreamCoordinator(
        providersSupplier = {
            buildList {
                // 0. On-device Nuvio-compatible JS scraper plugins (AnimeSalt, AnimeWorld, ToonStream, etc.)
                add(
                    jsPluginEngine.asAnimeStreamProvider(
                        titleByAnilistIdProvider = { id -> lookupAnimeTitleForExtractor(id) },
                    ),
                )
                // 1. On-device Hindi-Dubbed anime extractors (WatchAnimeWorld, AnimeSalt, etc.)
                remoteProviderConfigRepository.getHindiAnimeDomainEndpoints().forEach { ep ->
                    add(
                        HindiAnimeSiteExtractor(
                            endpoint = ep,
                            httpClient = networkModule.mediaHttpClient,
                            titleByAnilistIdProvider = { id -> lookupAnimeTitleForExtractor(id) },
                        ),
                    )
                }
                // 2. On-device Sub / Eng Dub anime extractors (AllAnime GraphQL, HiAnime/Consumet mirrors)
                remoteProviderConfigRepository.getAnimeMirrorDomainEndpoints().forEach { ep ->
                    add(
                        OnDeviceAnimeMirrorProvider(
                            endpoint = ep,
                            httpClient = networkModule.mediaHttpClient,
                            moshi = networkModule.moshi,
                            titleByAnilistIdProvider = { id -> lookupAnimeTitleForExtractor(id) },
                        ),
                    )
                }
                // 3. Active Stremio stream addons (WebStreamr MBG, DesiFlix, user addons)
                //    querying tt{imdb}:{s}:{e}, kitsu:{kitsuId}:{e}, and mal:{malId}:{e} per manifest idPrefixes
                getStremioAddonProviders().forEach { addon ->
                    add(
                        StremioAnimeStreamProviderAdapter(
                            stremioProvider = addon,
                            titleByAnilistIdProvider = { id -> lookupAnimeTitleForExtractor(id) },
                        ),
                    )
                }
            }
        },
        streamCacheDao = database.animeStreamCacheDao(),
        moshi = networkModule.moshi,
        circuitBreaker = providerCircuitBreaker,
        streamVerifier = streamProbeVerifier,
    )

    val animeRepository: AnimeRepository = AnimeRepository(
        aniListService = aniListService,
        streamCoordinator = animeStreamCoordinator,
        metadataCacheDao = database.animeMetadataCacheDao(),
        collectionDao = database.animeCollectionDao(),
        deepMetadataHydrator = deepMetadataHydrator,
        playbackHistoryDao = database.playbackHistoryDao(),
        episodeProgressDao = database.episodeProgressDao(),
    )

    val omniDownloadEngine: OmniDownloadEngine = OmniDownloadEngine(
        context = appContext,
        offlineDownloadDao = database.offlineDownloadDao(),
        moshi = networkModule.moshi,
        httpClient = networkModule.mediaHttpClient,
        hostHeaderRulesProvider = { host -> remoteProviderConfigRepository.resolveHeaderRulesForHost(host) },
    ).also { engine ->
        appScope.launch {
            runCatching {
                settingsStore.wifiOnlyDownloads.collect { wifiOnly ->
                    engine.setWifiOnlyDownloads(wifiOnly)
                }
            }
        }
    }

    val downloadTrackInspector: DownloadTrackInspector = DownloadTrackInspector(
        context = appContext,
        httpClient = networkModule.mediaHttpClient,
        hostHeaderRulesProvider = { host -> remoteProviderConfigRepository.resolveHeaderRulesForHost(host) },
    )

    val offlineDownloadRepository: OfflineDownloadRepository = OfflineDownloadRepository(
        offlineDownloadDao = database.offlineDownloadDao(),
        downloadEngine = omniDownloadEngine,
        moshi = networkModule.moshi,
        trackInspector = downloadTrackInspector,
    )

    val recommendationRepository: RecommendationRepository = RecommendationRepository(
        telemetryDao = database.telemetryEventDao(),
        libraryRepository = libraryRepository,
        contentReactionDao = database.contentReactionDao(),
        isFamilyModeProvider = { settingsStore.parentalLockEnabled.first() },
        preferredLanguageProvider = { settingsStore.getMoviesSeriesAudioLanguage() },
    )

    val clipsRepository: ClipsRepository = ClipsRepository(
        httpClient = networkModule.mediaHttpClient,
    )

    val radioBrowserRepository: RadioBrowserRepository = RadioBrowserRepository(
        httpClient = networkModule.mediaHttpClient,
    )

    val localVideoScanner: LocalVideoScanner = LocalVideoScanner(
        context = appContext,
        cinemetaRepository = cinemetaRepository,
    )

    val traktDeviceAuthClient: TraktDeviceAuthClient = TraktDeviceAuthClient(
        httpClient = networkModule.mediaHttpClient,
    )

    val pipActionController: PipActionController = PipActionController()

    val appUpdateRepository: AppUpdateRepository = AppUpdateRepository(
        context = appContext,
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
        settingsStore = settingsStore,
    ).also { updater ->
        appScope.launch {
            runCatching { updater.checkForUpdate(force = false) }
        }
    }

    val settingsBackupManager: SettingsBackupManager = SettingsBackupManager(
        context = appContext,
        settingsStore = settingsStore,
        libraryRepository = libraryRepository,
        playbackHistoryDao = database.playbackHistoryDao(),
        episodeProgressDao = database.episodeProgressDao(),
        contentReactionDao = database.contentReactionDao(),
    )

    val imageLoader: ImageLoader = ImageLoader.Builder(appContext)
        .okHttpClient(networkModule.mediaHttpClient)
        .memoryCache {
            MemoryCache.Builder(appContext)
                .maxSizePercent(0.20)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(appContext.cacheDir.resolve("coil_image_cache"))
                .maxSizeBytes(64L * 1024L * 1024L)
                .build()
        }
        .crossfade(200)
        .build()

    @OptIn(ExperimentalCoilApi::class)
    suspend fun clearAllCaches() {
        catalogRepository.clearCache()
        mediaRatingsRepository.clearCaches()
        airingScheduleRepository.clearCache()
        mediaStreamCoordinator.clearCache()
        streamOrchestrator.clearCache()
        animeRepository.clearCaches()
        skipSegmentsRepository.clearCache()
        remoteProviderConfigRepository.clearCachedRemoteConfig()
        jsPluginRepository.clearCache()
        imageLoader.memoryCache?.clear()
        imageLoader.diskCache?.clear()
    }
}
