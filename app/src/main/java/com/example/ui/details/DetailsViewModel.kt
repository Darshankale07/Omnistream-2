package com.example.ui.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.data.download.DownloadEnqueueResult
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.OfflineDownloadItem
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.StorageSpaceChecker
import com.example.data.local.entity.ContentReactionType
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.data.repository.RecommendationRepository
import com.example.data.repository.RepoResult
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaCollectionStatus
import com.example.domain.model.MediaDetails
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.SubtitleLanguagePreference
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvEpisodeProgress
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.download.DownloadSheetUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface DetailsLoadState {
    data object Loading : DetailsLoadState
    data class Success(val details: MediaDetails) : DetailsLoadState
    data class Error(val error: FriendlyError) : DetailsLoadState
}

data class SeasonEpisodesState(
    val selectedSeasonNumber: Int = 1,
    val episodes: List<TvEpisode> = emptyList(),
    val isLoading: Boolean = false,
    val error: FriendlyError? = null,
)

data class DetailsUiState(
    val loadState: DetailsLoadState = DetailsLoadState.Loading,
    val isInWatchlist: Boolean = false,
    val collectionEntry: MediaCollectionEntry? = null,
    val playbackHistory: PlaybackHistoryEntity? = null,
    val resumePositionMs: Long = 0L,
    val seasonState: SeasonEpisodesState = SeasonEpisodesState(),
    val episodeProgress: Map<Pair<Int, Int>, TvEpisodeProgress> = emptyMap(),
    val hasInAppStreamAdapter: Boolean = true,
    val preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.AUTO,
    val preferredSubtitleLanguage: SubtitleLanguagePreference = SubtitleLanguagePreference.ENGLISH,
    val downloads: List<OfflineDownloadItem> = emptyList(),
    val downloadSheetState: DownloadSheetUiState = DownloadSheetUiState.Hidden,
    val selectedReaction: ContentReactionType? = null,
    val snackbarMessage: String? = null,
)

