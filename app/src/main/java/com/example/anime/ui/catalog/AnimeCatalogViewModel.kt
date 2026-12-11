package com.example.anime.ui.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStatus
import com.example.core.ScheduleTimeFormatter
import com.example.data.repository.AiringScheduleRepository
import com.example.domain.model.AnimeAiringScheduleEntry
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AnimeSectionUiState(
    val items: List<AnimeItem> = emptyList(),
    val isLoading: Boolean = false,
    val error: AnimeErrorReason? = null,
    val rateLimitRetryAfterSeconds: Int? = null,
)

data class AnimeSearchUiState(
    val query: String = "",
    val selectedGenre: String? = null,
    val selectedStatus: AnimeStatus? = null,
    val results: List<AnimeItem> = emptyList(),
    val isLoading: Boolean = false,
    val hasSearched: Boolean = false,
    val error: AnimeErrorReason? = null,
)

data class AnimeScheduleUiState(
    val entries: List<AnimeAiringScheduleEntry> = emptyList(),
    val selectedDayIndex: Int = ScheduleTimeFormatter.localDayOfWeekIndex(System.currentTimeMillis()),
    val isLoading: Boolean = false,
    val error: AnimeErrorReason? = null,
    val rateLimitRetryAfterSeconds: Int? = null,
)

data class AnimeCatalogUiState(
    val trending: AnimeSectionUiState = AnimeSectionUiState(isLoading = true),
    val topRated: AnimeSectionUiState = AnimeSectionUiState(isLoading = true),
    val airing: AnimeSectionUiState = AnimeSectionUiState(isLoading = true),
    val popularThisSeason: AnimeSectionUiState = AnimeSectionUiState(isLoading = true),
    val isRefreshing: Boolean = false,
    val rateLimitNoticeSeconds: Int? = null,
    val search: AnimeSearchUiState = AnimeSearchUiState(),
    val collection: List<AnimeCollectionEntry> = emptyList(),
    val schedule: AnimeScheduleUiState = AnimeScheduleUiState(),
)

private data class FeedLoadStatus(
    val isLoading: Boolean = false,
    val error: AnimeErrorReason? = null,
    val rateLimitRetryAfterSeconds: Int? = null,
)

private data class FourFeedSections(
    val trending: AnimeSectionUiState,
    val topRated: AnimeSectionUiState,
    val airing: AnimeSectionUiState,
    val popularThisSeason: AnimeSectionUiState,
    val isRefreshing: Boolean,
    val rateLimitNoticeSeconds: Int?,
)

