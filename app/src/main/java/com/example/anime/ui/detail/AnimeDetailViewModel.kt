package com.example.anime.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeServiceResult
import com.example.core.SecureSettingsStore
import com.example.data.download.DownloadEnqueueResult
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.OfflineDownloadItem
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.StorageSpaceChecker
import com.example.data.local.entity.ContentReactionType
import com.example.data.repository.RecommendationRepository
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.TvEpisodeProgress
import com.example.domain.model.TvSeasonSummary
import com.example.ui.download.DownloadSheetUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class AnimeDetailUiState(
    val item: AnimeItem? = null,
    val isLoadingDetails: Boolean = true,
    val detailError: AnimeErrorReason? = null,
    val rateLimitNoticeSeconds: Int? = null,
    val isInWatchlist: Boolean = false,
    val episodeProgress: Map<Int, TvEpisodeProgress> = emptyMap(),
    val seasons: List<TvSeasonSummary> = emptyList(),
    val selectedSeasonNumber: Int = 1,
    val isUsingMultiSeasonLayout: Boolean = false,
    val episodes: List<AnimeEpisode> = emptyList(),
    val isLoadingEpisodes: Boolean = false,
    val usingFallbackEpisodes: Boolean = false,
    val selectedAudioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    val selectedReaction: ContentReactionType? = null,
    val downloads: List<OfflineDownloadItem> = emptyList(),
    val downloadSheetState: DownloadSheetUiState = DownloadSheetUiState.Hidden,
    val snackbarMessage: String? = null,
)

/**
 * Anime Detail ViewModel combining AniList metadata (6h Room cache + HTTP 429 fallback),
 * real multi-season & per-episode hydration (TMDB -> Cinemeta -> TVmaze -> Jikan v4 -> Kitsu),
 * automatic per-episode playback progress (`episode_progress` + `playback_history`),
 * explicit My List toggle (`anime_collection`), and timeout-bounded offline downloads.
 */
