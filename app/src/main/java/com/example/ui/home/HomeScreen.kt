package com.example.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeItem
import com.example.data.repository.SearchCategory
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.HomeSection
import com.example.domain.model.IptvLanguageFilter
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaItem
import com.example.core.AppUpdateUiState
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.HomeAppUpdateBanner
import com.example.ui.components.LiveChannelCard
import com.example.ui.components.MidnightFloatingHeader
import com.example.ui.components.MidnightGlassSurface
import com.example.ui.components.MidnightGradientProgressBar
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.PosterCard
import com.example.ui.components.ShimmerBox
import com.example.ui.components.pressScaleClickable
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.GlassSpecularBorderBrush
import com.example.ui.theme.MidnightSheet
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

enum class HomeFeedFilterChip(val labelRes: Int) {
    ALL(R.string.home_filter_all),
    MOVIES(R.string.home_filter_movies),
    SERIES(R.string.home_filter_series),
    ANIME(R.string.home_filter_anime),
    LIVE_TV(R.string.home_filter_live_tv),
    FREE(R.string.home_filter_free),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onItemClick: (MediaItem) -> Unit,
    onResumeMovie: (MediaItem) -> Unit,
    onResumeAnime: (AnimeCollectionEntry) -> Unit,
    onResumeSeries: (MediaCollectionEntry) -> Unit = { onItemClick(it.toMediaItem()) },
    onOpenAnimeDetail: (Int) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenAiringAlerts: () -> Unit = {},
    onOpenMoviesTab: () -> Unit = {},
    onOpenSeriesTab: () -> Unit = {},
    onOpenAnimeTab: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onOpenLiveTv: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var activeChip by rememberSaveable { mutableStateOf(HomeFeedFilterChip.ALL) }
    var showFilterSheet by rememberSaveable { mutableStateOf(false) }

