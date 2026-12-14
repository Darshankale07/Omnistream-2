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
import com.example.ui.download.DownloadSheetUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AnimeDetailUiState(
    val item: AnimeItem? = null,
    val isLoadingDetails: Boolean = true,
    val detailError: AnimeErrorReason? = null,
    val rateLimitNoticeSeconds: Int? = null,
    val isInWatchlist: Boolean = false,
    val episodeProgress: Map<Int, TvEpisodeProgress> = emptyMap(),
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
 * automatic per-episode playback progress (`episode_progress` + `playback_history`),
 * explicit My List toggle (`anime_collection`), live Sub/Dub/Hindi episode catalogs from
 * Anivexa-API with automatic metadata fallback (`1..episodes`), and offline episode downloads.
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
    private val episodesFlow = MutableStateFlow<List<AnimeEpisode>>(emptyList())
    private val episodesLoadingFlow = MutableStateFlow(false)
    private val usingFallbackEpisodesFlow = MutableStateFlow(false)
    private val selectedAudioTrackFlow = MutableStateFlow(AnimeAudioTrack.SUB)
    private val downloadSheetFlow = MutableStateFlow<DownloadSheetUiState>(DownloadSheetUiState.Hidden)
    private val snackbarMessageFlow = MutableStateFlow<String?>(null)

    private var episodesJob: Job? = null

    private val metaFlow = combine(
        itemFlow,
        detailLoadingFlow,
        detailErrorFlow,
        rateLimitNoticeFlow,
    ) { item, loading, err, retryAfter ->
        AnimeDetailMeta(item, loading, err, retryAfter)
    }

    private val episodesStateFlow = combine(
        episodesFlow,
        episodesLoadingFlow,
        usingFallbackEpisodesFlow,
        selectedAudioTrackFlow,
    ) { episodes, isLoading, usingFallback, audioTrack ->
        AnimeEpisodesMeta(episodes, isLoading, usingFallback, audioTrack)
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
                    if (episodesFlow.value.isEmpty()) {
                        episodesFlow.value = buildFallbackEpisodes(item)
                        usingFallbackEpisodesFlow.value = true
                    }
                    loadEpisodes(item = item, audioTrack = selectedAudioTrackFlow.value)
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

    fun selectAudioTrack(track: AnimeAudioTrack) {
        if (selectedAudioTrackFlow.value == track) return
        selectedAudioTrackFlow.value = track
        viewModelScope.launch { settingsStore?.saveAnimeAudioMode(track) }
        val item = itemFlow.value ?: return
        loadEpisodes(item = item, audioTrack = track)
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
        val label = "${item.title} — Ep ${episode.number}"
        viewModelScope.launch {
            downloadSheetFlow.value = DownloadSheetUiState.Resolving(label)
            when (
                val res = animeRepository.getEpisodeStream(
                    anilistId = item.anilistId,
                    episodeNumber = episode.number,
                    episodeId = episode.episodeId,
                    audioTrack = audioTrack,
                )
            ) {
                is AnimeServiceResult.Success -> {
                    if (!repo.isDownloadableStream(res.data.primaryUrl, label)) {
                        downloadSheetFlow.value = DownloadSheetUiState.Error(
                            title = label,
                            message = OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE,
                        )
                        return@launch
                    }
                    val options = repo.inspectAndBuildOptionsFromAnimeStream(
                        stream = res.data,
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
                        message = OfflineDownloadRepository.NO_PLAYABLE_STREAMS_MESSAGE,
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
        downloadSheetFlow.value = DownloadSheetUiState.Hidden
    }

    fun retryLoadEpisodes() {
        val item = itemFlow.value ?: return
        loadEpisodes(item = item, audioTrack = selectedAudioTrackFlow.value)
    }

    private fun loadEpisodes(item: AnimeItem, audioTrack: AnimeAudioTrack) {
        episodesJob?.cancel()
        episodesJob = viewModelScope.launch {
            episodesLoadingFlow.value = true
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
                        episodesFlow.value = mergeWithExpectedEpisodeCount(item, res.data)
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

    private fun mergeWithExpectedEpisodeCount(
        item: AnimeItem,
        liveEpisodes: List<AnimeEpisode>,
    ): List<AnimeEpisode> {
        val sortedLive = liveEpisodes.distinctBy { it.number }.sortedBy { it.number }
        val expectedCount = resolveTotalEpisodeCount(item) ?: return sortedLive
        val maxLive = sortedLive.maxOfOrNull { it.number } ?: 0
        if (maxLive >= expectedCount) return sortedLive

        val byNum = sortedLive.associateBy { it.number }.toMutableMap()
        val anyHindi = sortedLive.any { it.hasHindiDub }
        val anyDub = sortedLive.any { it.hasDub }
        val prefix = sortedLive.firstOrNull()?.episodeId?.substringBeforeLast('-', "hianime")
            ?.takeIf { it.isNotBlank() } ?: "hianime"
        for (epNum in 1..expectedCount) {
            if (!byNum.containsKey(epNum)) {
                byNum[epNum] = AnimeEpisode(
                    episodeId = "$prefix-$epNum",
                    number = epNum,
                    title = "Episode $epNum",
                    thumbnailUrl = item.bannerImageUrl ?: item.coverImageUrl,
                    hasSub = true,
                    hasDub = anyDub,
                    hasHindiDub = anyHindi,
                )
            }
        }
        return byNum.values.sortedBy { it.number }
    }

    private fun buildFallbackEpisodes(item: AnimeItem): List<AnimeEpisode> {
        val count = resolveTotalEpisodeCount(item) ?: return emptyList()
        return (1..count).map { epNum ->
            AnimeEpisode(
                episodeId = "hianime-$epNum",
                number = epNum,
                title = "Episode $epNum",
                thumbnailUrl = item.bannerImageUrl ?: item.coverImageUrl,
                hasSub = true,
                hasDub = true,
                hasHindiDub = item.hasHindiDub,
            )
        }
    }

    private fun resolveTotalEpisodeCount(item: AnimeItem): Int? =
        item.episodeCount?.takeIf { it > 0 }
            ?: item.airedEpisodeCount?.takeIf { it > 0 }

    private data class AnimeDetailMeta(
        val item: AnimeItem?,
        val loading: Boolean,
        val err: AnimeErrorReason?,
        val rateLimitSeconds: Int?,
    )

    private data class AnimeEpisodesMeta(
        val episodes: List<AnimeEpisode>,
        val isLoading: Boolean,
        val usingFallback: Boolean,
        val audioTrack: AnimeAudioTrack,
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
}
