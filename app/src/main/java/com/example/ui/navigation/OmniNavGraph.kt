package com.example.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.R
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.ui.catalog.AnimeCatalogScreen
import com.example.anime.ui.catalog.AnimeCatalogViewModel
import com.example.anime.ui.detail.AnimeDetailScreen
import com.example.anime.ui.detail.AnimeDetailViewModel
import com.example.core.AppContainer
import com.example.data.download.DownloadMediaType
import com.example.data.download.OfflineDownloadItem
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackType
import com.example.ui.details.DetailsScreen
import com.example.ui.details.DetailsViewModel
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeViewModel
import com.example.ui.library.LibraryScreen
import com.example.ui.library.LibraryViewModel
import com.example.ui.player.ActiveWatchSessionController
import com.example.ui.player.PlayerScreen
import com.example.ui.player.PlayerViewModel
import com.example.ui.player.WatchPresentationMode
import com.example.ui.search.SearchScreen
import com.example.ui.search.SearchViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.splash.VectorSplashOverlay
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import com.example.data.local.LocalVideoItem
import com.example.ui.clips.ClipsScreen
import com.example.ui.clips.ClipsViewModel
import com.example.ui.livetv.EpgChannelEntry
import com.example.ui.livetv.LiveTvEpgScreen
import com.example.ui.livetv.LiveTvEpgViewModel
import com.example.ui.theme.HairlineDivider
import com.example.ui.theme.OmniIcons

object OmniRoutes {
    const val HOME = "home"
    const val ANIME = "anime"
    const val SEARCH = "search"
    const val CLIPS = "clips"
    const val LIVE_TV = "live_tv"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val DETAILS = "details/{source}/{exactId}"
    const val PLAYER =
        "player/{source}/{exactId}?title={title}&durationSec={durationSec}&season={season}&episode={episode}&episodeTitle={episodeTitle}"
    const val ANIME_DETAILS = "anime_details/{anilistId}"
    const val ANIME_PLAYER = "anime_player/{anilistId}/{episodeNumber}/{episodeId}?audio={audio}&title={title}"

    fun details(source: MediaSource, exactId: String): String =
        "details/${source.name}/${Uri.encode(exactId)}"

    fun player(item: MediaItem): String {
        val encodedId = Uri.encode(item.exactId)
        val encodedTitle = Uri.encode(item.title)
        val dur = item.durationSeconds ?: -1L
        return "player/${item.source.name}/$encodedId?title=$encodedTitle&durationSec=$dur&season=-1&episode=-1&episodeTitle="
    }

    fun episodePlayer(
        item: MediaItem,
        seasonNumber: Int,
        episodeNumber: Int,
        episodeTitle: String,
    ): String {
        val encodedId = Uri.encode(item.exactId)
        val encodedTitle = Uri.encode(item.title)
        val encodedEpTitle = Uri.encode(episodeTitle)
        val dur = item.durationSeconds ?: -1L
        return "player/${item.source.name}/$encodedId?title=$encodedTitle&durationSec=$dur&season=$seasonNumber&episode=$episodeNumber&episodeTitle=$encodedEpTitle"
    }

    fun animeDetails(anilistId: Int): String = "anime_details/$anilistId"

    fun animePlayer(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        title: String,
    ): String {
        val encodedEp = Uri.encode(episodeId)
        val encodedTitle = Uri.encode(title)
        return "anime_player/$anilistId/$episodeNumber/$encodedEp?audio=${audioTrack.name}&title=$encodedTitle"
    }
}

private enum class TopTab(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
    val tag: String,
) {
    HOME(OmniRoutes.HOME, R.string.nav_home, Icons.Filled.Home, "nav_tab_home"),
    SEARCH(OmniRoutes.SEARCH, R.string.nav_search, Icons.Filled.Search, "nav_tab_search"),
    ANIME(OmniRoutes.ANIME, R.string.nav_anime, OmniIcons.AnimeSpark, "nav_tab_anime"),
    LIBRARY(OmniRoutes.LIBRARY, R.string.nav_library, OmniIcons.Library, "nav_tab_library"),
    SETTINGS(OmniRoutes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings, "nav_tab_settings"),
}

