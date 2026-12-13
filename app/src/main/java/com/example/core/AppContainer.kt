package com.example.core

import android.content.Context
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.anime.data.remote.provider.AnivexaStreamProvider
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.remote.provider.MiruroStreamProvider
import com.example.anime.data.repository.AnimeRepository
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.OmniDownloadEngine
import com.example.data.local.OmniDatabase
import com.example.data.remote.NetworkModule
import com.example.data.remote.enrichment.EnrichmentProxyClient
import com.example.data.remote.provider.DebridUnrestrictor
import com.example.data.remote.provider.HttpMediaStreamProvider
import com.example.data.remote.provider.HttpStreamProbeVerifier
import com.example.data.remote.provider.MediaStreamCoordinator
import com.example.data.remote.provider.MirrorHealthScorer
import com.example.data.remote.provider.MovieBoxStreamProvider
import com.example.data.remote.provider.ProviderCircuitBreaker
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StremioAddonProvider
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
        ).also { remoteConfigRef = it }

    val backendWarmupManager: BackendWarmupManager = BackendWarmupManager(
        httpClient = networkModule.mediaHttpClient,
        baseUrlsProvider = {
            buildList {
                remoteProviderConfigRepository.getPrimaryAnivexaBaseUrl()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { add(it) }
                remoteProviderConfigRepository.getFallbackMiruroBaseUrl()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { add(it) }
                com.example.BuildConfig.ANIVEXA_DEFAULT_URL
                    .takeIf { it.isNotBlank() }
                    ?.let { add(it) }
            }.distinct()
        },
    ).also { warmup ->
        warmup.triggerLaunchPreWarm(appScope)
    }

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
    )

    val debridUnrestrictor: DebridUnrestrictor = DebridUnrestrictor(
        httpClient = networkModule.mediaHttpClient,
        moshi = networkModule.moshi,
        tokenProvider = { service -> settingsStore.getDebridToken(service) },
    )

    suspend fun getStremioAddonProviders(): List<StremioAddonProvider> =
        remoteProviderConfigRepository.getStremioAddonEndpoints().map { ep ->
            StremioAddonProvider(
                httpClient = networkModule.mediaHttpClient,
                moshi = networkModule.moshi,
                manifestUrlProvider = { ep.baseUrl },
                providerId = ep.id,
                debridUnrestrictor = debridUnrestrictor,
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

    val streamOrchestrator: StreamOrchestrator = StreamOrchestrator(
        providersSupplier = {
            val endpoints = remoteProviderConfigRepository.getMovieTvProviderEndpoints()
            endpoints.map { ep ->
                when {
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
                }
            }
        },
        streamCacheDao = database.mediaStreamCacheDao(),
        moshi = networkModule.moshi,
        circuitBreaker = providerCircuitBreaker,
        mirrorHealthScorer = mirrorHealthScorer,
        streamVerifier = streamProbeVerifier,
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
        providers = listOf(
            AnivexaStreamProvider(
                httpClient = networkModule.anivexaHttpClient,
                moshi = networkModule.moshi,
                baseUrlProvider = { remoteProviderConfigRepository.getPrimaryAnivexaBaseUrl() },
                providerId = AnivexaStreamProvider.PROVIDER_ID,
                preferredUpstreamIndex = 0,
                serverHint = "hd-1",
            ),
            AnivexaStreamProvider(
                httpClient = networkModule.anivexaHttpClient,
                moshi = networkModule.moshi,
                baseUrlProvider = { remoteProviderConfigRepository.getPrimaryAnivexaBaseUrl() },
                providerId = "${AnivexaStreamProvider.PROVIDER_ID}_mirror_2",
                preferredUpstreamIndex = 1,
                serverHint = "hd-2",
            ),
            AnivexaStreamProvider(
                httpClient = networkModule.anivexaHttpClient,
                moshi = networkModule.moshi,
                baseUrlProvider = { remoteProviderConfigRepository.getPrimaryAnivexaBaseUrl() },
                providerId = "${AnivexaStreamProvider.PROVIDER_ID}_mirror_3",
                preferredUpstreamIndex = 2,
                serverHint = "megacloud",
            ),
            MiruroStreamProvider(
                httpClient = networkModule.mediaHttpClient,
                moshi = networkModule.moshi,
                baseUrlProvider = { remoteProviderConfigRepository.getFallbackMiruroBaseUrl() },
            ),
        ),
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
    )

    val offlineDownloadRepository: OfflineDownloadRepository = OfflineDownloadRepository(
        offlineDownloadDao = database.offlineDownloadDao(),
        downloadEngine = omniDownloadEngine,
        moshi = networkModule.moshi,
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

    val settingsBackupManager: SettingsBackupManager = SettingsBackupManager(
        context = appContext,
        settingsStore = settingsStore,
        libraryRepository = libraryRepository,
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
        remoteProviderConfigRepository.clearCachedRemoteConfig()
        imageLoader.memoryCache?.clear()
        imageLoader.diskCache?.clear()
    }
}