class AnimeCatalogViewModel(
    private val animeRepository: AnimeRepository,
    private val airingScheduleRepository: AiringScheduleRepository? = null,
) : ViewModel() {

    private val feedStatus = MutableStateFlow(
        AnimeFeedSection.entries.associateWith { FeedLoadStatus(isLoading = true) },
    )
    private val isRefreshingFlow = MutableStateFlow(false)
    private val searchStateFlow = MutableStateFlow(AnimeSearchUiState())
    private val scheduleStateFlow = MutableStateFlow(AnimeScheduleUiState())
    private var searchJob: Job? = null

    private val observedFeedsFlow = combine(
        animeRepository.observeFeed(AnimeFeedSection.TRENDING),
        animeRepository.observeFeed(AnimeFeedSection.TOP_RATED),
        animeRepository.observeFeed(AnimeFeedSection.CURRENTLY_AIRING),
        animeRepository.observeFeed(AnimeFeedSection.POPULAR_THIS_SEASON),
    ) { trending, topRated, airing, popularSeason ->
        mapOf(
            AnimeFeedSection.TRENDING to trending,
            AnimeFeedSection.TOP_RATED to topRated,
            AnimeFeedSection.CURRENTLY_AIRING to airing,
            AnimeFeedSection.POPULAR_THIS_SEASON to popularSeason,
        )
    }

    private val feedsFlow = combine(
        observedFeedsFlow,
        feedStatus,
        isRefreshingFlow,
    ) { itemsBySection, statusMap, refreshing ->
        fun sectionState(section: AnimeFeedSection): AnimeSectionUiState {
            val items = itemsBySection[section].orEmpty()
            val status = statusMap[section] ?: FeedLoadStatus()
            return AnimeSectionUiState(
                items = items,
                isLoading = status.isLoading && items.isEmpty(),
                error = status.error,
                rateLimitRetryAfterSeconds = status.rateLimitRetryAfterSeconds,
            )
        }

        val trendingState = sectionState(AnimeFeedSection.TRENDING)
        val topRatedState = sectionState(AnimeFeedSection.TOP_RATED)
        val airingState = sectionState(AnimeFeedSection.CURRENTLY_AIRING)
        val seasonState = sectionState(AnimeFeedSection.POPULAR_THIS_SEASON)
        val maxRetryAfter = listOfNotNull(
            trendingState.rateLimitRetryAfterSeconds,
            topRatedState.rateLimitRetryAfterSeconds,
            airingState.rateLimitRetryAfterSeconds,
            seasonState.rateLimitRetryAfterSeconds,
        ).maxOrNull()

        FourFeedSections(
            trending = trendingState,
            topRated = topRatedState,
            airing = airingState,
            popularThisSeason = seasonState,
            isRefreshing = refreshing,
            rateLimitNoticeSeconds = maxRetryAfter,
        )
    }

    val uiState: StateFlow<AnimeCatalogUiState> = combine(
        feedsFlow,
        searchStateFlow,
        animeRepository.observeCollection(),
        scheduleStateFlow,
    ) { sections, searchState, collection, scheduleState ->
        AnimeCatalogUiState(
            trending = sections.trending,
            topRated = sections.topRated,
            airing = sections.airing,
            popularThisSeason = sections.popularThisSeason,
            isRefreshing = sections.isRefreshing,
            rateLimitNoticeSeconds = sections.rateLimitNoticeSeconds,
            search = searchState,
            collection = collection,
            schedule = scheduleState,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AnimeCatalogUiState(),
    )

    init {
        refreshFeeds(forceRefresh = false)
        loadSchedule(forceRefresh = false)
    }

    fun onScheduleDaySelected(dayIndex: Int) {
        val safeDay = dayIndex.coerceIn(0, 6)
        scheduleStateFlow.update { it.copy(selectedDayIndex = safeDay) }
    }

    fun loadSchedule(forceRefresh: Boolean = true) {
        val repo = airingScheduleRepository ?: return
        viewModelScope.launch {
            scheduleStateFlow.update { it.copy(isLoading = true, error = null) }
            when (val result = repo.getAnime7DayScheduleResult(forceRefresh = forceRefresh)) {
                is AnimeServiceResult.Success -> {
                    scheduleStateFlow.update {
                        it.copy(
                            entries = result.data,
                            isLoading = false,
                            error = null,
                            rateLimitRetryAfterSeconds = result.rateLimitedRetryAfterSeconds,
                        )
                    }
                }

                is AnimeServiceResult.Failure -> {
                    scheduleStateFlow.update {
                        it.copy(
                            isLoading = false,
                            error = result.reason,
                            rateLimitRetryAfterSeconds = result.retryAfterSeconds,
                        )
                    }
                }
            }
        }
    }

    fun refreshFeeds(forceRefresh: Boolean = true) {
        viewModelScope.launch {
            if (forceRefresh) isRefreshingFlow.value = true
            AnimeFeedSection.entries.map { section ->
                async { loadSection(section, forceRefresh) }
            }.awaitAll()
            isRefreshingFlow.value = false
        }
    }

    fun retrySection(section: AnimeFeedSection) {
        viewModelScope.launch {
            loadSection(section, forceRefresh = true)
        }
    }

    private suspend fun loadSection(section: AnimeFeedSection, forceRefresh: Boolean) {
        feedStatus.update { it + (section to FeedLoadStatus(isLoading = true)) }
        val result = animeRepository.loadFeed(section, forceRefresh = forceRefresh)
        val next = when (result) {
            is AnimeServiceResult.Success -> FeedLoadStatus(
                isLoading = false,
                rateLimitRetryAfterSeconds = result.rateLimitedRetryAfterSeconds,
            )

            is AnimeServiceResult.Failure -> FeedLoadStatus(
                isLoading = false,
                error = result.reason,
                rateLimitRetryAfterSeconds = if (result.reason == AnimeErrorReason.RATE_LIMITED) {
                    result.retryAfterSeconds
                } else {
                    null
                },
            )
        }
        feedStatus.update { it + (section to next) }
    }

    fun onSearchQueryChange(newQuery: String) {
        searchStateFlow.update { it.copy(query = newQuery, error = null) }
        triggerSearch(immediate = false)
    }

    fun onGenreFilterChange(genre: String?) {
        searchStateFlow.update { it.copy(selectedGenre = genre, error = null) }
        triggerSearch(immediate = true)
    }

    fun onStatusFilterChange(status: AnimeStatus?) {
        searchStateFlow.update { it.copy(selectedStatus = status, error = null) }
        triggerSearch(immediate = true)
    }

    fun retrySearch() {
        triggerSearch(immediate = true)
    }

    private fun triggerSearch(immediate: Boolean) {
        val current = searchStateFlow.value
        val hasCriteria = current.query.isNotBlank() ||
            current.selectedGenre != null ||
            current.selectedStatus != null

        if (!hasCriteria) {
            searchJob?.cancel()
            searchStateFlow.update {
                it.copy(results = emptyList(), isLoading = false, hasSearched = false, error = null)
            }
            return
        }

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (!immediate) delay(400L)
            searchStateFlow.update { it.copy(isLoading = true, error = null) }
            val result = animeRepository.searchAnime(
                AnimeSearchFilter(
                    query = current.query,
                    genre = current.selectedGenre,
                    status = current.selectedStatus,
                ),
            )
            when (result) {
                is AnimeServiceResult.Success -> searchStateFlow.update {
                    it.copy(
                        results = result.data,
                        isLoading = false,
                        hasSearched = true,
                        error = null,
                    )
                }

                is AnimeServiceResult.Failure -> searchStateFlow.update {
                    it.copy(
                        results = emptyList(),
                        isLoading = false,
                        hasSearched = true,
                        error = result.reason,
                    )
                }
            }
        }
    }

    fun updateCollectionStatus(entry: AnimeCollectionEntry, status: AnimeCollectionStatus) {
        viewModelScope.launch {
            animeRepository.saveToCollection(
                item = AnimeItem(
                    anilistId = entry.anilistId,
                    title = entry.title,
                    coverImageUrl = entry.coverImageUrl,
                    bannerImageUrl = entry.bannerImageUrl,
                    episodeCount = entry.totalEpisodes,
                ),
                status = status,
            )
        }
    }

    fun removeFromCollection(anilistId: Int) {
        viewModelScope.launch {
            animeRepository.removeFromCollection(anilistId)
        }
    }

    class Factory(
        private val animeRepository: AnimeRepository,
        private val airingScheduleRepository: AiringScheduleRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AnimeCatalogViewModel(animeRepository, airingScheduleRepository) as T
    }
}
