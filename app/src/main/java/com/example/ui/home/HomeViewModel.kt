package com.example.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.core.AppUpdateInfo
import com.example.core.AppUpdateRepository
import com.example.core.AppUpdateUiState
import com.example.core.ApkInstallLaunchResult
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.data.repository.RecommendationRepository
import com.example.data.repository.RepoResult
import com.example.data.repository.SearchCategory
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ContinueWatchingEntry
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.HomeSection
import com.example.domain.model.IptvLanguageFilter
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaItem
import com.example.domain.recommendation.BecauseYouLovedRow
import com.example.domain.recommendation.HybridRecommendationEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface HomeContinueWatchingItem {
    val stableKey: String
    val sortTimestamp: Long

    data class Movie(val entry: ContinueWatchingEntry) : HomeContinueWatchingItem {
        override val stableKey: String = "cw_movie_${entry.item.mediaKey}"
        override val sortTimestamp: Long = entry.lastWatchedAt
    }

    data class Series(val entry: MediaCollectionEntry) : HomeContinueWatchingItem {
        override val stableKey: String = "cw_series_${entry.mediaKey}"
        override val sortTimestamp: Long = entry.updatedAt
    }

    data class Anime(val entry: AnimeCollectionEntry) : HomeContinueWatchingItem {
        override val stableKey: String = "cw_anime_${entry.anilistId}"
        override val sortTimestamp: Long = entry.updatedAt
    }
}

data class HomeSectionState(
    val items: List<MediaItem> = emptyList(),
    val isLoading: Boolean = false,
    val error: FriendlyError? = null,
)

data class HomeFilterState(
    val category: SearchCategory = SearchCategory.MOVIES,
    val language: LanguageFilterOption = LanguageFilterOption.ALL,
    val genre: GenreFilterOption = GenreFilterOption.ALL,
    val section: HomeSectionState = HomeSectionState(),
) {
    val isActive: Boolean
        get() = language != LanguageFilterOption.ALL || genre != GenreFilterOption.ALL
}

data class HomeRegionalRowsState(
    val hindiBollywood: HomeSectionState = HomeSectionState(isLoading = true),
    val southIndianHits: HomeSectionState = HomeSectionState(isLoading = true),
    val hollywood: HomeSectionState = HomeSectionState(isLoading = true),
    val kDramas: HomeSectionState = HomeSectionState(isLoading = true),
)

data class HomeUiState(
    val heroItems: List<MediaItem> = emptyList(),
    val top10Today: List<MediaItem> = emptyList(),
    val becauseYouLovedTitle: String? = null,
    val becauseYouLovedItems: List<MediaItem> = emptyList(),
    val forYouItems: List<MediaItem> = emptyList(),
    val moreDiscoverItems: List<MediaItem> = emptyList(),
    val isLoadingMore: Boolean = false,
    val hasMorePages: Boolean = true,
    val savedMediaKeys: Set<String> = emptySet(),
    val continueWatching: List<HomeContinueWatchingItem> = emptyList(),
    val filterState: HomeFilterState = HomeFilterState(),
    val trending: HomeSectionState = HomeSectionState(isLoading = true),
    val popular: HomeSectionState = HomeSectionState(isLoading = true),
    val hindiBollywood: HomeSectionState = HomeSectionState(isLoading = true),
    val southIndianHits: HomeSectionState = HomeSectionState(isLoading = true),
    val hollywood: HomeSectionState = HomeSectionState(isLoading = true),
    val kDramas: HomeSectionState = HomeSectionState(isLoading = true),
    val topAnime: List<AnimeItem> = emptyList(),
    val imdbTopCharts: HomeSectionState = HomeSectionState(isLoading = true),
    val freeToWatch: HomeSectionState = HomeSectionState(isLoading = true),
    val liveTv: HomeSectionState = HomeSectionState(isLoading = true),
    val liveTvLanguageFilter: IptvLanguageFilter = IptvLanguageFilter.ALL,
    val preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.AUTO,
    val isFamilyMode: Boolean = false,
    val isRefreshing: Boolean = false,
)

