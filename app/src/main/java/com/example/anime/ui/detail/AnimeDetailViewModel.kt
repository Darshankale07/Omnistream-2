package com.example.anime.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeServiceResult
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.OfflineDownloadItem
import com.example.data.download.OfflineDownloadRepository
import com.example.data.repository.AnimeThemePreview
import com.example.ui.download.DownloadSheetUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AnimeEpisodesUiState(
    val audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    val episodes: List<AnimeEpisode> = emptyList(),
    val isLoading: Boolean = true,
    val error: AnimeErrorReason? = null,
)

data class AnimeDetailUiState(
    val item: AnimeItem? = null,
    val isLoadingDetails: Boolean = true,
    val detailError: AnimeErrorReason? = null,
    val collectionEntry: AnimeCollectionEntry? = null,
    val episodesState: AnimeEpisodesUiState = AnimeEpisodesUiState(),
    val downloads: List<OfflineDownloadItem> = emptyList(),
    val themePreviews: List<AnimeThemePreview> = emptyList(),
    val downloadSheetState: DownloadSheetUiState = DownloadSheetUiState.Hidden,
    val snackbarMessage: String? = null,
)

class AnimeDetailViewModel(
    private val anilistId: Int,
    private val animeRepository: AnimeRepository,
    private val offlineDownloadRepository: OfflineDownloadRepository? = null,
) : ViewModel() {

    private val itemFlow = MutableStateFlow<AnimeItem?>(null)
    private val detailLoadingFlow = MutableStateFlow(true)
    private val detailErrorFlow = MutableStateFlow<AnimeErrorReason?>(null)
    private val episodesStateFlow = MutableStateFlow(AnimeEpisodesUiState())
    private val downloadSheetFlow = MutableStateFlow<DownloadSheetUiState>(DownloadSheetUiState.Hidden)
    private val snackbarMessageFlow = MutableStateFlow<String?>(null)
    private val themePreviewsFlow = MutableStateFlow<List<AnimeThemePreview>>(emptyList())

    private val downloadsOverlayFlow = combine(
        offlineDownloadRepository?.observeDownloadsForMedia(anilistId.toString()) ?: flowOf(emptyList()),
        themePreviewsFlow,
        downloadSheetFlow,
        snackbarMessageFlow,
    ) { downloads, themes, sheet, snackbar ->
        AnimeOverlayState(downloads, themes, sheet, snackbar)
    }

    val uiState: StateFlow<AnimeDetailUiState> = combine(
        combine(
            itemFlow,
            detailLoadingFlow,
            detailErrorFlow,
            animeRepository.observeCollectionEntry(anilistId),
        ) { item, loading, err, entry ->
            AnimeBaseMeta(item, loading, err, entry)
        },
        episodesStateFlow,
        downloadsOverlayFlow,
    ) { base, epState, overlay ->
        AnimeDetailUiState(
            item = base.item,
            isLoadingDetails = base.loading && base.item == null,
            detailError = base.err,
            collectionEntry = base.entry,
            episodesState = epState,
            downloads = overlay.downloads,
            themePreviews = overlay.themes,
            downloadSheetState = overlay.sheet,
            snackbarMessage = overlay.snackbar,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AnimeDetailUiState(),
    )

    init {
        loadDetails()
        loadEpisodes(AnimeAudioTrack.SUB)
        loadThemePreviews()
    }

    fun loadDetails(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            detailLoadingFlow.value = true
            detailErrorFlow.value = null
            when (val res = animeRepository.getAnimeDetails(anilistId, forceRefresh)) {
                is AnimeServiceResult.Success -> {
                    itemFlow.value = res.data
                    detailLoadingFlow.value = false
                    if (episodesStateFlow.value.episodes.isEmpty() && !episodesStateFlow.value.isLoading) {
                        loadEpisodes(episodesStateFlow.value.audioTrack)
                    }
                }

                is AnimeServiceResult.Failure -> {
                    detailErrorFlow.value = res.reason
                    detailLoadingFlow.value = false
                }
            }
        }
    }

    private fun loadThemePreviews() {
        viewModelScope.launch {
            themePreviewsFlow.value = animeRepository.getAnimeThemePreviews(anilistId)
        }
    }

    fun selectAudioTrack(track: AnimeAudioTrack) {
        if (episodesStateFlow.value.audioTrack == track && episodesStateFlow.value.episodes.isNotEmpty()) {
            return
        }
        loadEpisodes(track)
    }

    fun retryEpisodes() {
        loadEpisodes(episodesStateFlow.value.audioTrack)
    }

    fun requestEpisodeDownload(episode: AnimeEpisode) {
        val item = itemFlow.value ?: return
        val track = episodesStateFlow.value.audioTrack
        viewModelScope.launch {
            val label = "${item.title} — Ep ${episode.number}"
            downloadSheetFlow.value = DownloadSheetUiState.Resolving(label)
            when (
                val res = animeRepository.getEpisodeStream(
                    anilistId = anilistId,
                    episodeNumber = episode.number,
                    episodeId = episode.episodeId,
                    audioTrack = track,
                )
            ) {
                is AnimeServiceResult.Success -> {
                    val options = OfflineDownloadRepository.buildOptionsFromAnimeStream(
                        stream = res.data,
                        animeTitle = item.title,
                        episodeTitle = episode.title,
                        posterUrl = item.coverImageUrl ?: item.bannerImageUrl,
                        audioTrack = track,
                    )
                    downloadSheetFlow.value = DownloadSheetUiState.Ready(options)
                }

                is AnimeServiceResult.Failure -> {
                    downloadSheetFlow.value = DownloadSheetUiState.Error(
                        title = label,
                        message = "Could not resolve a downloadable anime stream right now.",
                    )
                }
            }
        }
    }

    fun confirmDownload(spec: DownloadRequestSpec) {
        val repo = offlineDownloadRepository ?: return
        downloadSheetFlow.value = DownloadSheetUiState.Hidden
        viewModelScope.launch {
            val saved = repo.enqueueDownload(spec)
            snackbarMessageFlow.value = if (saved != null) {
                "Download started. Track progress in Library → Downloads."
            } else {
                "Could not start download for this episode."
            }
        }
    }

    fun dismissDownloadSheet() {
        downloadSheetFlow.value = DownloadSheetUiState.Hidden
    }

    fun clearSnackbarMessage() {
        snackbarMessageFlow.value = null
    }

    private fun loadEpisodes(track: AnimeAudioTrack) {
        viewModelScope.launch {
            episodesStateFlow.update {
                it.copy(audioTrack = track, isLoading = true, error = null)
            }
            val currentItem = itemFlow.value
            when (
                val res = animeRepository.getEpisodes(
                    anilistId = anilistId,
                    audioTrack = track,
                    malId = currentItem?.malId,
                    title = currentItem?.title,
                )
            ) {
                is AnimeServiceResult.Success -> episodesStateFlow.update {
                    it.copy(episodes = res.data, isLoading = false, error = null)
                }

                is AnimeServiceResult.Failure -> episodesStateFlow.update {
                    it.copy(episodes = emptyList(), isLoading = false, error = res.reason)
                }
            }
        }
    }

    fun setCollectionStatus(status: AnimeCollectionStatus) {
        val item = itemFlow.value ?: return
        viewModelScope.launch {
            animeRepository.saveToCollection(item, status)
        }
    }

    fun removeFromCollection() {
        viewModelScope.launch {
            animeRepository.removeFromCollection(anilistId)
        }
    }

    private data class AnimeBaseMeta(
        val item: AnimeItem?,
        val loading: Boolean,
        val err: AnimeErrorReason?,
        val entry: AnimeCollectionEntry?,
    )

    private data class AnimeOverlayState(
        val downloads: List<OfflineDownloadItem>,
        val themes: List<AnimeThemePreview>,
        val sheet: DownloadSheetUiState,
        val snackbar: String?,
    )

    class Factory(
        private val anilistId: Int,
        private val animeRepository: AnimeRepository,
        private val offlineDownloadRepository: OfflineDownloadRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AnimeDetailViewModel(anilistId, animeRepository, offlineDownloadRepository) as T
    }
}
