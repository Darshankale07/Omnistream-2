package com.example.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.data.repository.CatalogRepository
import com.example.data.repository.ProgressiveSearchEngine
import com.example.data.repository.RecommendationRepository
import com.example.data.repository.RepoResult
import com.example.data.repository.SearchCategory
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.HomeSection
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.recommendation.HybridRecommendationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SearchResultTab(val label: String) {
    ALL("All"),
    MOVIES("Movies"),
    SERIES("Series"),
    ANIME("Anime"),
    FREE("Free"),
}

data class SearchUiState(
    val query: String = "",
    val selectedTab: SearchResultTab = SearchResultTab.ALL,
    val selectedCategory: SearchCategory = SearchCategory.MOVIES,
    val selectedLanguage: LanguageFilterOption = LanguageFilterOption.ALL,
    val selectedGenre: GenreFilterOption = GenreFilterOption.ALL,
    val results: List<MediaItem> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val trendingShowcase: List<MediaItem> = emptyList(),
    val popularSearches: List<String> = DEFAULT_POPULAR_SEARCHES,
    val isLoading: Boolean = false,
    val hasSearched: Boolean = false,
    val error: FriendlyError? = null,
) {
    val hasActiveFilters: Boolean
        get() = selectedCategory != SearchCategory.FREE &&
            (selectedLanguage != LanguageFilterOption.ALL || selectedGenre != GenreFilterOption.ALL)

    val filteredResults: List<MediaItem>
        get() = when (selectedTab) {
            SearchResultTab.ALL -> results
            SearchResultTab.MOVIES -> results.filter { it.source.isMovie }
            SearchResultTab.SERIES -> results.filter { it.source.isSeries }
            SearchResultTab.ANIME -> results.filter { it.source == MediaSource.ANIME }
            SearchResultTab.FREE -> results.filter { it.source == MediaSource.ARCHIVE_MOVIE }
        }

    companion object {
        val DEFAULT_POPULAR_SEARCHES = listOf(
            "Interstellar",
            "Breaking Bad",
            "Attack on Titan",
            "Dune",
            "Stranger Things",
            "One Piece",
            "Inception",
            "Jujutsu Kaisen",
        )
    }
}