    val isHeaderScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 72
        }
    }

    val openTrackedItem: (MediaItem) -> Unit = remember(onItemClick, viewModel) {
        { item ->
            viewModel.onMediaItemOpened(item)
            onItemClick(item)
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 5 && lastVisible >= total - 2
        }
    }
    LaunchedEffect(shouldLoadMore, state.hasMorePages, state.isLoadingMore) {
        if (shouldLoadMore && state.hasMorePages && !state.isLoadingMore) {
            viewModel.loadMoreCatalog()
        }
    }

    val hindiAndSouthHits = remember(state.hindiBollywood.items, state.southIndianHits.items) {
        (state.hindiBollywood.items + state.southIndianHits.items).distinctBy { it.mediaKey }
    }
    val trendingRanked = remember(state.top10Today, state.trending.items) {
        state.top10Today.ifEmpty { state.trending.items }
    }
    val forYouFeed = remember(state.forYouItems, state.popular.items, state.imdbTopCharts.items) {
        state.forYouItems.ifEmpty { (state.popular.items + state.imdbTopCharts.items).distinctBy { it.mediaKey } }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.onResumeCheckAppUpdatePermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { viewModel.refreshAll(userInitiated = true) },
            modifier = Modifier
                .fillMaxSize()
                .testTag("home_pull_refresh"),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("home_feed_list"),
                contentPadding = PaddingValues(bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                val showUpdateBanner = when (val u = updateState) {
                    is AppUpdateUiState.Available -> !u.isDismissedOnHome
                    is AppUpdateUiState.Downloading -> true
                    is AppUpdateUiState.PermissionRequired -> true
                    is AppUpdateUiState.ReadyToInstall -> true
                    is AppUpdateUiState.Error -> u.update != null
                    else -> false
                }
                if (showUpdateBanner) {
                    item(key = "home_app_update_banner") {
                        HomeAppUpdateBanner(
                            updateState = updateState,
                            onUpdateNow = viewModel::startAppUpdateDownload,
                            onCancelDownload = viewModel::cancelAppUpdateDownload,
                            onInstallApk = viewModel::installDownloadedUpdate,
                            onOpenPermissionSettings = viewModel::openInstallPermissionSettings,
                            onDismiss = viewModel::dismissUpdateBanner,
                            modifier = Modifier
                                .statusBarsPadding()
                                .padding(top = 64.dp, start = 16.dp, end = 16.dp),
                        )
                    }
                }

                // Full-bleed Hero Featured Billboard
                item(key = "home_hero_carousel") {
                    HomeHeroBannerCarousel(
                        items = state.heroItems,
                        savedMediaKeys = state.savedMediaKeys,
                        isLoading = state.trending.isLoading && state.heroItems.isEmpty(),
                        onWatchNow = { hero ->
                            viewModel.onMediaItemOpened(hero)
                            if (hero.source.isSeries) onItemClick(hero) else onResumeMovie(hero)
                        },
                        onToggleMyList = viewModel::toggleHeroMyList,
                        onOpenDetails = openTrackedItem,
                    )
                }

                // Floating Frosted Category Filter Bar + Filter Modal trigger
                item(key = "home_category_filter_bar") {
                    HomeFloatingCategoryBar(
                        activeChip = activeChip,
                        hasModalFilters = state.filterState.isActive,
                        onSelectChip = { chip ->
                            activeChip = chip
                            when (chip) {
                                HomeFeedFilterChip.MOVIES -> viewModel.onFilterCategorySelected(SearchCategory.MOVIES)
                                HomeFeedFilterChip.SERIES -> viewModel.onFilterCategorySelected(SearchCategory.TV)
                                else -> Unit
                            }
                        },
                        onOpenFilterSheet = { showFilterSheet = true },
                    )
                }

                // Active modal Language/Genre filtered row
                if (state.filterState.isActive) {
                    item(key = "section_filtered_discovery") {
                        val filterSummary = buildList {
                            if (state.filterState.language != LanguageFilterOption.ALL) {
                                add(state.filterState.language.label)
                            }
                            if (state.filterState.genre != GenreFilterOption.ALL) {
                                add(state.filterState.genre.label)
                            }
                        }.joinToString(" • ")

                        PosterSectionRow(
                            title = "$filterSummary Picks",
                            sectionState = state.filterState.section,
                            onItemClick = openTrackedItem,
                            onRetry = viewModel::retryFilteredCatalog,
                            actionLabel = stringResource(R.string.filter_clear),
                            onActionClick = viewModel::clearFilters,
                        )
                    }
                }

                // Smoothly filtered swimlanes matching active Category Chip
                val showAll = activeChip == HomeFeedFilterChip.ALL

                // 1. Trending Now (2:3 posters with flame rank pill #1, #2, #3...)
                if (showAll || activeChip == HomeFeedFilterChip.MOVIES || activeChip == HomeFeedFilterChip.SERIES) {
                    item(key = "section_trending") {
                        AnimatedContent(
                            targetState = activeChip,
                            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                            label = "trending_filter_anim",
                        ) { chip ->
                            val filtered = remember(trendingRanked, state.trending.items, chip) {
                                val base = trendingRanked.ifEmpty { state.trending.items }
                                when (chip) {
                                    HomeFeedFilterChip.MOVIES -> base.filter { it.source.isMovie }.ifEmpty { base }
                                    HomeFeedFilterChip.SERIES -> base.filter { it.source.isSeries }.ifEmpty { state.kDramas.items }
                                    else -> base
                                }
                            }
                            PosterSectionRow(
                                title = stringResource(R.string.home_section_trending),
                                sectionState = HomeSectionState(
                                    items = filtered,
                                    isLoading = state.trending.isLoading && filtered.isEmpty(),
                                    error = state.trending.error,
                                ),
                                showRankBadges = true,
                                onItemClick = openTrackedItem,
                                onRetry = { viewModel.refreshSection(HomeSection.TRENDING) },
                                actionLabel = stringResource(R.string.home_see_all),
                                onActionClick = if (chip == HomeFeedFilterChip.SERIES) onOpenSeriesTab else onOpenMoviesTab,
                            )
                        }
                    }
                }

                // 2. Continue Watching (Wide frosted snapping cards)
                if (state.continueWatching.isNotEmpty() && (showAll || activeChip in setOf(HomeFeedFilterChip.MOVIES, HomeFeedFilterChip.SERIES, HomeFeedFilterChip.ANIME))) {
                    item(key = "section_continue_watching") {
                        ContinueWatchingSectionRow(
                            items = state.continueWatching,
                            onResumeMovie = onResumeMovie,
                            onResumeSeries = onResumeSeries,
                            onResumeAnime = onResumeAnime,
                            onOpenDetails = openTrackedItem,
                            onOpenAnimeDetail = onOpenAnimeDetail,
                            onRemoveItem = viewModel::removeContinueWatchingItem,
                            onSeeAll = onOpenLibrary,
                        )
                    }
                }

                // 2.5. Dynamic "Because You Loved [Title]" row (hidden in Family Mode or when empty)
                val becauseTitle = state.becauseYouLovedTitle
                if (!state.isFamilyMode &&
                    !becauseTitle.isNullOrBlank() &&
                    state.becauseYouLovedItems.isNotEmpty() &&
                    (showAll || activeChip == HomeFeedFilterChip.MOVIES || activeChip == HomeFeedFilterChip.SERIES)
                ) {
                    item(key = "section_because_you_loved") {
                        PosterSectionRow(
                            title = stringResource(R.string.home_section_because_you_loved, becauseTitle),
                            sectionState = HomeSectionState(
                                items = state.becauseYouLovedItems,
                                isLoading = false,
                            ),
                            onItemClick = openTrackedItem,
                            onRetry = { viewModel.refreshAll(userInitiated = true) },
                            modifier = Modifier.testTag("home_because_you_loved_row"),
                        )
                    }
                }

                // Subtly promote matching regional language row when user prefers Hindi/South Indian/Korean/Japanese audio
                val prioritizeIndianRow = showAll && state.preferredAudioLanguage in setOf(
                    AudioLanguagePreference.HINDI,
                    AudioLanguagePreference.TAMIL,
                    AudioLanguagePreference.TELUGU,
                    AudioLanguagePreference.MALAYALAM,
                    AudioLanguagePreference.KANNADA,
                )
                val prioritizeKoreanRow = showAll && state.preferredAudioLanguage == AudioLanguagePreference.KOREAN
                val prioritizeJapaneseRow = showAll && state.preferredAudioLanguage == AudioLanguagePreference.JAPANESE

                if (prioritizeIndianRow && (hindiAndSouthHits.isNotEmpty() || state.hindiBollywood.isLoading)) {
                    item(key = "section_hindi_south_hits") {
                        PosterSectionRow(
                            title = "Hindi & South Indian Hits",
                            sectionState = HomeSectionState(
                                items = hindiAndSouthHits,
                                isLoading = state.hindiBollywood.isLoading && hindiAndSouthHits.isEmpty(),
                                error = state.hindiBollywood.error,
                            ),
                            onItemClick = openTrackedItem,
                            onRetry = viewModel::refreshRegionalRows,
                            actionLabel = stringResource(R.string.home_see_all),
                            onActionClick = onOpenMoviesTab,
                        )
                    }
                } else if (prioritizeKoreanRow && state.kDramas.items.isNotEmpty()) {
                    item(key = "section_kdramas") {
                        PosterSectionRow(
                            title = stringResource(R.string.home_section_kdramas),
                            sectionState = state.kDramas,
                            onItemClick = openTrackedItem,
                            onRetry = viewModel::refreshRegionalRows,
                            actionLabel = stringResource(R.string.home_see_all),
                            onActionClick = onOpenSeriesTab,
                        )
                    }
                } else if (prioritizeJapaneseRow && state.topAnime.isNotEmpty()) {
                    item(key = "section_top_anime") {
                        TopAnimeSectionRow(
                            title = "Popular Anime",
                            items = state.topAnime,
                            onAnimeClick = { onOpenAnimeDetail(it.anilistId) },
                            onSeeAll = onOpenAnimeTab,
                        )
                    }
                }

                // 3. For You (Clean borderless 2:3 vertical posters)
                if ((showAll || activeChip == HomeFeedFilterChip.MOVIES || activeChip == HomeFeedFilterChip.SERIES) &&
                    (forYouFeed.isNotEmpty() || state.popular.isLoading)
                ) {
                    item(key = "section_for_you") {
                        val itemsForTab = remember(forYouFeed, activeChip) {
                            when (activeChip) {
                                HomeFeedFilterChip.MOVIES -> forYouFeed.filter { it.source.isMovie }.ifEmpty { forYouFeed }
                                HomeFeedFilterChip.SERIES -> forYouFeed.filter { it.source.isSeries }.ifEmpty { state.kDramas.items }
                                else -> forYouFeed
                            }
                        }
                        PosterSectionRow(
                            title = stringResource(R.string.home_section_for_you),
                            sectionState = HomeSectionState(
                                items = itemsForTab,
                                isLoading = state.popular.isLoading && itemsForTab.isEmpty(),
                                error = state.popular.error,
                            ),
                            onItemClick = openTrackedItem,
                            onRetry = { viewModel.refreshAll(userInitiated = true) },
                            actionLabel = stringResource(R.string.home_see_all),
                            onActionClick = onOpenMoviesTab,
                        )
                    }
                }

                // 4. Hindi & South Indian Hits
                if (!prioritizeIndianRow &&
                    (showAll || activeChip == HomeFeedFilterChip.MOVIES) &&
                    (hindiAndSouthHits.isNotEmpty() || state.hindiBollywood.isLoading)
                ) {
                    item(key = "section_hindi_south_hits") {
                        PosterSectionRow(
                            title = "Hindi & South Indian Hits",
                            sectionState = HomeSectionState(
                                items = hindiAndSouthHits,
                                isLoading = state.hindiBollywood.isLoading && hindiAndSouthHits.isEmpty(),
                                error = state.hindiBollywood.error,
                            ),
                            onItemClick = openTrackedItem,
                            onRetry = viewModel::refreshRegionalRows,
                            actionLabel = stringResource(R.string.home_see_all),
                            onActionClick = onOpenMoviesTab,
                        )
                    }
                }

                // K-Dramas / Series Highlights when on Series chip or All
                if (!prioritizeKoreanRow &&
                    (showAll || activeChip == HomeFeedFilterChip.SERIES) &&
                    state.kDramas.items.isNotEmpty()
                ) {
                    item(key = "section_kdramas") {
                        PosterSectionRow(
                            title = stringResource(R.string.home_section_kdramas),
                            sectionState = state.kDramas,
                            onItemClick = openTrackedItem,
                            onRetry = viewModel::refreshRegionalRows,
                            actionLabel = stringResource(R.string.home_see_all),
                            onActionClick = onOpenSeriesTab,
                        )
                    }
                }

                // 5. Popular Anime
                if (!prioritizeJapaneseRow &&
                    (showAll || activeChip == HomeFeedFilterChip.ANIME) &&
                    state.topAnime.isNotEmpty()
                ) {
                    item(key = "section_top_anime") {
                        TopAnimeSectionRow(
                            title = "Popular Anime",
                            items = state.topAnime,
                            onAnimeClick = { onOpenAnimeDetail(it.anilistId) },
                            onSeeAll = onOpenAnimeTab,
                        )
                    }
                }

                // 6. Free to Watch (Archive.org) — keep exact key "section_free" for UI tests
                if (showAll || activeChip == HomeFeedFilterChip.FREE || activeChip == HomeFeedFilterChip.MOVIES) {
                    item(key = "section_free") {
                        PosterSectionRow(
                            title = stringResource(R.string.home_section_free),
                            sectionState = state.freeToWatch,
                            onItemClick = openTrackedItem,
                            onRetry = { viewModel.refreshSection(HomeSection.FREE_TO_WATCH) },
                            actionLabel = stringResource(R.string.home_see_all),
                            onActionClick = onOpenSearch,
                        )
                    }
                }

                // 7. Live TV (IPTV-org)
                if (showAll || activeChip == HomeFeedFilterChip.LIVE_TV) {
                    item(key = "section_live") {
                        LiveTvSectionRow(
                            title = stringResource(R.string.home_section_live_iptv),
                            sectionState = state.liveTv,
                            selectedLanguageFilter = state.liveTvLanguageFilter,
                            onLanguageFilterSelected = viewModel::onLiveTvLanguageSelected,
                            onItemClick = openTrackedItem,
                            onRetry = { viewModel.refreshSection(HomeSection.LIVE_TV) },
                            onSeeAll = onOpenLiveTv,
                        )
                    }
                }

                // Paginated "More to Explore"
                if (showAll && state.moreDiscoverItems.isNotEmpty()) {
                    item(key = "section_more_discover") {
                        PosterSectionRow(
                            title = stringResource(R.string.home_section_more_discover),
                            sectionState = HomeSectionState(items = state.moreDiscoverItems, isLoading = false),
                            onItemClick = openTrackedItem,
                            onRetry = viewModel::loadMoreCatalog,
                        )
                    }
                }

                if (showAll && state.isLoadingMore) {
                    item(key = "home_pagination_footer") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp)
                                .testTag("home_loading_more"),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = BrandElectricBlue,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.home_loading_more),
                                style = MaterialTheme.typography.labelMedium,
                                color = TextSecondary,
                            )
                        }
                    }
                }
            }
        }

        // Scroll-aware Floating Midnight Glass Top Header
        MidnightFloatingHeader(
            isScrolled = isHeaderScrolled,
            onOpenSearch = onOpenSearch,
            onOpenAiringAlerts = onOpenAiringAlerts,
            onOpenProfileMore = onOpenSettings,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }

    if (showFilterSheet) {
        HomeLanguageGenreFilterSheet(
            filterState = state.filterState,
            onCategorySelected = viewModel::onFilterCategorySelected,
            onLanguageSelected = viewModel::onLanguageSelected,
            onGenreSelected = viewModel::onGenreSelected,
            onClearFilters = viewModel::clearFilters,
            onDismiss = { showFilterSheet = false },
        )
    }
}

