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
import com.example.core.SecureSettingsStore
import com.example.data.download.OfflineDownloadRepository
import com.example.data.local.entity.ContentReactionType
import com.example.data.repository.RecommendationRepository
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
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
    val collectionEntry: AnimeCollectionEntry? = null,
    val episodes: List<AnimeEpisode> = emptyList(),
    val isLoadingEpisodes: Boolean = false,
    val usingFallbackEpisodes: Boolean = false,
    val selectedAudioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    val selectedReaction: ContentReactionType? = null,
    val snackbarMessage: String? = null,
)

/**
 * Anime Detail ViewModel combining AniList metadata (6h Room cache + HTTP 429 fallback),
 * My List status + "+1 episode watched" tracking, and live Sub/Dub episode catalogs from
 * Anivexa-API with automatic metadata fallback (`1..episodes`) while the stream server wakes up.
 */
class AnimeDetailViewModel(
    private val anilistId: Int,
    private val animeRepository: AnimeRepository,
    @Suppress("UNUSED_PARAMETER")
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

    val uiState: StateFlow<AnimeDetailUiState> = combine(
        metaFlow,
        animeRepository.observeCollectionEntry(anilistId),
        episodesStateFlow,
        recommendationRepository?.observeReaction(mediaKey) ?: flowOf(null),
        snackbarMessageFlow,
    ) { meta, entry, epMeta, reaction, snackbar ->
        AnimeDetailUiState(
            item = meta.item,
            isLoadingDetails = meta.loading && meta.item == null,
            detailError = meta.err,
            rateLimitNoticeSeconds = meta.rateLimitSeconds,
            collectionEntry = entry,
            episodes = epMeta.episodes,
            isLoadingEpisodes = epMeta.isLoading,
            usingFallbackEpisodes = epMeta.usingFallback,
            selectedAudioTrack = epMeta.audioTrack,
            selectedReaction = reaction,
            snackbarMessage = snackbar,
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
                        episodesFlow.value = res.data
                        usingFallbackEpisodesFlow.value = false
                    } else {
                        episodesFlow.value = buildFallbackEpisodes(item)
                        usingFallbackEpisodesFlow.value = true
                    }
                }

                is AnimeServiceResult.Failure -> {
                    episodesFlow.value = buildFallbackEpisodes(item)
                    usingFallbackEpisodesFlow.value = true
                }
            }
            episodesLoadingFlow.value = false
        }
    }

    fun onEpisodePlayStarted(episode: AnimeEpisode) {
        val item = itemFlow.value ?: return
        viewModelScope.launch {
            animeRepository.recordEpisodeProgress(
                item = item,
                episodeNumber = episode.number,
                episodeId = episode.episodeId,
                positionMs = 0L,
            )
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

    private fun buildFallbackEpisodes(item: AnimeItem): List<AnimeEpisode> {
        val count = item.episodeCount?.takeIf { it > 0 } ?: DEFAULT_FALLBACK_EPISODE_COUNT
        return (1..count).map { epNum ->
            AnimeEpisode(
                episodeId = "hianime-$epNum",
                number = epNum,
                title = "Episode $epNum",
                thumbnailUrl = item.bannerImageUrl ?: item.coverImageUrl,
                hasSub = true,
                hasDub = true,
            )
        }
    }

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
        private const val DEFAULT_FALLBACK_EPISODE_COUNT = 12
    }
}
