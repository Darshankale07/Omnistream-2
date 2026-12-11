package com.example.anime.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeServiceResult
import com.example.data.download.OfflineDownloadRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AnimeDetailUiState(
    val item: AnimeItem? = null,
    val isLoadingDetails: Boolean = true,
    val detailError: AnimeErrorReason? = null,
    val rateLimitNoticeSeconds: Int? = null,
    val collectionEntry: AnimeCollectionEntry? = null,
    val snackbarMessage: String? = null,
)

/**
 * AniList-only Anime Detail ViewModel.
 * Loads metadata strictly from AniList GraphQL (with 6h Room cache & HTTP 429 fallback)
 * and persists personal My List status + "+1 episode watched" progress in Room.
 */
class AnimeDetailViewModel(
    private val anilistId: Int,
    private val animeRepository: AnimeRepository,
    @Suppress("UNUSED_PARAMETER")
    private val offlineDownloadRepository: OfflineDownloadRepository? = null,
) : ViewModel() {

    private val itemFlow = MutableStateFlow<AnimeItem?>(null)
    private val detailLoadingFlow = MutableStateFlow(true)
    private val detailErrorFlow = MutableStateFlow<AnimeErrorReason?>(null)
    private val rateLimitNoticeFlow = MutableStateFlow<Int?>(null)
    private val snackbarMessageFlow = MutableStateFlow<String?>(null)

    private val metaFlow = combine(
        itemFlow,
        detailLoadingFlow,
        detailErrorFlow,
        rateLimitNoticeFlow,
    ) { item, loading, err, retryAfter ->
        AnimeDetailMeta(item, loading, err, retryAfter)
    }

    val uiState: StateFlow<AnimeDetailUiState> = combine(
        metaFlow,
        animeRepository.observeCollectionEntry(anilistId),
        snackbarMessageFlow,
    ) { meta, entry, snackbar ->
        AnimeDetailUiState(
            item = meta.item,
            isLoadingDetails = meta.loading && meta.item == null,
            detailError = meta.err,
            rateLimitNoticeSeconds = meta.rateLimitSeconds,
            collectionEntry = entry,
            snackbarMessage = snackbar,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AnimeDetailUiState(),
    )

    init {
        loadDetails()
    }

    fun loadDetails(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            detailLoadingFlow.value = true
            detailErrorFlow.value = null
            when (val res = animeRepository.getAnimeDetails(anilistId, forceRefresh)) {
                is AnimeServiceResult.Success -> {
                    itemFlow.value = res.data
                    rateLimitNoticeFlow.value = res.rateLimitedRetryAfterSeconds
                    detailLoadingFlow.value = false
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

    fun setCollectionStatus(status: AnimeCollectionStatus) {
        val item = itemFlow.value ?: return
        viewModelScope.launch {
            animeRepository.saveToCollection(item, status)
        }
    }

    fun incrementEpisodeWatched() {
        val item = itemFlow.value ?: return
        viewModelScope.launch {
            val updated = animeRepository.incrementEpisodeWatched(item)
            snackbarMessageFlow.value = if (updated.totalEpisodes != null && updated.totalEpisodes > 0) {
                "Watched ${updated.lastWatchedEpisodeNumber} / ${updated.totalEpisodes} episodes"
            } else {
                "Watched episode ${updated.lastWatchedEpisodeNumber}"
            }
        }
    }

    fun removeFromCollection() {
        viewModelScope.launch {
            animeRepository.removeFromCollection(anilistId)
        }
    }

    fun showMessage(message: String) {
        snackbarMessageFlow.value = message
    }

    fun clearSnackbarMessage() {
        snackbarMessageFlow.value = null
    }

    private data class AnimeDetailMeta(
        val item: AnimeItem?,
        val loading: Boolean,
        val err: AnimeErrorReason?,
        val rateLimitSeconds: Int?,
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