@Composable
private fun HomeFloatingCategoryBar(
    activeChip: HomeFeedFilterChip,
    hasModalFilters: Boolean,
    onSelectChip: (HomeFeedFilterChip) -> Unit,
    onOpenFilterSheet: () -> Unit,
) {
    MidnightGlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .testTag("home_quick_filters"),
        shape = RoundedCornerShape(999.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(end = 6.dp),
            ) {
                items(HomeFeedFilterChip.entries, key = { it.name }) { chip ->
                    val selected = activeChip == chip
                    val pillShape = RoundedCornerShape(999.dp)
                    Box(
                        modifier = Modifier
                            .clip(pillShape)
                            .then(
                                if (selected) {
                                    Modifier.background(BrandPrimaryBrush)
                                } else {
                                    Modifier.background(Color.Transparent)
                                },
                            )
                            .pressScaleClickable(role = Role.Tab) { onSelectChip(chip) }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("home_chip_${chip.name.lowercase()}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(chip.labelRes),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color.White else TextSecondary,
                        )
                    }
                }
            }

            // Trailing Filter Icon Button (48.dp touch target)
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (hasModalFilters) BrandElectricBlue.copy(alpha = 0.25f) else Color(0x80191C30),
                    )
                    .border(1.dp, GlassSpecularBorderBrush, CircleShape)
                    .pressScaleClickable(onClick = onOpenFilterSheet)
                    .testTag("home_filter_sheet_button"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = OmniIcons.Tune,
                    contentDescription = stringResource(R.string.home_filter_sheet_title),
                    tint = if (hasModalFilters) BrandElectricBlue else TextPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HomeLanguageGenreFilterSheet(
    filterState: HomeFilterState,
    onCategorySelected: (SearchCategory) -> Unit,
    onLanguageSelected: (LanguageFilterOption) -> Unit,
    onGenreSelected: (GenreFilterOption) -> Unit,
    onClearFilters: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MidnightSheet,
        contentColor = TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.home_filter_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                )
                if (filterState.isActive) {
                    TextButton(
                        onClick = onClearFilters,
                        modifier = Modifier.testTag("home_clear_filters_button"),
                    ) {
                        Text(stringResource(R.string.filter_clear), color = BrandElectricBlue)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MidnightSheetChip(
                    label = stringResource(R.string.search_tab_movies),
                    selected = filterState.category == SearchCategory.MOVIES,
                    onClick = { onCategorySelected(SearchCategory.MOVIES) },
                    testTag = "home_filter_cat_movies",
                )
                MidnightSheetChip(
                    label = stringResource(R.string.search_tab_tv),
                    selected = filterState.category == SearchCategory.TV,
                    onClick = { onCategorySelected(SearchCategory.TV) },
                    testTag = "home_filter_cat_tv",
                )
            }

            Text(
                text = "Language",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = TextSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("home_language_chips"),
            ) {
                LanguageFilterOption.entries
                    .filter { it != LanguageFilterOption.ALL }
                    .forEach { lang ->
                        MidnightSheetChip(
                            label = lang.label,
                            selected = filterState.language == lang,
                            onClick = { onLanguageSelected(lang) },
                            testTag = "home_lang_${lang.name.lowercase()}",
                        )
                    }
            }

            Text(
                text = "Genre",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = TextSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("home_genre_chips"),
            ) {
                GenreFilterOption.entries
                    .filter { it != GenreFilterOption.ALL }
                    .forEach { genre ->
                        MidnightSheetChip(
                            label = genre.label,
                            selected = filterState.genre == genre,
                            onClick = { onGenreSelected(genre) },
                            testTag = "home_genre_${genre.name.lowercase()}",
                        )
                    }
            }
        }
    }
}