class SearchViewModel(
    private val catalogRepository: CatalogRepository,
    private val progressiveSearchEngine: ProgressiveSearchEngine? = null,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val settingsStore: SecureSettingsStore? = null,
    private val recommendationRepository: RecommendationRepository? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    init {
        if (settingsStore != null) {
            viewModelScope.launch {
                settingsStore.recentSearches.collect { recent ->
                    _uiState.update { it.copy(recentSearches = recent) }
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                catalogRepository.observeHomeSection(HomeSection.TRENDING).collect { items ->
                    if (items.isNotEmpty()) {
                        _uiState.update { it.copy(trendingShowcase = items.take(12)) }
                    }
                }
            }
        }
    }

    fun onQueryChange(newQuery: String) {
        _uiState.update { it.copy(query = newQuery, error = null) }
        val state = _uiState.value
        scheduleSearch(
            query = newQuery,
            category = state.selectedCategory,
            tab = state.selectedTab,
            language = state.selectedLanguage,
            genre = state.selectedGenre,
            immediate = false,
        )
    }

    fun submitQuery(query: String) {
        val clean = query.trim()
        _uiState.update { it.copy(query = clean, error = null) }
        if (clean.length >= 2) {
            viewModelScope.launch {
                settingsStore?.recordRecentSearch(clean)
                recommendationRepository?.recordSearchRefinement(clean)
            }
        }
        val state = _uiState.value
        scheduleSearch(
            query = clean,
            category = state.selectedCategory,
            tab = state.selectedTab,
            language = state.selectedLanguage,
            genre = state.selectedGenre,
            immediate = true,
        )
    }

    fun clearRecentSearches() {
        viewModelScope.launch {
            settingsStore?.clearRecentSearches()
        }
    }

    fun onTabSelected(tab: SearchResultTab) {
        if (_uiState.value.selectedTab == tab) return
        val mappedCategory = when (tab) {
            SearchResultTab.ALL -> SearchCategory.MOVIES
            SearchResultTab.MOVIES -> SearchCategory.MOVIES
            SearchResultTab.SERIES -> SearchCategory.TV
            SearchResultTab.ANIME -> SearchCategory.MOVIES
            SearchResultTab.FREE -> SearchCategory.FREE
        }
        _uiState.update {
            it.copy(
                selectedTab = tab,
                selectedCategory = mappedCategory,
                error = null,
            )
        }
        val state = _uiState.value
        if (state.query.isNotBlank()) {
            scheduleSearch(
                query = state.query,
                category = mappedCategory,
                tab = tab,
                language = state.selectedLanguage,
                genre = state.selectedGenre,
                immediate = true,
            )
        }
    }

    fun onCategoryChange(category: SearchCategory) {
        if (_uiState.value.selectedCategory == category) return
        val mappedTab = when (category) {
            SearchCategory.MOVIES -> SearchResultTab.MOVIES
            SearchCategory.TV -> SearchResultTab.SERIES
            SearchCategory.FREE -> SearchResultTab.FREE
        }
        _uiState.update {
            it.copy(
                selectedCategory = category,
                selectedTab = mappedTab,
                results = emptyList(),
                error = null,
            )
        }
        val state = _uiState.value
        scheduleSearch(
            query = state.query,
            category = category,
            tab = mappedTab,
            language = state.selectedLanguage,
            genre = state.selectedGenre,
            immediate = true,
        )
    }

    fun onLanguageSelected(language: LanguageFilterOption) {
        val next = if (_uiState.value.selectedLanguage == language) {
            LanguageFilterOption.ALL
        } else {
            language
        }
        _uiState.update { it.copy(selectedLanguage = next, error = null) }
        val state = _uiState.value
        scheduleSearch(
            query = state.query,
            category = state.selectedCategory,
            tab = state.selectedTab,
            language = next,
            genre = state.selectedGenre,
            immediate = true,
        )
    }

    fun onGenreSelected(genre: GenreFilterOption) {
        val next = if (_uiState.value.selectedGenre == genre) {
            GenreFilterOption.ALL
        } else {
            genre
        }
        _uiState.update { it.copy(selectedGenre = next, error = null) }
        val state = _uiState.value
        scheduleSearch(
            query = state.query,
            category = state.selectedCategory,
            tab = state.selectedTab,
            language = state.selectedLanguage,
            genre = next,
            immediate = true,
        )
    }

    fun clearFilters() {
        _uiState.update {
            it.copy(
                selectedLanguage = LanguageFilterOption.ALL,
                selectedGenre = GenreFilterOption.ALL,
                error = null,
            )
        }
        val state = _uiState.value
        scheduleSearch(
            query = state.query,
            category = state.selectedCategory,
            tab = state.selectedTab,
            language = LanguageFilterOption.ALL,
            genre = GenreFilterOption.ALL,
            immediate = true,
        )
    }

    fun retry() {
        val state = _uiState.value
        scheduleSearch(
            query = state.query,
            category = state.selectedCategory,
            tab = state.selectedTab,
            language = state.selectedLanguage,
            genre = state.selectedGenre,
            immediate = true,
        )
    }

    fun onResultClicked(item: MediaItem) {
        val q = _uiState.value.query.trim()
        viewModelScope.launch {
            if (q.length >= 2) {
                settingsStore?.recordRecentSearch(q)
                recommendationRepository?.recordSearchRefinement(q)
            }
            recommendationRepository?.recordCardDwell(item, dwellMs = 3_500L)
        }
    }

    private fun scheduleSearch(
        query: String,
        category: SearchCategory,
        tab: SearchResultTab,
        language: LanguageFilterOption,
        genre: GenreFilterOption,
        immediate: Boolean,
    ) {
        val hasFilters = category != SearchCategory.FREE &&
            (language != LanguageFilterOption.ALL || genre != GenreFilterOption.ALL)
        if (query.isBlank() && !hasFilters) {
            searchJob?.cancel()
            _uiState.update {
                it.copy(
                    results = emptyList(),
                    isLoading = false,
                    hasSearched = false,
                    error = null,
                )
            }
            return
        }

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (!immediate) delay(debounceMs)
            _uiState.update { it.copy(isLoading = true, error = null) }

            val engine = progressiveSearchEngine
            if (engine != null && query.isNotBlank()) {
                var receivedAnyBatch = false
                try {
                    val effectiveCategory = when (tab) {
                        SearchResultTab.SERIES -> SearchCategory.TV
                        SearchResultTab.FREE -> SearchCategory.FREE
                        else -> category
                    }
                    engine.searchProgressively(
                        rawQuery = query,
                        category = effectiveCategory,
                        language = language,
                        genre = genre,
                    ).collect { batch ->
                        receivedAnyBatch = true
                        val ranked = HybridRecommendationEngine.rankSearchResults(query, batch)
                        _uiState.update {
                            it.copy(
                                results = ranked,
                                hasSearched = true,
                                error = null,
                            )
                        }
                    }
                    if (!receivedAnyBatch) {
                        _uiState.update { it.copy(results = emptyList(), hasSearched = true) }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    if (!receivedAnyBatch) {
                        _uiState.update {
                            it.copy(
                                results = emptyList(),
                                hasSearched = true,
                                error = FriendlyError.NETWORK,
                            )
                        }
                    }
                } finally {
                    _uiState.update { it.copy(isLoading = false, hasSearched = true) }
                }
            } else {
                try {
                    when (val result = catalogRepository.search(category, query, language, genre)) {
                        is RepoResult.Success -> {
                            val ranked = if (query.isNotBlank()) {
                                HybridRecommendationEngine.rankSearchResults(query, result.data)
                            } else {
                                result.data
                            }
                            _uiState.update {
                                it.copy(
                                    results = ranked,
                                    hasSearched = true,
                                    error = null,
                                )
                            }
                        }

                        RepoResult.MissingTmdbKey -> _uiState.update {
                            it.copy(
                                results = emptyList(),
                                hasSearched = true,
                                error = FriendlyError.NETWORK,
                            )
                        }

                        is RepoResult.Error -> _uiState.update {
                            it.copy(
                                results = emptyList(),
                                hasSearched = true,
                                error = result.error,
                            )
                        }
                    }
                } finally {
                    _uiState.update { it.copy(isLoading = false, hasSearched = true) }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 350L
    }

    class Factory(
        private val catalogRepository: CatalogRepository,
        private val progressiveSearchEngine: ProgressiveSearchEngine? = null,
        private val settingsStore: SecureSettingsStore? = null,
        private val recommendationRepository: RecommendationRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SearchViewModel(
                catalogRepository = catalogRepository,
                progressiveSearchEngine = progressiveSearchEngine,
                settingsStore = settingsStore,
                recommendationRepository = recommendationRepository,
            ) as T
    }
}