class AnimeDetailViewModel(
    private val anilistId: Int,
    private val animeRepository: AnimeRepository,
    private val offlineDownloadRepository: OfflineDownloadRepository? = null,
    private val recommendationRepository: RecommendationRepository? = null,
    private val settingsStore: SecureSettingsStore? = null,
) : ViewModel() {

    private val mediaKey: String = MediaItem.buildMediaKey(MediaSource.ANIME, anilistId.toString())
    private val itemFlow = MutableStateFlow<AnimeItem?>(null)
    private val detailLoadingFlow = MutableStateFlow(true)
    private val detailErrorFlow = MutableStateFlow<AnimeErrorReason?>(null)
    private val rateLimitNoticeFlow = MutableStateFlow<Int?>(null)
    private val seasonsFlow = MutableStateFlow<List<TvSeasonSummary>>(emptyList())
    private val selectedSeasonNumberFlow = MutableStateFlow(1)
    private val isUsingMultiSeasonLayoutFlow = MutableStateFlow(false)
    private val episodesFlow = MutableStateFlow<List<AnimeEpisode>>(emptyList())
    private val episodesLoadingFlow = MutableStateFlow(false)
    private val usingFallbackEpisodesFlow = MutableStateFlow(false)
    private val selectedAudioTrackFlow = MutableStateFlow(AnimeAudioTrack.SUB)
    private val downloadSheetFlow = MutableStateFlow<DownloadSheetUiState>(DownloadSheetUiState.Hidden)
    private val snackbarMessageFlow = MutableStateFlow<String?>(null)

    private val episodesBySeasonCache = linkedMapOf<Int, List<AnimeEpisode>>()
    private var hydratedImdbId: String? = null
    private var hydratedTmdbId: Long? = null

    private var episodesJob: Job? = null
    private var seasonLoadJob: Job? = null
    private var downloadResolveJob: Job? = null

    private val metaFlow = combine(
        itemFlow,
        detailLoadingFlow,
        detailErrorFlow,
        rateLimitNoticeFlow,
    ) { item, loading, err, retryAfter ->
        AnimeDetailMeta(item, loading, err, retryAfter)
    }

    private val seasonMetaFlow = combine(
        seasonsFlow,
        selectedSeasonNumberFlow,
        isUsingMultiSeasonLayoutFlow,
    ) { seasons, selectedSeason, isMultiSeason ->
        AnimeSeasonMeta(seasons, selectedSeason, isMultiSeason)
    }

    private val episodesStateFlow = combine(
        episodesFlow,
        episodesLoadingFlow,
        usingFallbackEpisodesFlow,
        selectedAudioTrackFlow,
        seasonMetaFlow,
    ) { episodes, isLoading, usingFallback, audioTrack, seasonMeta ->
        AnimeEpisodesMeta(
            episodes = episodes,
            isLoading = isLoading,
            usingFallback = usingFallback,
            audioTrack = audioTrack,
            seasons = seasonMeta.seasons,
            selectedSeasonNumber = seasonMeta.selectedSeasonNumber,
            isUsingMultiSeasonLayout = seasonMeta.isUsingMultiSeasonLayout,
        )
    }

    private val userProgressAndListFlow = combine(
        animeRepository.observeIsInWatchlist(anilistId),
        animeRepository.observeEpisodeProgress(anilistId),
        recommendationRepository?.observeReaction(mediaKey) ?: flowOf(null),
    ) { inWatchlist, epProgress, reaction ->
        AnimeUserMeta(inWatchlist, epProgress, reaction)
    }

    private val downloadAndMessageFlow = combine(
        offlineDownloadRepository?.observeDownloadsForMedia(anilistId.toString()) ?: flowOf(emptyList()),
        downloadSheetFlow,
        snackbarMessageFlow,
    ) { downloads, sheet, snackbar ->
        AnimeDownloadMeta(downloads, sheet, snackbar)
    }

    val uiState: StateFlow<AnimeDetailUiState> = combine(
        metaFlow,
        userProgressAndListFlow,
        episodesStateFlow,
        downloadAndMessageFlow,
    ) { meta, userMeta, epMeta, dlMeta ->
        AnimeDetailUiState(
            item = meta.item,
            isLoadingDetails = meta.loading && meta.item == null,
            detailError = meta.err,
            rateLimitNoticeSeconds = meta.rateLimitSeconds,
            isInWatchlist = userMeta.inWatchlist,
            episodeProgress = userMeta.episodeProgress,
            seasons = epMeta.seasons,
            selectedSeasonNumber = epMeta.selectedSeasonNumber,
            isUsingMultiSeasonLayout = epMeta.isUsingMultiSeasonLayout,
            episodes = epMeta.episodes,
            isLoadingEpisodes = epMeta.isLoading,
            usingFallbackEpisodes = epMeta.usingFallback,
            selectedAudioTrack = epMeta.audioTrack,
            selectedReaction = userMeta.reaction,
            downloads = dlMeta.downloads,
            downloadSheetState = dlMeta.sheetState,
            snackbarMessage = dlMeta.snackbar,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AnimeDetailUiState(),
    )

    init {
        if (settingsStore != null) {
            viewModelScope.launch {
                selectedAudioTrackFlow.value = settingsStore.getAnimeAudioMode()
            }
        }
        loadDetails()
    }

    fun loadDetails(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            detailLoadingFlow.value = true
            detailErrorFlow.value = null
            val preferredTrack = settingsStore?.getAnimeAudioMode() ?: selectedAudioTrackFlow.value
            selectedAudioTrackFlow.value = preferredTrack
            when (val res = animeRepository.getAnimeDetails(anilistId, forceRefresh)) {
                is AnimeServiceResult.Success -> {
                    val item = res.data
                    itemFlow.value = item
                    rateLimitNoticeFlow.value = res.rateLimitedRetryAfterSeconds
                    detailLoadingFlow.value = false
                    loadSeasonsAndEpisodes(item = item, audioTrack = selectedAudioTrackFlow.value)
                }

                is AnimeServiceResult.Failure -> {
                    detailErrorFlow.value = res.reason
                    if (res.reason == AnimeErrorReason.RATE_LIMITED) {
                        rateLimitNoticeFlow.value = res.retryAfterSeconds
                    }
                    detailLoadingFlow.value = false
                }
            }
        }
    }

    /**
     * Switches the active season in-place, cancelling any prior in-flight season fetch so tapping
     * Season 1 (or any season pill) immediately updates the selected pill and loads that season's
     * real episodes cleanly.
     */
    fun selectSeason(seasonNumber: Int) {
        if (seasonNumber <= 0) return
        val item = itemFlow.value ?: return
        seasonLoadJob?.cancel()
        selectedSeasonNumberFlow.value = seasonNumber
        val cached = episodesBySeasonCache[seasonNumber]
        if (!cached.isNullOrEmpty()) {
            episodesFlow.value = cached
            episodesLoadingFlow.value = false
            usingFallbackEpisodesFlow.value = false
            return
        }
        episodesFlow.value = emptyList()
        seasonLoadJob = viewModelScope.launch {
            episodesLoadingFlow.value = true
            val fetched = runCatching {
                animeRepository.getAnimeSeasonEpisodes(
                    tmdbId = hydratedTmdbId,
                    imdbId = hydratedImdbId,
                    anilistId = item.anilistId,
                    seasonNumber = seasonNumber,
                )
            }.getOrDefault(emptyList())
            // Ignore stale result if user already tapped another season while loading.
            if (selectedSeasonNumberFlow.value != seasonNumber) return@launch
            if (fetched.isNotEmpty()) {
                episodesBySeasonCache[seasonNumber] = fetched
                episodesFlow.value = fetched
                usingFallbackEpisodesFlow.value = false
            } else {
                episodesFlow.value = emptyList()
            }
            episodesLoadingFlow.value = false
        }
    }

    fun selectAudioTrack(track: AnimeAudioTrack) {
        if (selectedAudioTrackFlow.value == track) return
        selectedAudioTrackFlow.value = track
        viewModelScope.launch { settingsStore?.saveAnimeAudioMode(track) }
    }

    fun toggleWatchlist() {
        val item = itemFlow.value ?: return
        viewModelScope.launch {
            val added = animeRepository.toggleWatchlist(item)
            snackbarMessageFlow.value = if (added) "Added to My List" else "Removed from My List"
        }
    }

    fun toggleReaction(reaction: ContentReactionType) {
        val repo = recommendationRepository ?: return
        val item = itemFlow.value ?: return
        viewModelScope.launch {
            repo.toggleReaction(
                mediaId = mediaKey,
                mediaType = "ANIME",
                title = item.title,
                reaction = reaction,
                genres = (item.genres + item.tags).distinct(),
                language = "ja",
                studioOrCast = item.studio.orEmpty(),
            )
        }
    }

    fun requestEpisodeDownload(episode: AnimeEpisode) {
        val item = itemFlow.value ?: return
        val repo = offlineDownloadRepository
        if (repo == null) {
            snackbarMessageFlow.value = "Offline downloads are unavailable right now."
            return
        }
        val audioTrack = selectedAudioTrackFlow.value
        val epTitle = episode.title.ifBlank { "Episode ${episode.number}" }
        val label = if (episode.seasonNumber != null && isUsingMultiSeasonLayoutFlow.value) {
            "${item.title} — S${episode.seasonNumber} E${episode.number}"
        } else {
            "${item.title} — Ep ${episode.number}"
        }
        downloadResolveJob?.cancel()
        downloadResolveJob = viewModelScope.launch {
            downloadSheetFlow.value = DownloadSheetUiState.Resolving(label)
            val resolved = withTimeoutOrNull(DOWNLOAD_RESOLVE_TIMEOUT_MS) {
                animeRepository.getEpisodeStream(
                    anilistId = item.anilistId,
                    episodeNumber = episode.number,
                    episodeId = episode.episodeId,
                    audioTrack = audioTrack,
                )
            }
            when (resolved) {
                null -> {
                    downloadSheetFlow.value = DownloadSheetUiState.Error(
                        title = label,
                        message = OfflineDownloadRepository.TIMEOUT_STREAM_MESSAGE,
                    )
                }

                is AnimeServiceResult.Success -> {
                    if (!repo.isDownloadableStream(resolved.data.primaryUrl, label)) {
                        downloadSheetFlow.value = DownloadSheetUiState.Error(
                            title = label,
                            message = OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE,
                        )
                        return@launch
                    }
                    val options = repo.inspectAndBuildOptionsFromAnimeStream(
                        stream = resolved.data,
                        animeTitle = item.title,
                        episodeTitle = epTitle,
                        posterUrl = episode.thumbnailUrl ?: item.coverImageUrl ?: item.bannerImageUrl,
                        audioTrack = audioTrack,
                    )
                    downloadSheetFlow.value = DownloadSheetUiState.Ready(options)
                }

                is AnimeServiceResult.Failure -> {
                    downloadSheetFlow.value = DownloadSheetUiState.Error(
                        title = label,
                        message = formatAnimeFailureReason(resolved.reason),
                    )
                }
            }
        }
    }

    fun confirmDownload(spec: DownloadRequestSpec) {
        val repo = offlineDownloadRepository ?: return
        downloadSheetFlow.value = DownloadSheetUiState.Hidden
        viewModelScope.launch {
            snackbarMessageFlow.value = when (val result = repo.enqueueDownloadChecked(spec)) {
                is DownloadEnqueueResult.Enqueued ->
                    "Download started. Track progress in Library → Downloads."

                is DownloadEnqueueResult.InsufficientStorage ->
                    "Low storage (${StorageSpaceChecker.formatFreeMb(result.availableBytes)} MB free) — at least 500 MB free is required."

                is DownloadEnqueueResult.BlockedStream ->
                    result.message

                DownloadEnqueueResult.Failed ->
                    OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE
            }
        }
    }

    fun dismissDownloadSheet() {
        downloadResolveJob?.cancel()
        downloadSheetFlow.value = DownloadSheetUiState.Hidden
    }

    fun retryLoadEpisodes() {
        val item = itemFlow.value ?: return
        loadSeasonsAndEpisodes(item = item, audioTrack = selectedAudioTrackFlow.value)
    }

    private fun loadSeasonsAndEpisodes(item: AnimeItem, audioTrack: AnimeAudioTrack) {
        episodesJob?.cancel()
        seasonLoadJob?.cancel()
        episodesJob = viewModelScope.launch {
            episodesLoadingFlow.value = true

            // 1. Real multi-season + per-episode metadata (TMDB -> Cinemeta -> TVmaze -> IMDb GraphQL)
            val hydratedSeasons = runCatching { animeRepository.getAnimeSeasons(item) }.getOrNull()
            if (hydratedSeasons != null && hydratedSeasons.seasons.isNotEmpty()) {
                hydratedImdbId = hydratedSeasons.imdbId
                hydratedTmdbId = hydratedSeasons.tmdbId
                episodesBySeasonCache.clear()
                episodesBySeasonCache.putAll(hydratedSeasons.episodesBySeason)

                val defaultSeason = hydratedSeasons.seasons.firstOrNull { it.seasonNumber == 1 }?.seasonNumber
                    ?: hydratedSeasons.seasons.first().seasonNumber
                seasonsFlow.value = hydratedSeasons.seasons
                selectedSeasonNumberFlow.value = defaultSeason
                isUsingMultiSeasonLayoutFlow.value = true

                val initialEpisodes = episodesBySeasonCache[defaultSeason]
                    ?: runCatching {
                        animeRepository.getAnimeSeasonEpisodes(
                            tmdbId = hydratedTmdbId,
                            imdbId = hydratedImdbId,
                            anilistId = item.anilistId,
                            seasonNumber = defaultSeason,
                        )
                    }.getOrDefault(emptyList()).also { fetched ->
                        if (fetched.isNotEmpty()) {
                            episodesBySeasonCache[defaultSeason] = fetched
                        }
                    }

                episodesFlow.value = initialEpisodes
                usingFallbackEpisodesFlow.value = false
                episodesLoadingFlow.value = false
                return@launch
            }

            // 2. Real single-cour episode metadata (Jikan v4 -> Kitsu -> stream coordinator)
            isUsingMultiSeasonLayoutFlow.value = false
            seasonsFlow.value = emptyList()
            when (
                val res = animeRepository.getEpisodes(
                    anilistId = item.anilistId,
                    audioTrack = audioTrack,
                    malId = item.malId,
                    title = item.title,
                )
            ) {
                is AnimeServiceResult.Success -> {
                    if (res.data.isNotEmpty()) {
                        episodesFlow.value = res.data.distinctBy { it.number }.sortedBy { it.number }
                        usingFallbackEpisodesFlow.value = false
                    } else {
                        val fallback = buildFallbackEpisodes(item)
                        episodesFlow.value = fallback
                        usingFallbackEpisodesFlow.value = fallback.isNotEmpty()
                    }
                }

                is AnimeServiceResult.Failure -> {
                    val fallback = buildFallbackEpisodes(item)
                    episodesFlow.value = fallback
                    usingFallbackEpisodesFlow.value = fallback.isNotEmpty()
                }
            }
            episodesLoadingFlow.value = false
        }
    }

    fun showMessage(message: String) {
        snackbarMessageFlow.value = message
    }

    fun clearSnackbarMessage() {
        snackbarMessageFlow.value = null
    }

    private fun buildFallbackEpisodes(item: AnimeItem): List<AnimeEpisode> {
        val count = resolveTotalEpisodeCount(item) ?: return emptyList()
        return (1..count).map { epNum ->
            AnimeEpisode(
                episodeId = "ep:${item.anilistId}:1:$epNum",
                number = epNum,
                title = "Episode $epNum",
                thumbnailUrl = item.bannerImageUrl ?: item.coverImageUrl,
                hasSub = true,
                hasDub = false,
                hasHindiDub = false,
            )
        }
    }

    private fun resolveTotalEpisodeCount(item: AnimeItem): Int? =
        item.episodeCount?.takeIf { it > 0 }
            ?: item.airedEpisodeCount?.takeIf { it > 0 }

    private fun formatAnimeFailureReason(reason: AnimeErrorReason): String = when (reason) {
        AnimeErrorReason.NETWORK_ERROR ->
            "Network error while querying providers. Check your connection or Private DNS in Settings → Provider Health."
        AnimeErrorReason.RATE_LIMITED ->
            "Streaming providers are temporarily rate-limited. Please retry in a moment."
        AnimeErrorReason.NON_HTTPS_BLOCKED ->
            OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE
        AnimeErrorReason.PROVIDER_NOT_CONFIGURED ->
            "No streaming providers are enabled. Check Settings → Advanced → Provider Health."
        AnimeErrorReason.NOT_FOUND,
        AnimeErrorReason.NO_PLAYABLE_STREAM,
        AnimeErrorReason.INVALID_RESPONSE,
        -> OfflineDownloadRepository.NO_PLAYABLE_STREAMS_MESSAGE
    }

    private data class AnimeDetailMeta(
        val item: AnimeItem?,
        val loading: Boolean,
        val err: AnimeErrorReason?,
        val rateLimitSeconds: Int?,
    )

    private data class AnimeSeasonMeta(
        val seasons: List<TvSeasonSummary>,
        val selectedSeasonNumber: Int,
        val isUsingMultiSeasonLayout: Boolean,
    )

    private data class AnimeEpisodesMeta(
        val episodes: List<AnimeEpisode>,
        val isLoading: Boolean,
        val usingFallback: Boolean,
        val audioTrack: AnimeAudioTrack,
        val seasons: List<TvSeasonSummary>,
        val selectedSeasonNumber: Int,
        val isUsingMultiSeasonLayout: Boolean,
    )

    private data class AnimeUserMeta(
        val inWatchlist: Boolean,
        val episodeProgress: Map<Int, TvEpisodeProgress>,
        val reaction: ContentReactionType?,
    )

    private data class AnimeDownloadMeta(
        val downloads: List<OfflineDownloadItem>,
        val sheetState: DownloadSheetUiState,
        val snackbar: String?,
    )

    class Factory(
        private val anilistId: Int,
        private val animeRepository: AnimeRepository,
        private val offlineDownloadRepository: OfflineDownloadRepository? = null,
        private val recommendationRepository: RecommendationRepository? = null,
        private val settingsStore: SecureSettingsStore? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AnimeDetailViewModel(
                anilistId = anilistId,
                animeRepository = animeRepository,
                offlineDownloadRepository = offlineDownloadRepository,
                recommendationRepository = recommendationRepository,
                settingsStore = settingsStore,
            ) as T
    }

    companion object {
        private const val DOWNLOAD_RESOLVE_TIMEOUT_MS = 22_500L
    }
}
