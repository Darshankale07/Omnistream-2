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
    val selectedDayIndex: Int = ScheduleTimeFormatter.istDayOfWeekIndex(System.currentTimeMillis()),
    val isLoading: Boolean = false,
)

data class AnimeCatalogUiState(
    val trending: AnimeSectionUiState = AnimeSectionUiState(isLoading = true),
    val topRated: AnimeSectionUiState = AnimeSectionUiState(isLoading = true),
    val airing: AnimeSectionUiState = AnimeSectionUiState(isLoading = true),
    val isRefreshing: Boolean = false,
    val search: AnimeSearchUiState = AnimeSearchUiState(),
    val collection: List<AnimeCollectionEntry> = emptyList(),
    val schedule: AnimeScheduleUiState = AnimeScheduleUiState(),
)

private data class FeedLoadStatus(
    val isLoading: Boolean = false,
    val error: AnimeErrorReason? = null,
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

    private val feedsFlow = combine(
        animeRepository.observeFeed(AnimeFeedSection.TRENDING),
        animeRepository.observeFeed(AnimeFeedSection.TOP_RATED),
        animeRepository.observeFeed(AnimeFeedSection.CURRENTLY_AIRING),
        feedStatus,
        isRefreshingFlow,
    ) { trending, topRated, airing, statusMap, refreshing ->
        fun sectionState(section: AnimeFeedSection, items: List<AnimeItem>): AnimeSectionUiState {
            val status = statusMap[section] ?: FeedLoadStatus()
            return AnimeSectionUiState(
                items = items,
                isLoading = status.isLoading && items.isEmpty(),
                error = status.error,
            )
        }
        Triple(
            sectionState(AnimeFeedSection.TRENDING, trending),
            sectionState(AnimeFeedSection.TOP_RATED, topRated),
            sectionState(AnimeFeedSection.CURRENTLY_AIRING, airing),
        ) to refreshing
    }

    val uiState: StateFlow<AnimeCatalogUiState> = combine(
        feedsFlow,
        searchStateFlow,
        animeRepository.observeCollection(),
        scheduleStateFlow,
    ) { (sections, refreshing), searchState, collection, scheduleState ->
        AnimeCatalogUiState(
            trending = sections.first,
            topRated = sections.second,
            airing = sections.third,
            isRefreshing = refreshing,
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
            scheduleStateFlow.update { it.copy(isLoading = true) }
            val entries = repo.getAnime7DaySchedule(forceRefresh = forceRefresh)
            scheduleStateFlow.update {
                it.copy(
                    entries = entries,
                    isLoading = false,
                )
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
            is AnimeServiceResult.Success -> FeedLoadStatus(isLoading = false)
            is AnimeServiceResult.Failure -> FeedLoadStatus(isLoading = false, error = result.reason)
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