private data class SectionNetworkStatus(
    val isLoading: Boolean = false,
    val error: FriendlyError? = null,
)

private data class HomePersonalizationOverlay(
    val becauseYouLoved: BecauseYouLovedRow?,
    val notForMeIds: Set<String>,
    val preferredAudioLanguage: AudioLanguagePreference,
    val isFamilyMode: Boolean,
)

private data class HomeDiscoveryOverlay(
    val liveFilter: IptvLanguageFilter,
    val liveFiltered: HomeSectionState?,
    val refreshing: Boolean,
    val regional: HomeRegionalRowsState,
    val topAnime: List<AnimeItem>,
    val savedMediaKeys: Set<String>,
    val rankedForYou: List<MediaItem>,
    val moreDiscover: List<MediaItem>,
    val isLoadingMore: Boolean,
    val hasMorePages: Boolean,
    val personalization: HomePersonalizationOverlay,
)

class HomeViewModel(
    private val catalogRepository: CatalogRepository,
    private val libraryRepository: LibraryRepository,
    private val animeRepository: AnimeRepository,
    private val settingsStore: SecureSettingsStore,
    private val recommendationRepository: RecommendationRepository? = null,
    private val appUpdateRepository: AppUpdateRepository? = null,
) : ViewModel() {

    val updateState: StateFlow<AppUpdateUiState> =
        appUpdateRepository?.state ?: MutableStateFlow(AppUpdateUiState.Idle)

    private val sectionStatus = MutableStateFlow(
        HomeSection.entries.associateWith { SectionNetworkStatus(isLoading = true) },
    )
    private val filterStateFlow = MutableStateFlow(HomeFilterState())
    private val regionalStatusFlow = MutableStateFlow(RegionalNetworkStatus())
    private val liveTvFilterFlow = MutableStateFlow(IptvLanguageFilter.ALL)
    private val liveTvFilteredSectionFlow = MutableStateFlow<HomeSectionState?>(null)
    private val isRefreshingFlow = MutableStateFlow(false)
    private val rankedForYouFlow = MutableStateFlow<List<MediaItem>>(emptyList())
    private val becauseYouLovedFlow = MutableStateFlow<BecauseYouLovedRow?>(null)
    private val moreDiscoverFlow = MutableStateFlow<List<MediaItem>>(emptyList())
    private val isLoadingMoreFlow = MutableStateFlow(false)
    private val hasMorePagesFlow = MutableStateFlow(true)
    private var nextDiscoverGenreIdx = 0
    private var becauseYouLovedRotationSeed = 0
    private var filterJob: Job? = null
    private var liveTvFilterJob: Job? = null

    private val cachedRowsFlow = combine(
        catalogRepository.observeHomeSection(HomeSection.TRENDING),
        catalogRepository.observeHomeSection(HomeSection.POPULAR),
        catalogRepository.observeHomeSection(HomeSection.IMDB_TOP_CHARTS),
        catalogRepository.observeHomeSection(HomeSection.FREE_TO_WATCH),
        catalogRepository.observeHomeSection(HomeSection.LIVE_TV),
    ) { trending, popular, imdbCharts, free, live ->
        mapOf(
            HomeSection.TRENDING to trending,
            HomeSection.POPULAR to popular,
            HomeSection.IMDB_TOP_CHARTS to imdbCharts,
            HomeSection.FREE_TO_WATCH to free,
            HomeSection.LIVE_TV to live,
        )
    }

    private val regionalRowsFlow = combine(
        catalogRepository.observeCachedSectionKey(REGIONAL_KEY_HINDI),
        catalogRepository.observeCachedSectionKey(REGIONAL_KEY_SOUTH_INDIAN),
        catalogRepository.observeCachedSectionKey(REGIONAL_KEY_HOLLYWOOD),
        catalogRepository.observeCachedSectionKey(REGIONAL_KEY_KDRAMAS),
        regionalStatusFlow,
    ) { hindi, south, hollywood, kdramas, status ->
        HomeRegionalRowsState(
            hindiBollywood = HomeSectionState(
                items = hindi,
                isLoading = status.isLoading && hindi.isEmpty(),
                error = if (hindi.isEmpty()) status.hindiError else null,
            ),
            southIndianHits = HomeSectionState(
                items = south,
                isLoading = status.isLoading && south.isEmpty(),
                error = if (south.isEmpty()) status.southError else null,
            ),
            hollywood = HomeSectionState(
                items = hollywood,
                isLoading = status.isLoading && hollywood.isEmpty(),
                error = if (hollywood.isEmpty()) status.hollywoodError else null,
            ),
            kDramas = HomeSectionState(
                items = kdramas,
                isLoading = status.isLoading && kdramas.isEmpty(),
                error = if (kdramas.isEmpty()) status.kDramaError else null,
            ),
        )
    }

    /**
     * Strictly driven by `playback_history` (Movies, Series, and Anime).
     * Never reads or mutates `watchlist` / `media_collection` / `anime_collection`.
     */
    private val unifiedContinueWatchingFlow = combine(
        libraryRepository.continueWatching,
        animeRepository.observeRecentlyWatchedAnime(),
    ) { historyEntries, animeEntries ->
        val items = mutableListOf<HomeContinueWatchingItem>()
        val seenMediaKeys = mutableSetOf<String>()

        historyEntries
            .filter { !it.item.source.isAnime }
            .forEach { entry ->
                if (seenMediaKeys.add(entry.item.mediaKey)) {
                    if (entry.item.source.isSeries) {
                        items += HomeContinueWatchingItem.Series(
                            MediaCollectionEntry(
                                mediaKey = entry.item.mediaKey,
                                exactId = entry.item.exactId,
                                source = entry.item.source,
                                category = com.example.domain.model.MediaCollectionCategory.SERIES,
                                title = entry.item.title,
                                subtitle = entry.item.subtitle,
                                posterUrl = entry.item.posterUrl,
                                backdropUrl = entry.item.backdropUrl,
                                year = entry.item.year,
                                rating = entry.item.rating,
                                status = com.example.domain.model.MediaCollectionStatus.WATCHING,
                                lastWatchedSeason = (entry.seasonNumber ?: 1).coerceAtLeast(1),
                                lastWatchedEpisode = (entry.episodeNumber ?: 1).coerceAtLeast(1),
                                lastPositionMs = entry.positionMs,
                                lastDurationMs = entry.durationMs,
                                updatedAt = entry.lastWatchedAt,
                            ),
                        )
                    } else {
                        items += HomeContinueWatchingItem.Movie(entry)
                    }
                }
            }

        animeEntries.forEach { entry ->
            items += HomeContinueWatchingItem.Anime(entry)
        }

        items.sortedByDescending { it.sortTimestamp }
    }

    private val savedKeysFlow = libraryRepository.watchlist.let { flow ->
        combine(flow) { arrays ->
            arrays[0].map { it.mediaKey }.toSet()
        }
    }

    private val paginationOverlayFlow = combine(
        rankedForYouFlow,
        moreDiscoverFlow,
        isLoadingMoreFlow,
        hasMorePagesFlow,
    ) { forYou, more, loadingMore, hasMore ->
        Triple(forYou, more, loadingMore to hasMore)
    }

    private val personalizationOverlayFlow = combine(
        becauseYouLovedFlow,
        recommendationRepository?.observeNotForMeIds() ?: flowOf(emptySet()),
        settingsStore.moviesSeriesAudioLanguage,
        settingsStore.parentalLockEnabled,
    ) { becauseYouLoved, notForMeIds, preferredLang, isFamilyMode ->
        HomePersonalizationOverlay(
            becauseYouLoved = if (isFamilyMode) null else becauseYouLoved,
            notForMeIds = if (isFamilyMode) emptySet() else notForMeIds,
            preferredAudioLanguage = preferredLang,
            isFamilyMode = isFamilyMode,
        )
    }

    private val discoveryOverlayFlow = combine(
        liveTvFilterFlow,
        liveTvFilteredSectionFlow,
        isRefreshingFlow,
        regionalRowsFlow,
        combine(
            animeRepository.observeFeed(AnimeFeedSection.TRENDING),
            savedKeysFlow,
            paginationOverlayFlow,
            personalizationOverlayFlow,
        ) { topAnime, savedKeys, paging, personalization ->
            Pair(topAnime to savedKeys, paging to personalization)
        },
    ) { liveFilter, filteredSection, refreshing, regional, combinedTail ->
        val (topAnime, savedKeys) = combinedTail.first
        val (paging, personalization) = combinedTail.second
        HomeDiscoveryOverlay(
            liveFilter = liveFilter,
            liveFiltered = filteredSection,
            refreshing = refreshing,
            regional = regional,
            topAnime = topAnime,
            savedMediaKeys = savedKeys,
            rankedForYou = paging.first,
            moreDiscover = paging.second,
            isLoadingMore = paging.third.first,
            hasMorePages = paging.third.second,
            personalization = personalization,
        )
    }

    val uiState: StateFlow<HomeUiState> = combine(
        unifiedContinueWatchingFlow,
        filterStateFlow,
        cachedRowsFlow,
        sectionStatus,
        discoveryOverlayFlow,
    ) { continueWatching, filterState, cached, statusMap, overlay ->
        val blocked = overlay.personalization.notForMeIds
        fun List<MediaItem>.withoutHidden(): List<MediaItem> =
            HybridRecommendationEngine.filterNotForMe(this, blocked)

        fun HomeSectionState.withoutHidden(): HomeSectionState =
            copy(items = items.withoutHidden())

        fun buildSection(section: HomeSection): HomeSectionState {
            val items = cached[section].orEmpty().withoutHidden()
            val status = statusMap[section] ?: SectionNetworkStatus()
            return HomeSectionState(
                items = items,
                isLoading = status.isLoading && items.isEmpty(),
                error = if (items.isEmpty()) status.error else null,
            )
        }
        val trendingState = buildSection(HomeSection.TRENDING)
        val popularState = buildSection(HomeSection.POPULAR)
        val imdbState = buildSection(HomeSection.IMDB_TOP_CHARTS)
        val effectiveLiveTv = if (overlay.liveFilter == IptvLanguageFilter.ALL || overlay.liveFiltered == null) {
            buildSection(HomeSection.LIVE_TV)
        } else {
            overlay.liveFiltered
        }
        val cleanForYou = overlay.rankedForYou.withoutHidden()
        val heroPool = (cleanForYou + trendingState.items + popularState.items)
            .distinctBy { it.mediaKey }
            .filter { !it.backdropUrl.isNullOrBlank() || !it.posterUrl.isNullOrBlank() }
        val heroItems = heroPool.take(6)

        val top10Today = (trendingState.items + imdbState.items + popularState.items)
            .distinctBy { it.mediaKey }
            .take(10)

        val becauseRow = overlay.personalization.becauseYouLoved?.let { row ->
            val cleanItems = row.items.withoutHidden()
            if (cleanItems.isEmpty()) null else row.copy(items = cleanItems)
        }

        HomeUiState(
            heroItems = heroItems,
            top10Today = top10Today,
            becauseYouLovedTitle = becauseRow?.sourceTitle,
            becauseYouLovedItems = becauseRow?.items.orEmpty(),
            forYouItems = cleanForYou,
            moreDiscoverItems = overlay.moreDiscover.withoutHidden(),
            isLoadingMore = overlay.isLoadingMore,
            hasMorePages = overlay.hasMorePages,
            savedMediaKeys = overlay.savedMediaKeys,
            continueWatching = continueWatching,
            filterState = filterState,
            trending = trendingState,
            popular = popularState,
            hindiBollywood = overlay.regional.hindiBollywood.withoutHidden(),
            southIndianHits = overlay.regional.southIndianHits.withoutHidden(),
            hollywood = overlay.regional.hollywood.withoutHidden(),
            kDramas = overlay.regional.kDramas.withoutHidden(),
            topAnime = overlay.topAnime,
            imdbTopCharts = imdbState,
            freeToWatch = buildSection(HomeSection.FREE_TO_WATCH),
            liveTv = effectiveLiveTv,
            liveTvLanguageFilter = overlay.liveFilter,
            preferredAudioLanguage = overlay.personalization.preferredAudioLanguage,
            isFamilyMode = overlay.personalization.isFamilyMode,
            isRefreshing = overlay.refreshing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(),
    )

    init {
        refreshAll(userInitiated = false)
        // Automatically refresh TMDB rows if the user adds or changes an optional developer TMDB key
        viewModelScope.launch {
            var previousKeyState: Boolean? = null
            settingsStore.hasTmdbKey.collect { hasKey ->
                if (previousKeyState != null && previousKeyState != hasKey) {
                    refreshSection(HomeSection.TRENDING)
                    refreshSection(HomeSection.POPULAR)
                    refreshSection(HomeSection.IMDB_TOP_CHARTS)
                    refreshRegionalRows()
                    if (filterStateFlow.value.isActive) {
                        loadFilteredCatalog()
                    }
                }
                previousKeyState = hasKey
            }
        }
        // Recompute personalization & "Because You Loved" whenever reactions, Family Mode, language, or reset changes
        if (recommendationRepository != null) {
            viewModelScope.launch {
                combine(
                    recommendationRepository.observeAllReactions(),
                    recommendationRepository.resetVersion,
                    settingsStore.parentalLockEnabled,
                    settingsStore.moviesSeriesAudioLanguage,
                ) { reactions, resetVer, familyMode, lang ->
                    Triple(reactions.size to reactions.firstOrNull()?.updatedAt, resetVer, familyMode to lang)
                }.collect {
                    recomputeForYouRanking()
                }
            }
        }
    }

    fun toggleHeroMyList(item: MediaItem) {
        viewModelScope.launch {
            val nowSaved = libraryRepository.toggleWatchlist(item)
            if (nowSaved) {
                recommendationRepository?.recordWatchlistBoost(item)
            }
        }
    }

    fun onMediaItemOpened(item: MediaItem) {
        viewModelScope.launch {
            recommendationRepository?.recordCardDwell(item, dwellMs = 3_000L)
        }
    }

    fun startAppUpdateDownload(info: AppUpdateInfo) {
        val repo = appUpdateRepository ?: return
        viewModelScope.launch {
            val result = repo.downloadUpdateApk(info)
            if (result is AppUpdateUiState.ReadyToInstall) {
                repo.installDownloadedApk(result.apkFile)
            }
        }
    }

    fun cancelAppUpdateDownload() {
        appUpdateRepository?.cancelDownload()
    }

    fun openInstallPermissionSettings() {
        appUpdateRepository?.openInstallPermissionSettings()
    }

    fun onResumeCheckAppUpdatePermission() {
        val repo = appUpdateRepository ?: return
        val ready = repo.onResumeCheckInstallPermission() ?: return
        repo.installDownloadedApk(ready.apkFile)
    }

    fun installDownloadedUpdate(apkFile: java.io.File): ApkInstallLaunchResult? {
        return appUpdateRepository?.installDownloadedApk(apkFile)
    }

    fun dismissUpdateBanner() {
        viewModelScope.launch {
            appUpdateRepository?.dismissBannerForCurrentUpdate()
        }
    }

    fun removeContinueWatchingItem(item: HomeContinueWatchingItem) {
        viewModelScope.launch {
            when (item) {
                is HomeContinueWatchingItem.Movie -> {
                    libraryRepository.removeHistoryItem(item.entry.item.mediaKey)
                }
                is HomeContinueWatchingItem.Series -> {
                    libraryRepository.removeHistoryItem(item.entry.mediaKey)
                }
                is HomeContinueWatchingItem.Anime -> {
                    animeRepository.removeFromContinueWatching(item.entry.anilistId)
                }
            }
        }
    }

    fun loadMoreCatalog() {
        if (isLoadingMoreFlow.value || !hasMorePagesFlow.value) return
        val genres = GenreFilterOption.entries.filter { it != GenreFilterOption.ALL }
        if (nextDiscoverGenreIdx >= genres.size) {
            hasMorePagesFlow.value = false
            return
        }
        val genre = genres[nextDiscoverGenreIdx++]
        isLoadingMoreFlow.value = true
        viewModelScope.launch {
            try {
                val res = catalogRepository.discoverByFilters(
                    category = SearchCategory.MOVIES,
                    language = LanguageFilterOption.ALL,
                    genre = genre,
                )
                if (res is RepoResult.Success && res.data.isNotEmpty()) {
                    val existingKeys = (uiState.value.trending.items + uiState.value.popular.items + moreDiscoverFlow.value)
                        .map { it.mediaKey }
                        .toSet()
                    val fresh = res.data.filter { it.mediaKey !in existingKeys }
                    if (fresh.isNotEmpty()) {
                        moreDiscoverFlow.update { (it + fresh).distinctBy { m -> m.mediaKey } }
                    }
                }
                if (nextDiscoverGenreIdx >= genres.size) {
                    hasMorePagesFlow.value = false
                }
            } finally {
                isLoadingMoreFlow.value = false
            }
        }
    }

    fun refreshAll(userInitiated: Boolean = true) {
        viewModelScope.launch {
            if (userInitiated) isRefreshingFlow.value = true
            val coreJobs = HomeSection.entries.map { section ->
                async { fetchSection(section) }
            }
            val regionalJob = async { fetchRegionalRows() }
            val animeJob = async {
                runCatching { animeRepository.loadFeed(AnimeFeedSection.TRENDING, forceRefresh = userInitiated) }
            }
            coreJobs.awaitAll()
            regionalJob.await()
            animeJob.await()
            if (userInitiated) {
                becauseYouLovedRotationSeed++
            }
            recomputeForYouRanking()
            if (filterStateFlow.value.isActive) {
                loadFilteredCatalog()
            }
            isRefreshingFlow.value = false
        }
    }

    private suspend fun recomputeForYouRanking() {
        val repo = recommendationRepository ?: return
        val s = uiState.value
        val candidates = (
            s.trending.items +
                s.popular.items +
                s.imdbTopCharts.items +
                s.hollywood.items +
                s.hindiBollywood.items +
                s.southIndianHits.items +
                s.kDramas.items
            ).distinctBy { it.mediaKey }
        if (candidates.size >= 4) {
            rankedForYouFlow.value = repo.rankForHome(candidates, limit = 16)
        } else {
            rankedForYouFlow.value = emptyList()
        }
        becauseYouLovedFlow.value = if (candidates.isNotEmpty()) {
            repo.buildBecauseYouLoved(
                candidates = candidates,
                rotationSeed = becauseYouLovedRotationSeed,
                limit = 14,
            )
        } else {
            null
        }
    }

    fun refreshRegionalRows() {
        viewModelScope.launch {
            fetchRegionalRows()
        }
    }

    fun refreshSection(section: HomeSection) {
        if (section == HomeSection.LIVE_TV && liveTvFilterFlow.value != IptvLanguageFilter.ALL) {
            onLiveTvLanguageSelected(liveTvFilterFlow.value)
            return
        }
        viewModelScope.launch {
            fetchSection(section)
        }
    }

    fun onLiveTvLanguageSelected(filter: IptvLanguageFilter) {
        liveTvFilterFlow.value = filter
        liveTvFilterJob?.cancel()
        if (filter == IptvLanguageFilter.ALL) {
            liveTvFilteredSectionFlow.value = null
            return
        }
        liveTvFilterJob = viewModelScope.launch {
            liveTvFilteredSectionFlow.value = HomeSectionState(isLoading = true)
            when (val res = catalogRepository.refreshLiveTvChannels(filter)) {
                is RepoResult.Success -> liveTvFilteredSectionFlow.value = HomeSectionState(
                    items = res.data,
                    isLoading = false,
                )
                RepoResult.MissingTmdbKey -> liveTvFilteredSectionFlow.value = HomeSectionState(
                    isLoading = false,
                    error = FriendlyError.NETWORK,
                )
                is RepoResult.Error -> liveTvFilteredSectionFlow.value = HomeSectionState(
                    isLoading = false,
                    error = res.error,
                )
            }
        }
    }

    fun onFilterCategorySelected(category: SearchCategory) {
        if (category == SearchCategory.FREE) return
        if (filterStateFlow.value.category == category) return
        filterStateFlow.update { it.copy(category = category) }
        if (filterStateFlow.value.isActive) {
            loadFilteredCatalog()
        }
    }

    fun onLanguageSelected(language: LanguageFilterOption) {
        val next = if (filterStateFlow.value.language == language) {
            LanguageFilterOption.ALL
        } else {
            language
        }
        filterStateFlow.update { it.copy(language = next) }
        if (filterStateFlow.value.isActive) {
            loadFilteredCatalog()
        } else {
            filterJob?.cancel()
            filterStateFlow.update { it.copy(section = HomeSectionState()) }
        }
    }

    fun onGenreSelected(genre: GenreFilterOption) {
        val next = if (filterStateFlow.value.genre == genre) {
            GenreFilterOption.ALL
        } else {
            genre
        }
        filterStateFlow.update { it.copy(genre = next) }
        if (filterStateFlow.value.isActive) {
            loadFilteredCatalog()
        } else {
            filterJob?.cancel()
            filterStateFlow.update { it.copy(section = HomeSectionState()) }
        }
    }

    fun clearFilters() {
        filterJob?.cancel()
        filterStateFlow.update {
            it.copy(
                language = LanguageFilterOption.ALL,
                genre = GenreFilterOption.ALL,
                section = HomeSectionState(),
            )
        }
    }

    fun retryFilteredCatalog() {
        if (filterStateFlow.value.isActive) {
            loadFilteredCatalog()
        }
    }

    private suspend fun fetchRegionalRows() {
        regionalStatusFlow.update { it.copy(isLoading = true) }
        val hindiDeferred = viewModelScope.async {
            catalogRepository.discoverByFilters(
                category = SearchCategory.MOVIES,
                language = LanguageFilterOption.HINDI,
                genre = GenreFilterOption.ALL,
            )
        }
        val tamilDeferred = viewModelScope.async {
            catalogRepository.discoverByFilters(
                category = SearchCategory.MOVIES,
                language = LanguageFilterOption.TAMIL,
                genre = GenreFilterOption.ALL,
            )
        }
        val teluguDeferred = viewModelScope.async {
            catalogRepository.discoverByFilters(
                category = SearchCategory.MOVIES,
                language = LanguageFilterOption.TELUGU,
                genre = GenreFilterOption.ALL,
            )
        }
        val hollywoodDeferred = viewModelScope.async {
            catalogRepository.discoverByFilters(
                category = SearchCategory.MOVIES,
                language = LanguageFilterOption.ENGLISH,
                genre = GenreFilterOption.ALL,
            )
        }
        val kDramaDeferred = viewModelScope.async {
            catalogRepository.discoverByFilters(
                category = SearchCategory.TV,
                language = LanguageFilterOption.KOREAN,
                genre = GenreFilterOption.ALL,
            )
        }

        val hindiRes = hindiDeferred.await()
        val tamilRes = tamilDeferred.await()
        val teluguRes = teluguDeferred.await()
        val hollywoodRes = hollywoodDeferred.await()
        val kDramaRes = kDramaDeferred.await()

        val southCombined = buildList {
            if (tamilRes is RepoResult.Success) addAll(tamilRes.data)
            if (teluguRes is RepoResult.Success) addAll(teluguRes.data)
        }.distinctBy { it.mediaKey }

        if (hindiRes is RepoResult.Success && hindiRes.data.isNotEmpty()) {
            catalogRepository.cacheSectionByKey(REGIONAL_KEY_HINDI, hindiRes.data)
        }
        if (southCombined.isNotEmpty()) {
            catalogRepository.cacheSectionByKey(REGIONAL_KEY_SOUTH_INDIAN, southCombined)
        }
        if (hollywoodRes is RepoResult.Success && hollywoodRes.data.isNotEmpty()) {
            catalogRepository.cacheSectionByKey(REGIONAL_KEY_HOLLYWOOD, hollywoodRes.data)
        }
        if (kDramaRes is RepoResult.Success && kDramaRes.data.isNotEmpty()) {
            catalogRepository.cacheSectionByKey(REGIONAL_KEY_KDRAMAS, kDramaRes.data)
        }

        regionalStatusFlow.value = RegionalNetworkStatus(
            isLoading = false,
            hindiError = (hindiRes as? RepoResult.Error)?.error,
            southError = if (southCombined.isEmpty()) (tamilRes as? RepoResult.Error)?.error else null,
            hollywoodError = (hollywoodRes as? RepoResult.Error)?.error,
            kDramaError = (kDramaRes as? RepoResult.Error)?.error,
        )
    }

    private fun loadFilteredCatalog() {
        val current = filterStateFlow.value
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            filterStateFlow.update {
                it.copy(section = it.section.copy(isLoading = true, error = null))
            }
            when (
                val result = catalogRepository.discoverByFilters(
                    category = current.category,
                    language = current.language,
                    genre = current.genre,
                )
            ) {
                is RepoResult.Success -> filterStateFlow.update {
                    it.copy(section = HomeSectionState(items = result.data, isLoading = false))
                }

                RepoResult.MissingTmdbKey -> filterStateFlow.update {
                    it.copy(section = HomeSectionState(isLoading = false, error = FriendlyError.NETWORK))
                }

                is RepoResult.Error -> filterStateFlow.update {
                    it.copy(section = HomeSectionState(isLoading = false, error = result.error))
                }
            }
        }
    }

    private suspend fun fetchSection(section: HomeSection) {
        sectionStatus.update { map ->
            map + (section to SectionNetworkStatus(isLoading = true))
        }
        val result = catalogRepository.refreshHomeSection(section)
        val nextStatus = when (result) {
            is RepoResult.Success -> SectionNetworkStatus(isLoading = false)
            RepoResult.MissingTmdbKey -> SectionNetworkStatus(isLoading = false, error = FriendlyError.NETWORK)
            is RepoResult.Error -> SectionNetworkStatus(isLoading = false, error = result.error)
        }
        sectionStatus.update { map -> map + (section to nextStatus) }
    }

    class Factory(
        private val catalogRepository: CatalogRepository,
        private val libraryRepository: LibraryRepository,
        private val animeRepository: AnimeRepository,
        private val settingsStore: SecureSettingsStore,
        private val recommendationRepository: RecommendationRepository? = null,
        private val appUpdateRepository: AppUpdateRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            HomeViewModel(
                catalogRepository = catalogRepository,
                libraryRepository = libraryRepository,
                animeRepository = animeRepository,
                settingsStore = settingsStore,
                recommendationRepository = recommendationRepository,
                appUpdateRepository = appUpdateRepository,
            ) as T
    }

    companion object {
        const val REGIONAL_KEY_HINDI = "REGIONAL_HINDI"
        const val REGIONAL_KEY_SOUTH_INDIAN = "REGIONAL_SOUTH_INDIAN"
        const val REGIONAL_KEY_HOLLYWOOD = "REGIONAL_HOLLYWOOD"
        const val REGIONAL_KEY_KDRAMAS = "REGIONAL_KDRAMAS"
    }
}

private data class RegionalNetworkStatus(
    val isLoading: Boolean = true,
    val hindiError: FriendlyError? = null,
    val southError: FriendlyError? = null,
    val hollywoodError: FriendlyError? = null,
    val kDramaError: FriendlyError? = null,
)