@Composable
fun OmniStreamRoot(
    container: AppContainer,
    isInPipMode: Boolean,
    pendingWatchPartyCode: String? = null,
    onConsumePendingWatchPartyCode: () -> Unit = {},
    onPlayerPlayingStateChanged: (Boolean) -> Unit,
) {
    var showSplash by rememberSaveable { mutableStateOf(true) }

    Box(modifier = Modifier.fillMaxSize()) {
        OmniMainAppShell(
            container = container,
            isInPipMode = isInPipMode,
            pendingWatchPartyCode = pendingWatchPartyCode,
            onConsumePendingWatchPartyCode = onConsumePendingWatchPartyCode,
            onPlayerPlayingStateChanged = onPlayerPlayingStateChanged,
        )
        VectorSplashOverlay(
            visible = showSplash,
            onFinished = { showSplash = false },
        )
    }
}

@Composable
private fun OmniMainAppShell(
    container: AppContainer,
    isInPipMode: Boolean,
    pendingWatchPartyCode: String?,
    onConsumePendingWatchPartyCode: () -> Unit,
    onPlayerPlayingStateChanged: (Boolean) -> Unit,
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val haptics = LocalHapticFeedback.current
    val watchSession = remember { ActiveWatchSessionController() }

    val showBottomBar = currentRoute in setOf(
        OmniRoutes.HOME,
        OmniRoutes.SEARCH,
        OmniRoutes.ANIME,
        OmniRoutes.LIBRARY,
        OmniRoutes.SETTINGS,
    ) && (!watchSession.isActive || watchSession.presentationMode == WatchPresentationMode.MINI_PLAYER)

    fun navigateToTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openDetails(item: MediaItem) {
        if (item.source == MediaSource.ANIME) {
            val anilistId = item.exactId.toIntOrNull()
            if (anilistId != null && anilistId > 0) {
                navController.navigate(OmniRoutes.animeDetails(anilistId))
                return
            }
        }
        navController.navigate(OmniRoutes.details(item.source, item.exactId))
    }

    fun openPlayer(item: MediaItem) {
        watchSession.launch(
            request = PlaybackRequest(
                source = item.source,
                exactId = item.exactId,
                title = item.title,
                expectedDurationSec = item.durationSeconds,
            ),
            initialMode = WatchPresentationMode.PORTRAIT,
        )
    }

    fun openEpisodePlayer(
        item: MediaItem,
        seasonNumber: Int,
        episodeNumber: Int,
        episodeTitle: String,
    ) {
        watchSession.launch(
            request = PlaybackRequest(
                source = item.source,
                exactId = item.exactId,
                title = item.title,
                expectedDurationSec = item.durationSeconds,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                episodeTitle = episodeTitle.ifBlank { null },
            ),
            initialMode = WatchPresentationMode.PORTRAIT,
        )
    }

    fun openAnimePlayer(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        title: String,
    ) {
        watchSession.launch(
            request = PlaybackRequest(
                source = MediaSource.ANIME,
                exactId = anilistId.toString(),
                title = title,
                episodeNumber = episodeNumber,
                animeEpisodeId = episodeId,
                animeAudioTrack = audioTrack,
            ),
            initialMode = WatchPresentationMode.PORTRAIT,
        )
    }

    fun resumeMovieOrOpenDetails(item: MediaItem) {
        if (item.source.isPlayableInApp || item.source.supportsStreamAdapter) {
            openPlayer(item)
        } else {
            openDetails(item)
        }
    }

    fun resumeSeriesOrOpenDetails(entry: MediaCollectionEntry) {
        val item = entry.toMediaItem()
        if (entry.source.isSeries) {
            openEpisodePlayer(
                item = item,
                seasonNumber = entry.lastWatchedSeason.coerceAtLeast(1),
                episodeNumber = entry.lastWatchedEpisode.coerceAtLeast(1),
                episodeTitle = "",
            )
        } else {
            openDetails(item)
        }
    }

    fun resumeAnimeOrOpenDetails(entry: AnimeCollectionEntry) {
        val epId = entry.lastWatchedEpisodeId
        if (!epId.isNullOrBlank()) {
            openAnimePlayer(
                anilistId = entry.anilistId,
                episodeNumber = entry.lastWatchedEpisodeNumber.coerceAtLeast(1),
                episodeId = epId,
                audioTrack = AnimeAudioTrack.SUB,
                title = entry.title,
            )
        } else {
            navController.navigate(OmniRoutes.animeDetails(entry.anilistId))
        }
    }

    fun playOfflineDownload(download: OfflineDownloadItem) {
        val track = if (download.audioLanguage.contains("dub", ignoreCase = true)) {
            AnimeAudioTrack.DUB
        } else {
            AnimeAudioTrack.SUB
        }
        watchSession.launch(
            request = PlaybackRequest(
                source = download.mediaSource,
                exactId = download.mediaId,
                title = download.title,
                seasonNumber = download.season,
                episodeNumber = download.episode,
                animeEpisodeId = download.episodeId,
                animeAudioTrack = track,
                posterUrl = download.posterUrl,
                streamUrl = download.streamUrl,
                headers = download.headers.toRequestProperties(),
                subtitles = download.toExternalSubtitles(),
                type = PlaybackType.OFFLINE_DOWNLOAD,
            ),
            initialMode = WatchPresentationMode.PORTRAIT,
        )
    }

    fun playLocalVideo(video: LocalVideoItem) {
        watchSession.launch(
            request = PlaybackRequest(
                source = MediaSource.ARCHIVE_MOVIE,
                exactId = "local_${video.uriString.hashCode()}",
                title = video.cleanTitle,
                expectedDurationSec = (video.durationMs / 1000L).takeIf { it > 0L },
                directMediaUri = video.uriString,
                streamUrl = video.uriString,
                localSubtitleUri = video.matchedSubtitleUri,
                posterUrl = video.posterUrl,
                type = PlaybackType.LOCAL_FILE,
            ),
            initialMode = WatchPresentationMode.PORTRAIT,
        )
    }

    fun playDirectUrl(url: String, title: String) {
        val safeTitle = title.trim().ifBlank {
            Uri.parse(url).lastPathSegment?.substringBeforeLast('.')?.ifBlank { null } ?: "Direct Stream"
        }
        watchSession.launch(
            request = PlaybackRequest(
                source = MediaSource.ARCHIVE_MOVIE,
                exactId = "direct_${url.hashCode()}",
                title = safeTitle,
                streamUrl = url,
                type = PlaybackType.DIRECT_URL,
            ),
            initialMode = WatchPresentationMode.PORTRAIT,
        )
    }

    fun playLiveEpgChannel(entry: EpgChannelEntry, resolvedUrl: String?) {
        val direct = resolvedUrl ?: entry.directStreamUrl
        if (!direct.isNullOrBlank()) {
            watchSession.launch(
                request = PlaybackRequest(
                    source = MediaSource.IPTV_CHANNEL,
                    exactId = entry.mediaItem?.exactId ?: entry.id,
                    title = entry.name,
                    directMediaUri = direct,
                    streamUrl = direct,
                    posterUrl = entry.logoUrl,
                    type = PlaybackType.LIVE_TV,
                ),
                initialMode = WatchPresentationMode.FULLSCREEN,
            )
        } else if (entry.mediaItem != null) {
            openPlayer(entry.mediaItem)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = if (showBottomBar) WindowInsets.safeDrawing else WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (showBottomBar) {
                    Column {
                        HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets.navigationBars,
                        ) {
                            TopTab.entries.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        if (!selected) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        navigateToTab(tab.route)
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = tab.icon,
                                            contentDescription = stringResource(tab.labelRes),
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes), maxLines = 1) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                        selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                        indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    modifier = Modifier.testTag(tab.tag),
                                )
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            val extraMiniPadding = if (watchSession.isActive && watchSession.presentationMode == WatchPresentationMode.MINI_PLAYER) {
                76.dp
            } else {
                0.dp
            }
            NavHost(
                navController = navController,
                startDestination = OmniRoutes.HOME,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(bottom = extraMiniPadding),
            ) {
                composable(OmniRoutes.HOME) {
                    val vm: HomeViewModel = viewModel(
                        factory = HomeViewModel.Factory(
                            catalogRepository = container.catalogRepository,
                            libraryRepository = container.libraryRepository,
                            animeRepository = container.animeRepository,
                            settingsStore = container.settingsStore,
                            recommendationRepository = container.recommendationRepository,
                        ),
                    )
                    HomeScreen(
                        viewModel = vm,
                        onItemClick = ::openDetails,
                        onResumeMovie = ::resumeMovieOrOpenDetails,
                        onResumeSeries = ::resumeSeriesOrOpenDetails,
                        onResumeAnime = ::resumeAnimeOrOpenDetails,
                        onOpenAnimeDetail = { anilistId ->
                            navController.navigate(OmniRoutes.animeDetails(anilistId))
                        },
                        onOpenSettings = { navController.navigate(OmniRoutes.SETTINGS) },
                    )
                }

                composable(OmniRoutes.ANIME) {
                    val vm: AnimeCatalogViewModel = viewModel(
                        factory = AnimeCatalogViewModel.Factory(
                            animeRepository = container.animeRepository,
                            airingScheduleRepository = container.airingScheduleRepository,
                        ),
                    )
                    AnimeCatalogScreen(
                        viewModel = vm,
                        onOpenAnimeDetail = { anilistId ->
                            navController.navigate(OmniRoutes.animeDetails(anilistId))
                        },
                        onResumeAnimeEpisode = ::resumeAnimeOrOpenDetails,
                    )
                }

                composable(OmniRoutes.SEARCH) {
                    val vm: SearchViewModel = viewModel(
                        factory = SearchViewModel.Factory(
                            catalogRepository = container.catalogRepository,
                            progressiveSearchEngine = container.progressiveSearchEngine,
                            settingsStore = container.settingsStore,
                            recommendationRepository = container.recommendationRepository,
                        ),
                    )
                    SearchScreen(
                        viewModel = vm,
                        onItemClick = ::openDetails,
                        onOpenSettings = { navController.navigate(OmniRoutes.SETTINGS) },
                    )
                }

                composable(OmniRoutes.CLIPS) {
                    val vm: ClipsViewModel = viewModel(
                        factory = ClipsViewModel.Factory(
                            clipsRepository = container.clipsRepository,
                            recommendationRepository = container.recommendationRepository,
                        ),
                    )
                    ClipsScreen(
                        viewModel = vm,
                        onOpenFullTitle = { _ -> navigateToTab(OmniRoutes.SEARCH) },
                    )
                }

                composable(OmniRoutes.LIVE_TV) {
                    val vm: LiveTvEpgViewModel = viewModel(
                        factory = LiveTvEpgViewModel.Factory(
                            catalogRepository = container.catalogRepository,
                            playbackResolver = container.playbackResolver,
                            radioBrowserRepository = container.radioBrowserRepository,
                        ),
                    )
                    LiveTvEpgScreen(
                        viewModel = vm,
                        onOpenFullscreenChannel = ::playLiveEpgChannel,
                    )
                }

                composable(OmniRoutes.LIBRARY) {
                    val vm: LibraryViewModel = viewModel(
                        factory = LibraryViewModel.Factory(
                            libraryRepository = container.libraryRepository,
                            animeRepository = container.animeRepository,
                            airingScheduleRepository = container.airingScheduleRepository,
                            offlineDownloadRepository = container.offlineDownloadRepository,
                            localVideoScanner = container.localVideoScanner,
                        ),
                    )
                    LibraryScreen(
                        viewModel = vm,
                        onOpenDetails = ::openDetails,
                        onResumePlayback = ::resumeMovieOrOpenDetails,
                        onResumeSeries = ::resumeSeriesOrOpenDetails,
                        onOpenAnimeDetail = { anilistId ->
                            navController.navigate(OmniRoutes.animeDetails(anilistId))
                        },
                        onResumeAnime = ::resumeAnimeOrOpenDetails,
                        onPlayDownload = ::playOfflineDownload,
                        onPlayLocalVideo = ::playLocalVideo,
                        onPlayDirectUrl = ::playDirectUrl,
                        onOpenSettings = { navController.navigate(OmniRoutes.SETTINGS) },
                    )
                }

                composable(OmniRoutes.SETTINGS) {
                    val vm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.Factory(container = container),
                    )
                    SettingsScreen(
                        viewModel = vm,
                        onBack = {
                            if (!navController.popBackStack()) {
                                navigateToTab(OmniRoutes.HOME)
                            }
                        },
                    )
                }

                composable(
                    route = OmniRoutes.DETAILS,
                    arguments = listOf(
                        navArgument("source") { type = NavType.StringType },
                        navArgument("exactId") { type = NavType.StringType },
                    ),
                ) { entry ->
                    val sourceName = entry.arguments?.getString("source").orEmpty()
                    val exactId = Uri.decode(entry.arguments?.getString("exactId").orEmpty())
                    val source = MediaSource.fromNameOrNull(sourceName) ?: MediaSource.TMDB_MOVIE

                    val vm: DetailsViewModel = viewModel(
                        factory = DetailsViewModel.Factory(
                            source = source,
                            exactId = exactId,
                            catalogRepository = container.catalogRepository,
                            libraryRepository = container.libraryRepository,
                            playbackResolver = container.playbackResolver,
                            settingsStore = container.settingsStore,
                            offlineDownloadRepository = container.offlineDownloadRepository,
                        ),
                    )
                    DetailsScreen(
                        viewModel = vm,
                        onBack = { navController.popBackStack() },
                        onPlay = ::openPlayer,
                        onPlayEpisode = { item, episode ->
                            openEpisodePlayer(
                                item = item,
                                seasonNumber = episode.seasonNumber,
                                episodeNumber = episode.episodeNumber,
                                episodeTitle = episode.title,
                            )
                        },
                        onOpenSimilar = ::openDetails,
                    )
                }

                // Preserve legacy direct NavHost player routes for compatibility
                composable(
                    route = OmniRoutes.PLAYER,
                    arguments = listOf(
                        navArgument("source") { type = NavType.StringType },
                        navArgument("exactId") { type = NavType.StringType },
                        navArgument("title") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("durationSec") {
                            type = NavType.LongType
                            defaultValue = -1L
                        },
                        navArgument("season") {
                            type = NavType.IntType
                            defaultValue = -1
                        },
                        navArgument("episode") {
                            type = NavType.IntType
                            defaultValue = -1
                        },
                        navArgument("episodeTitle") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                ) { entry ->
                    val sourceName = entry.arguments?.getString("source").orEmpty()
                    val exactId = Uri.decode(entry.arguments?.getString("exactId").orEmpty())
                    val title = Uri.decode(entry.arguments?.getString("title").orEmpty())
                    val durRaw = entry.arguments?.getLong("durationSec") ?: -1L
                    val seasonRaw = entry.arguments?.getInt("season") ?: -1
                    val episodeRaw = entry.arguments?.getInt("episode") ?: -1
                    val episodeTitle = Uri.decode(entry.arguments?.getString("episodeTitle").orEmpty())
                    val source = MediaSource.fromNameOrNull(sourceName) ?: MediaSource.ARCHIVE_MOVIE

                    val vm: PlayerViewModel = viewModel(
                        factory = PlayerViewModel.Factory(
                            appContext = container.appContext,
                            mediaHttpClient = container.networkModule.mediaHttpClient,
                            playbackResolver = container.playbackResolver,
                            catalogRepository = container.catalogRepository,
                            libraryRepository = container.libraryRepository,
                            request = PlaybackRequest(
                                source = source,
                                exactId = exactId,
                                title = title,
                                expectedDurationSec = durRaw.takeIf { it > 0L },
                                seasonNumber = seasonRaw.takeIf { it > 0 },
                                episodeNumber = episodeRaw.takeIf { it > 0 },
                                episodeTitle = episodeTitle.ifBlank { null },
                            ),
                            settingsStore = container.settingsStore,
                            animeRepository = container.animeRepository,
                            offlineDownloadRepository = container.offlineDownloadRepository,
                            offlineCache = container.omniDownloadEngine.downloadCache,
                            openSubtitlesClient = container.openSubtitlesV3Client,
                            stremioAddonProvidersSupplier = { container.getStremioAddonProviders() },
                            skipSegmentsRepository = container.skipSegmentsRepository,
                            onlineSubtitleSearchRepository = container.onlineSubtitleSearchRepository,
                            moshi = container.networkModule.moshi,
                        ),
                    )
                    PlayerScreen(
                        viewModel = vm,
                        isInPipMode = isInPipMode,
                        onPlayerPlayingStateChanged = onPlayerPlayingStateChanged,
                        onBack = { navController.popBackStack() },
                    )
                }

                composable(
                    route = OmniRoutes.ANIME_DETAILS,
                    arguments = listOf(
                        navArgument("anilistId") { type = NavType.IntType },
                    ),
                ) { entry ->
                    val anilistId = entry.arguments?.getInt("anilistId") ?: 0
                    val vm: AnimeDetailViewModel = viewModel(
                        factory = AnimeDetailViewModel.Factory(
                            anilistId = anilistId,
                            animeRepository = container.animeRepository,
                            offlineDownloadRepository = container.offlineDownloadRepository,
                        ),
                    )
                    AnimeDetailScreen(
                        viewModel = vm,
                        onBack = { navController.popBackStack() },
                        onPlayEpisode = { id, episode, audioTrack, title ->
                            openAnimePlayer(
                                anilistId = id,
                                episodeNumber = episode.number,
                                episodeId = episode.episodeId,
                                audioTrack = audioTrack,
                                title = title,
                            )
                        },
                    )
                }

                composable(
                    route = OmniRoutes.ANIME_PLAYER,
                    arguments = listOf(
                        navArgument("anilistId") { type = NavType.IntType },
                        navArgument("episodeNumber") { type = NavType.IntType },
                        navArgument("episodeId") { type = NavType.StringType },
                        navArgument("audio") {
                            type = NavType.StringType
                            defaultValue = AnimeAudioTrack.SUB.name
                        },
                        navArgument("title") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                ) { entry ->
                    val anilistId = entry.arguments?.getInt("anilistId") ?: 0
                    val episodeNumber = entry.arguments?.getInt("episodeNumber") ?: 1
                    val episodeId = Uri.decode(entry.arguments?.getString("episodeId").orEmpty())
                    val audio = AnimeAudioTrack.fromNameOrDefault(entry.arguments?.getString("audio"))
                    val title = Uri.decode(entry.arguments?.getString("title").orEmpty())

                    val vm: PlayerViewModel = viewModel(
                        factory = PlayerViewModel.Factory(
                            appContext = container.appContext,
                            mediaHttpClient = container.networkModule.mediaHttpClient,
                            playbackResolver = container.playbackResolver,
                            catalogRepository = container.catalogRepository,
                            libraryRepository = container.libraryRepository,
                            request = PlaybackRequest(
                                source = MediaSource.ANIME,
                                exactId = anilistId.toString(),
                                title = title,
                                episodeNumber = episodeNumber,
                                animeEpisodeId = episodeId,
                                animeAudioTrack = audio,
                            ),
                            settingsStore = container.settingsStore,
                            animeRepository = container.animeRepository,
                            offlineDownloadRepository = container.offlineDownloadRepository,
                            offlineCache = container.omniDownloadEngine.downloadCache,
                            openSubtitlesClient = container.openSubtitlesV3Client,
                            stremioAddonProvidersSupplier = { container.getStremioAddonProviders() },
                            skipSegmentsRepository = container.skipSegmentsRepository,
                            onlineSubtitleSearchRepository = container.onlineSubtitleSearchRepository,
                            moshi = container.networkModule.moshi,
                        ),
                    )
                    PlayerScreen(
                        viewModel = vm,
                        isInPipMode = isInPipMode,
                        onPlayerPlayingStateChanged = onPlayerPlayingStateChanged,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
        }

        // Persistent Dual-Mode Watch Screen & Floating Mini-Player Overlay
        val activeRequest = watchSession.activeRequest
        if (activeRequest != null) {
            val sessionKey = watchSession.sessionKey
            key(sessionKey) {
                val sessionStoreOwner = remember(sessionKey) {
                    object : ViewModelStoreOwner {
                        override val viewModelStore: ViewModelStore = ViewModelStore()
                    }
                }
                DisposableEffect(sessionStoreOwner) {
                    onDispose {
                        sessionStoreOwner.viewModelStore.clear()
                    }
                }
                CompositionLocalProvider(LocalViewModelStoreOwner provides sessionStoreOwner) {
                    val watchVm: PlayerViewModel = viewModel(
                        key = sessionKey,
                        factory = PlayerViewModel.Factory(
                            appContext = container.appContext,
                            mediaHttpClient = container.networkModule.mediaHttpClient,
                            playbackResolver = container.playbackResolver,
                            catalogRepository = container.catalogRepository,
                            libraryRepository = container.libraryRepository,
                            request = activeRequest,
                            settingsStore = container.settingsStore,
                            animeRepository = container.animeRepository,
                            offlineDownloadRepository = container.offlineDownloadRepository,
                            offlineCache = container.omniDownloadEngine.downloadCache,
                            openSubtitlesClient = container.openSubtitlesV3Client,
                            stremioAddonProvidersSupplier = { container.getStremioAddonProviders() },
                            skipSegmentsRepository = container.skipSegmentsRepository,
                            onlineSubtitleSearchRepository = container.onlineSubtitleSearchRepository,
                            recommendationRepository = container.recommendationRepository,
                            moshi = container.networkModule.moshi,
                        ),
                    )
                    val hostModifier = if (watchSession.presentationMode == WatchPresentationMode.MINI_PLAYER && !isInPipMode) {
                        Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = if (showBottomBar) 80.dp else 8.dp)
                    } else {
                        Modifier.fillMaxSize()
                    }

                    PlayerScreen(
                        viewModel = watchVm,
                        presentationMode = watchSession.presentationMode,
                        isInPipMode = isInPipMode,
                        pendingWatchPartyCode = pendingWatchPartyCode,
                        onConsumePendingWatchPartyCode = onConsumePendingWatchPartyCode,
                        onPlayerPlayingStateChanged = onPlayerPlayingStateChanged,
                        onModeChanged = { nextMode -> watchSession.setMode(nextMode) },
                        onSelectUpNextItem = { nextItem -> openPlayer(nextItem) },
                        onCloseSession = { watchSession.close() },
                        modifier = hostModifier,
                    )
                }
            }
        }
    }
}