class DetailsViewModel(
    private val source: MediaSource,
    private val exactId: String,
    private val catalogRepository: CatalogRepository,
    private val libraryRepository: LibraryRepository,
    private val playbackResolver: PlaybackResolver? = null,
    private val settingsStore: SecureSettingsStore? = null,
    private val offlineDownloadRepository: OfflineDownloadRepository? = null,
    private val recommendationRepository: RecommendationRepository? = null,
) : ViewModel() {

    private val mediaKey: String = MediaItem.buildMediaKey(source, exactId)
    private val loadStateFlow = MutableStateFlow<DetailsLoadState>(DetailsLoadState.Loading)
    private val seasonStateFlow = MutableStateFlow(SeasonEpisodesState())
    private val downloadSheetFlow = MutableStateFlow<DownloadSheetUiState>(DownloadSheetUiState.Hidden)
    private val snackbarMessageFlow = MutableStateFlow<String?>(null)
    private val seasonCache = mutableMapOf<Int, List<TvEpisode>>()
    private var seasonLoadJob: Job? = null
    private var downloadResolveJob: Job? = null

    private val baseMetadataFlow = combine(
        loadStateFlow,
        libraryRepository.observeIsInWatchlist(source, exactId),
        libraryRepository.observeCollectionEntry(source, exactId),
        libraryRepository.observePlaybackHistoryEntry(source, exactId),
        recommendationRepository?.observeReaction(mediaKey) ?: flowOf(null),
    ) { loadState, inWatchlist, collectionEntry, historyEntry, reaction ->
        BaseDetailsMeta(loadState, inWatchlist, collectionEntry, historyEntry, reaction)
    }

    private val languageAndDownloadsFlow = combine(
        settingsStore?.moviesSeriesAudioLanguage ?: flowOf(AudioLanguagePreference.AUTO),
        settingsStore?.preferredSubtitleLanguage ?: flowOf(SubtitleLanguagePreference.ENGLISH),
        offlineDownloadRepository?.observeDownloadsForMedia(exactId) ?: flowOf(emptyList()),
        downloadSheetFlow,
        snackbarMessageFlow,
    ) { audio, sub, downloads, sheet, snackbar ->
        DetailsExtraState(audio, sub, downloads, sheet, snackbar)
    }

    val uiState: StateFlow<DetailsUiState> = combine(
        baseMetadataFlow,
        seasonStateFlow,
        libraryRepository.observeEpisodeProgress(source, exactId),
        languageAndDownloadsFlow,
    ) { base, seasonState, epProgress, extra ->
        val resumePos = base.historyEntry?.takeIf { !it.completed }?.positionMs ?: 0L
        DetailsUiState(
            loadState = base.loadState,
            // Strictly explicit My List membership; playback history never marks a title as saved.
            isInWatchlist = base.inWatchlist,
            collectionEntry = base.collectionEntry,
            playbackHistory = base.historyEntry,
            resumePositionMs = resumePos,
            seasonState = seasonState,
            episodeProgress = epProgress,
            hasInAppStreamAdapter = true,
            preferredAudioLanguage = extra.audio,
            preferredSubtitleLanguage = extra.sub,
            downloads = extra.downloads,
            downloadSheetState = extra.sheet,
            selectedReaction = base.reaction,
            snackbarMessage = extra.snackbar,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DetailsUiState(),
    )

    init {
        loadDetails()
    }

    fun loadDetails() {
        viewModelScope.launch {
            loadStateFlow.value = DetailsLoadState.Loading
            when (val result = catalogRepository.getDetails(source, exactId)) {
                is RepoResult.Success -> {
                    val details = result.data
                    loadStateFlow.value = DetailsLoadState.Success(details)
                    if (details.seasons.isNotEmpty()) {
                        val firstSeason = details.seasons.first().seasonNumber
                        if (details.initialSeasonEpisodes.isNotEmpty()) {
                            seasonCache[firstSeason] = details.initialSeasonEpisodes
                        }
                        val historySeason = uiState.value.playbackHistory?.seasonNumber
                            ?: uiState.value.episodeProgress.values.maxByOrNull { it.updatedAt }?.seasonNumber
                        val preferredSeason = historySeason
                            ?.takeIf { saved -> details.seasons.any { it.seasonNumber == saved } }
                            ?: firstSeason
                        selectSeason(preferredSeason)
                    }
                }

                RepoResult.MissingTmdbKey -> loadStateFlow.value = DetailsLoadState.Error(FriendlyError.NETWORK)
                is RepoResult.Error -> loadStateFlow.value = DetailsLoadState.Error(result.error)
            }
        }
    }

    fun selectSeason(seasonNumber: Int) {
        val safeSeason = seasonNumber.coerceAtLeast(1)
        // Always cancel any prior in-flight season request so a slower earlier request can never
        // overwrite a newer user tap (e.g., tapping Season 1 right after Season 2).
        seasonLoadJob?.cancel()
        val cached = seasonCache[safeSeason]
        if (cached != null) {
            seasonStateFlow.value = SeasonEpisodesState(
                selectedSeasonNumber = safeSeason,
                episodes = cached,
                isLoading = false,
                error = null,
            )
            return
        }

        seasonStateFlow.value = SeasonEpisodesState(
            selectedSeasonNumber = safeSeason,
            episodes = emptyList(),
            isLoading = true,
            error = null,
        )
        seasonLoadJob = viewModelScope.launch {
            when (val res = catalogRepository.getSeasonEpisodes(source, exactId, safeSeason)) {
                is RepoResult.Success -> {
                    seasonCache[safeSeason] = res.data
                    if (seasonStateFlow.value.selectedSeasonNumber == safeSeason) {
                        seasonStateFlow.value = SeasonEpisodesState(
                            selectedSeasonNumber = safeSeason,
                            episodes = res.data,
                            isLoading = false,
                            error = null,
                        )
                    }
                }

                RepoResult.MissingTmdbKey -> {
                    if (seasonStateFlow.value.selectedSeasonNumber == safeSeason) {
                        seasonStateFlow.update {
                            it.copy(isLoading = false, error = FriendlyError.NETWORK)
                        }
                    }
                }

                is RepoResult.Error -> {
                    if (seasonStateFlow.value.selectedSeasonNumber == safeSeason) {
                        seasonStateFlow.update {
                            it.copy(isLoading = false, error = res.error)
                        }
                    }
                }
            }
        }
    }

    fun requestMovieDownload() {
        val details = (loadStateFlow.value as? DetailsLoadState.Success)?.details ?: return
        val item = details.item
        if (item.source.isLive) return
        val resolver = playbackResolver ?: return

        downloadResolveJob?.cancel()
        downloadResolveJob = viewModelScope.launch {
            downloadSheetFlow.value = DownloadSheetUiState.Resolving(item.title)
            val audioPref = settingsStore?.getMoviesSeriesAudioLanguage() ?: AudioLanguagePreference.HINDI
            val res = withTimeoutOrNull(DOWNLOAD_RESOLVE_TIMEOUT_MS) {
                resolver.resolve(
                    source = item.source,
                    exactId = item.exactId,
                    expectedDurationSeconds = item.durationSeconds,
                    preferredAudioLanguage = audioPref,
                )
            }
            when (res) {
                null -> {
                    downloadSheetFlow.value = DownloadSheetUiState.Error(
                        title = item.title,
                        message = OfflineDownloadRepository.TIMEOUT_STREAM_MESSAGE,
                    )
                }

                is PlaybackResolutionResult.Success -> {
                    val repo = offlineDownloadRepository
                    if (repo != null && !repo.isDownloadableStream(res.playback.streamUrl, item.title)) {
                        downloadSheetFlow.value = DownloadSheetUiState.Error(
                            title = item.title,
                            message = OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE,
                        )
                        return@launch
                    }
                    val options = repo?.inspectAndBuildOptionsFromPlayback(
                        playback = res.playback,
                        title = item.title,
                        posterUrl = item.posterUrl ?: item.backdropUrl,
                    ) ?: OfflineDownloadRepository.buildOptionsFromPlayback(
                        playback = res.playback,
                        title = item.title,
                        posterUrl = item.posterUrl ?: item.backdropUrl,
                    )
                    downloadSheetFlow.value = DownloadSheetUiState.Ready(options)
                }

                is PlaybackResolutionResult.Failure -> {
                    downloadSheetFlow.value = DownloadSheetUiState.Error(
                        title = item.title,
                        message = formatPlaybackFailureReason(res.reason),
                    )
                }
            }
        }
    }

    fun requestEpisodeDownload(episode: TvEpisode) {
        val details = (loadStateFlow.value as? DetailsLoadState.Success)?.details ?: return
        val item = details.item
        val resolver = playbackResolver ?: return

        downloadResolveJob?.cancel()
        downloadResolveJob = viewModelScope.launch {
            val label = "${item.title} — S${episode.seasonNumber} E${episode.episodeNumber}"
            downloadSheetFlow.value = DownloadSheetUiState.Resolving(label)
            val audioPref = settingsStore?.getMoviesSeriesAudioLanguage() ?: AudioLanguagePreference.HINDI
            val res = withTimeoutOrNull(DOWNLOAD_RESOLVE_TIMEOUT_MS) {
                resolver.resolve(
                    source = item.source,
                    exactId = item.exactId,
                    seasonNumber = episode.seasonNumber,
                    episodeNumber = episode.episodeNumber,
                    preferredAudioLanguage = audioPref,
                )
            }
            when (res) {
                null -> {
                    downloadSheetFlow.value = DownloadSheetUiState.Error(
                        title = label,
                        message = OfflineDownloadRepository.TIMEOUT_STREAM_MESSAGE,
                    )
                }

                is PlaybackResolutionResult.Success -> {
                    val repo = offlineDownloadRepository
                    if (repo != null && !repo.isDownloadableStream(res.playback.streamUrl, label)) {
                        downloadSheetFlow.value = DownloadSheetUiState.Error(
                            title = label,
                            message = OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE,
                        )
                        return@launch
                    }
                    val options = repo?.inspectAndBuildOptionsFromPlayback(
                        playback = res.playback,
                        title = "${item.title} — ${episode.title}",
                        posterUrl = episode.stillUrl ?: item.posterUrl ?: item.backdropUrl,
                        seriesTitle = item.title,
                        season = episode.seasonNumber,
                        episode = episode.episodeNumber,
                    ) ?: OfflineDownloadRepository.buildOptionsFromPlayback(
                        playback = res.playback,
                        title = "${item.title} — ${episode.title}",
                        posterUrl = episode.stillUrl ?: item.posterUrl ?: item.backdropUrl,
                        seriesTitle = item.title,
                        season = episode.seasonNumber,
                        episode = episode.episodeNumber,
                    )
                    downloadSheetFlow.value = DownloadSheetUiState.Ready(options)
                }

                is PlaybackResolutionResult.Failure -> {
                    downloadSheetFlow.value = DownloadSheetUiState.Error(
                        title = label,
                        message = formatPlaybackFailureReason(res.reason),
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

    private fun formatPlaybackFailureReason(reason: PlaybackErrorReason): String = when (reason) {
        PlaybackErrorReason.ANTI_BOT_OR_BLOCKED ->
            "Blocked by upstream host (HTTP 403/429). Check Settings → Provider Health."
        PlaybackErrorReason.PROVIDER_UNCONFIGURED ->
            "No active streaming providers configured. Open Settings → Provider Health."
        PlaybackErrorReason.NETWORK_ERROR ->
            "Timed out or network error while querying active streaming sources."
        PlaybackErrorReason.NON_HTTPS_STREAM ->
            "Only non-HTTPS or unsafe stream links were returned."
        PlaybackErrorReason.NSFW_BLOCKED ->
            "This stream was blocked by content safety filters."
        PlaybackErrorReason.NO_PLAYABLE_STREAM,
        PlaybackErrorReason.ID_MISMATCH,
        PlaybackErrorReason.INVALID_SOURCE,
        PlaybackErrorReason.WRONG_MEDIATYPE,
        PlaybackErrorReason.DURATION_MISMATCH,
        -> OfflineDownloadRepository.NO_PLAYABLE_STREAMS_MESSAGE
    }

    fun showMessage(message: String) {
        snackbarMessageFlow.value = message
    }

    fun clearSnackbarMessage() {
        snackbarMessageFlow.value = null
    }

    fun setPreferredAudioLanguage(preference: AudioLanguagePreference) {
        val store = settingsStore ?: return
        viewModelScope.launch {
            store.savePreferredAudioLanguage(preference)
        }
    }

    fun setPreferredSubtitleLanguage(preference: SubtitleLanguagePreference) {
        val store = settingsStore ?: return
        viewModelScope.launch {
            store.savePreferredSubtitleLanguage(preference)
        }
    }

    fun setCollectionStatus(status: MediaCollectionStatus) {
        val details = (loadStateFlow.value as? DetailsLoadState.Success)?.details ?: return
        viewModelScope.launch {
            libraryRepository.setCollectionStatus(
                item = details.item,
                status = status,
                totalEpisodes = details.numberOfEpisodes,
            )
        }
    }

    fun removeFromCollection() {
        val item = (loadStateFlow.value as? DetailsLoadState.Success)?.details?.item ?: return
        viewModelScope.launch {
            libraryRepository.removeFromCollection(item.mediaKey)
        }
    }

    fun toggleWatchlist() {
        val current = (loadStateFlow.value as? DetailsLoadState.Success)?.details?.item ?: return
        viewModelScope.launch {
            val added = libraryRepository.toggleWatchlist(current)
            snackbarMessageFlow.value = if (added) "Added to My List" else "Removed from My List"
        }
    }

    fun toggleEpisodeWatched(episode: TvEpisode) {
        val item = (loadStateFlow.value as? DetailsLoadState.Success)?.details?.item ?: return
        val existing = uiState.value.episodeProgress[episode.seasonNumber to episode.episodeNumber]
        val nextWatched = !(existing?.watched ?: false)
        viewModelScope.launch {
            libraryRepository.toggleEpisodeWatched(
                item = item,
                seasonNumber = episode.seasonNumber,
                episodeNumber = episode.episodeNumber,
                episodeTitle = episode.title,
                watched = nextWatched,
            )
        }
    }

    fun toggleReaction(reaction: ContentReactionType) {
        val repo = recommendationRepository ?: return
        val details = (loadStateFlow.value as? DetailsLoadState.Success)?.details ?: return
        val item = details.item
        val studioOrCast = details.cast.take(3).joinToString(", ") { it.name }
        viewModelScope.launch {
            repo.toggleReaction(
                mediaId = mediaKey,
                mediaType = if (item.source.isSeries) "SERIES" else "MOVIE",
                title = item.title,
                reaction = reaction,
                genres = details.genres.ifEmpty { item.genreIds.map { it.toString() } },
                language = item.originalLanguage.orEmpty(),
                studioOrCast = studioOrCast,
            )
        }
    }

    private data class BaseDetailsMeta(
        val loadState: DetailsLoadState,
        val inWatchlist: Boolean,
        val collectionEntry: MediaCollectionEntry?,
        val historyEntry: PlaybackHistoryEntity?,
        val reaction: ContentReactionType?,
    )

    private data class DetailsExtraState(
        val audio: AudioLanguagePreference,
        val sub: SubtitleLanguagePreference,
        val downloads: List<OfflineDownloadItem>,
        val sheet: DownloadSheetUiState,
        val snackbar: String?,
    )

    class Factory(
        private val source: MediaSource,
        private val exactId: String,
        private val catalogRepository: CatalogRepository,
        private val libraryRepository: LibraryRepository,
        private val playbackResolver: PlaybackResolver? = null,
        private val settingsStore: SecureSettingsStore? = null,
        private val offlineDownloadRepository: OfflineDownloadRepository? = null,
        private val recommendationRepository: RecommendationRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            DetailsViewModel(
                source = source,
                exactId = exactId,
                catalogRepository = catalogRepository,
                libraryRepository = libraryRepository,
                playbackResolver = playbackResolver,
                settingsStore = settingsStore,
                offlineDownloadRepository = offlineDownloadRepository,
                recommendationRepository = recommendationRepository,
            ) as T
    }

    companion object {
        private const val DOWNLOAD_RESOLVE_TIMEOUT_MS: Long = 22_500L
    }
}