@Composable
private fun MidnightSheetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(BrandPrimaryBrush)
                } else {
                    Modifier
                        .background(Color(0xD9121423))
                        .border(1.dp, GlassSpecularBorderBrush, shape)
                },
            )
            .pressScaleClickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
            .testTag(testTag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else TextSecondary,
        )
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
        )
        if (actionLabel != null && onActionClick != null) {
            TextButton(onClick = onActionClick) {
                Text(
                    text = "$actionLabel →",
                    style = MaterialTheme.typography.labelLarge,
                    color = BrandElectricBlue,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun ContinueWatchingSectionRow(
    items: List<HomeContinueWatchingItem>,
    onResumeMovie: (MediaItem) -> Unit,
    onResumeSeries: (MediaCollectionEntry) -> Unit,
    onResumeAnime: (AnimeCollectionEntry) -> Unit,
    onOpenDetails: (MediaItem) -> Unit,
    onOpenAnimeDetail: (Int) -> Unit,
    onRemoveItem: (HomeContinueWatchingItem) -> Unit,
    onSeeAll: () -> Unit,
) {
    val rowState = rememberLazyListState()
    val snapBehavior = rememberSnapFlingBehavior(lazyListState = rowState)

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag("home_continue_watching_section"),
    ) {
        SectionHeaderRow(
            title = stringResource(R.string.home_section_continue_watching),
            actionLabel = stringResource(R.string.home_see_all),
            onActionClick = onSeeAll,
        )

        LazyRow(
            state = rowState,
            flingBehavior = snapBehavior,
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(
                items = items,
                key = { it.stableKey },
            ) { cwItem ->
                when (cwItem) {
                    is HomeContinueWatchingItem.Movie -> {
                        val entry = cwItem.entry
                        val remainingMin = ((entry.durationMs - entry.positionMs).coerceAtLeast(0L) / 60_000L).toInt()
                        val subtitle = if (entry.durationMs > 0L && remainingMin > 0) {
                            "$remainingMin min left"
                        } else {
                            "In progress"
                        }
                        ContinueWatchingGlassCard(
                            title = entry.item.title,
                            subtitle = subtitle,
                            imageUrl = entry.item.backdropUrl ?: entry.item.posterUrl,
                            progressFraction = entry.progressFraction.coerceIn(0.05f, 1f),
                            testTag = "home_cw_movie_${entry.item.exactId}",
                            onResume = { onResumeMovie(entry.item) },
                            onDetails = { onOpenDetails(entry.item) },
                            onRemove = { onRemoveItem(cwItem) },
                        )
                    }

                    is HomeContinueWatchingItem.Series -> {
                        val entry = cwItem.entry
                        val season = entry.lastWatchedSeason.coerceAtLeast(1)
                        val ep = entry.lastWatchedEpisode.coerceAtLeast(1)
                        val remainingMin = ((entry.lastDurationMs - entry.lastPositionMs).coerceAtLeast(0L) / 60_000L).toInt()
                        val subtitle = if (entry.lastDurationMs > 0L && remainingMin > 0) {
                            "S$season • E$ep  •  $remainingMin min left"
                        } else {
                            "S$season • E$ep"
                        }
                        ContinueWatchingGlassCard(
                            title = entry.title,
                            subtitle = subtitle,
                            imageUrl = entry.backdropUrl ?: entry.posterUrl,
                            progressFraction = entry.progressFraction.coerceIn(0.05f, 1f),
                            testTag = "home_cw_series_${entry.exactId}",
                            onResume = { onResumeSeries(entry) },
                            onDetails = { onOpenDetails(entry.toMediaItem()) },
                            onRemove = { onRemoveItem(cwItem) },
                        )
                    }

                    is HomeContinueWatchingItem.Anime -> {
                        val entry = cwItem.entry
                        val epNum = entry.lastWatchedEpisodeNumber.coerceAtLeast(1)
                        val totalEps = entry.totalEpisodes
                        val subtitle = if (totalEps != null && totalEps > 0) {
                            "Ep $epNum of $totalEps"
                        } else {
                            "Episode $epNum"
                        }
                        ContinueWatchingGlassCard(
                            title = entry.title,
                            subtitle = subtitle,
                            imageUrl = entry.bannerImageUrl ?: entry.coverImageUrl,
                            progressFraction = 0.45f,
                            testTag = "home_cw_anime_${entry.anilistId}",
                            onResume = { onResumeAnime(entry) },
                            onDetails = { onOpenAnimeDetail(entry.anilistId) },
                            onRemove = { onRemoveItem(cwItem) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueWatchingGlassCard(
    title: String,
    subtitle: String,
    imageUrl: String?,
    progressFraction: Float,
    testTag: String,
    onResume: () -> Unit,
    onDetails: () -> Unit,
    onRemove: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    MidnightGlassSurface(
        modifier = Modifier
            .width(296.dp)
            .pressScaleClickable(role = Role.Button, onClick = onResume)
            .testTag(testTag),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceContainer),
            ) {
                PixelSizedImage(
                    url = imageUrl,
                    contentDescription = "$title artwork",
                    width = 296.dp,
                    height = 166.dp,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0x1A07070F), Color(0xCC07070F)),
                            ),
                        ),
                )
                // Centered translucent play circle
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Color(0xB80B0D18))
                        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Resume $title",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = "More actions for $title",
                                tint = TextSecondary,
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            containerColor = MidnightSheet,
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.home_hero_details), color = TextPrimary) },
                                onClick = {
                                    menuExpanded = false
                                    onDetails()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.home_continue_remove), color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    menuExpanded = false
                                    onRemove()
                                },
                            )
                        }
                    }
                }

                MidnightGradientProgressBar(progress = progressFraction, height = 4.dp)

                // Frosted Resume pill button
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x99191C30))
                        .border(1.dp, GlassSpecularBorderBrush, RoundedCornerShape(999.dp))
                        .pressScaleClickable(onClick = onResume)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.home_continue_resume),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterSectionRow(
    title: String,
    sectionState: HomeSectionState,
    onItemClick: (MediaItem) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    showRankBadges: Boolean = false,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeaderRow(
            title = title,
            actionLabel = actionLabel,
            onActionClick = onActionClick,
        )

        if (sectionState.error != null && sectionState.items.isEmpty()) {
            FriendlyErrorBanner(
                messageRes = sectionState.error.messageRes,
                onRetry = onRetry,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else if (sectionState.isLoading) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                userScrollEnabled = false,
            ) {
                items(count = 5, key = { "skeleton_poster_$title-$it" }) {
                    Column(modifier = Modifier.width(124.dp)) {
                        ShimmerBox(modifier = Modifier.size(width = 124.dp, height = 186.dp), cornerRadius = 12.dp)
                        Spacer(modifier = Modifier.height(7.dp))
                        ShimmerBox(modifier = Modifier.fillMaxWidth(0.82f).height(13.dp), cornerRadius = 5.dp)
                        Spacer(modifier = Modifier.height(5.dp))
                        ShimmerBox(modifier = Modifier.fillMaxWidth(0.50f).height(10.dp), cornerRadius = 5.dp)
                    }
                }
            }
        } else if (sectionState.items.isEmpty()) {
            Text(
                text = stringResource(R.string.search_no_results),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(
                    items = sectionState.items,
                    key = { _, item -> item.mediaKey },
                ) { idx, item ->
                    PosterCard(
                        item = item,
                        onClick = { onItemClick(item) },
                        rankBadge = if (showRankBadges && idx < 10) idx + 1 else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveTvSectionRow(
    title: String,
    sectionState: HomeSectionState,
    selectedLanguageFilter: IptvLanguageFilter,
    onLanguageFilterSelected: (IptvLanguageFilter) -> Unit,
    onItemClick: (MediaItem) -> Unit,
    onRetry: () -> Unit,
    onSeeAll: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeaderRow(
            title = title,
            actionLabel = stringResource(R.string.home_see_all),
            onActionClick = onSeeAll,
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("home_live_tv_language_chips"),
        ) {
            items(
                items = IptvLanguageFilter.entries,
                key = { "iptv_lang_${it.name}" },
            ) { option ->
                val selected = selectedLanguageFilter == option
                val shape = RoundedCornerShape(999.dp)
                Box(
                    modifier = Modifier
                        .clip(shape)
                        .then(
                            if (selected) {
                                Modifier.background(BrandPrimaryBrush)
                            } else {
                                Modifier
                                    .background(Color(0xD9121423))
                                    .border(1.dp, GlassSpecularBorderBrush, shape)
                            },
                        )
                        .pressScaleClickable { onLanguageFilterSelected(option) }
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                        .testTag("home_iptv_lang_${option.name.lowercase()}"),
                ) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) Color.White else TextSecondary,
                    )
                }
            }
        }

        if (sectionState.error != null && sectionState.items.isEmpty()) {
            FriendlyErrorBanner(
                messageRes = sectionState.error.messageRes,
                onRetry = onRetry,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else if (sectionState.isLoading) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                userScrollEnabled = false,
            ) {
                items(count = 4, key = { "skeleton_live_$it" }) {
                    ShimmerBox(
                        modifier = Modifier.size(width = 188.dp, height = 158.dp),
                        cornerRadius = 16.dp,
                    )
                }
            }
        } else if (sectionState.items.isEmpty()) {
            Text(
                text = stringResource(R.string.search_no_results),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    items = sectionState.items,
                    key = { it.mediaKey },
                ) { item ->
                    LiveChannelCard(
                        item = item,
                        onClick = { onItemClick(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TopAnimeSectionRow(
    title: String,
    items: List<AnimeItem>,
    onAnimeClick: (AnimeItem) -> Unit,
    onSeeAll: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag("home_top_anime_section"),
    ) {
        SectionHeaderRow(
            title = title,
            actionLabel = stringResource(R.string.home_see_all),
            onActionClick = onSeeAll,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                items = items,
                key = { "home_anime_${it.anilistId}" },
            ) { anime ->
                Column(
                    modifier = Modifier
                        .width(124.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .pressScaleClickable(role = Role.Button) { onAnimeClick(anime) }
                        .testTag("home_anime_card_${anime.anilistId}"),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 124.dp, height = 186.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(0.75.dp, GlassSpecularBorderBrush, RoundedCornerShape(12.dp)),
                    ) {
                        PixelSizedImage(
                            url = anime.coverImageUrl,
                            contentDescription = "${anime.title} cover",
                            width = 124.dp,
                            height = 186.dp,
                            modifier = Modifier.fillMaxSize(),
                        )
                        anime.averageScore?.let { score ->
                            Surface(
                                color = Color(0xCC07070F),
                                shape = RoundedCornerShape(7.dp),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(7.dp),
                            ) {
                                Text(
                                    text = "$score%",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = anime.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
