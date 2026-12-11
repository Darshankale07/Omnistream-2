package com.example.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import com.example.core.DurationUtils
import com.example.data.repository.SearchCategory
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.HomeSection
import com.example.domain.model.IptvLanguageFilter
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaItem
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.LiveChannelCard
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.PosterCard
import com.example.ui.components.ShimmerBox
import com.example.ui.components.Top10PosterCard
import com.example.ui.theme.CinemaAccentBlue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onItemClick: (MediaItem) -> Unit,
    onResumeMovie: (MediaItem) -> Unit,
    onResumeAnime: (AnimeCollectionEntry) -> Unit,
    onResumeSeries: (MediaCollectionEntry) -> Unit = { onItemClick(it.toMediaItem()) },
    onOpenAnimeDetail: (Int) -> Unit = {},
    @Suppress("UNUSED_PARAMETER")
    onOpenSettings: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    val openTrackedItem: (MediaItem) -> Unit = remember(onItemClick, viewModel) {
        { item ->
            viewModel.onMediaItemOpened(item)
            onItemClick(item)
        }
    }

    // Trigger end-of-scroll pagination smoothly when approaching bottom of the feed
    val shouldLoadMore by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 6 && lastVisible >= total - 2
        }
    }
    LaunchedEffect(shouldLoadMore, state.hasMorePages, state.isLoadingMore) {
        if (shouldLoadMore && state.hasMorePages && !state.isLoadingMore) {
            viewModel.loadMoreCatalog()
        }
    }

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
            contentPadding = PaddingValues(top = 10.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // Minimalist Cinema Header
            item(key = "home_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }

            // Cinema Swipeable Hero Billboard with 14% Palette Ambient Wash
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

            // 16:9 Continue Watching Cards
            if (state.continueWatching.isNotEmpty()) {
                item(key = "section_continue_watching") {
                    ContinueWatchingSectionRow(
                        items = state.continueWatching,
                        onResumeMovie = onResumeMovie,
                        onResumeSeries = onResumeSeries,
                        onResumeAnime = onResumeAnime,
                    )
                }
            }

            // Top 10 Today with Outlined Rank Numerals
            if (state.top10Today.isNotEmpty()) {
                item(key = "section_top_10") {
                    Top10SectionRow(
                        title = stringResource(R.string.home_section_top_10),
                        items = state.top10Today,
                        onItemClick = openTrackedItem,
                    )
                }
            }

            // Personalized "Picked For You" (powered invisibly by hybrid recommender)
            if (state.forYouItems.isNotEmpty()) {
                item(key = "section_for_you") {
                    PosterSectionRow(
                        title = stringResource(R.string.home_section_for_you),
                        sectionState = HomeSectionState(items = state.forYouItems, isLoading = false),
                        onItemClick = openTrackedItem,
                        onRetry = { viewModel.refreshAll(userInitiated = true) },
                    )
                }
            }

            // Quick Language & Genre Filter Bar
            item(key = "home_quick_filters") {
                HomeQuickFilterBar(
                    filterState = state.filterState,
                    onCategorySelected = viewModel::onFilterCategorySelected,
                    onLanguageSelected = viewModel::onLanguageSelected,
                    onGenreSelected = viewModel::onGenreSelected,
                    onClearFilters = viewModel::clearFilters,
                )
            }

            // Filtered Discovery Row
            if (state.filterState.isActive) {
                item(key = "section_filtered_discovery") {
                    val categoryLabel = if (state.filterState.category == SearchCategory.TV) {
                        stringResource(R.string.search_tab_tv)
                    } else {
                        stringResource(R.string.search_tab_movies)
                    }
                    val filterSummary = buildList {
                        if (state.filterState.language != LanguageFilterOption.ALL) {
                            add(state.filterState.language.label)
                        }
                        if (state.filterState.genre != GenreFilterOption.ALL) {
                            add(state.filterState.genre.label)
                        }
                    }.joinToString(" • ")

                    PosterSectionRow(
                        title = "$filterSummary $categoryLabel",
                        sectionState = state.filterState.section,
                        onItemClick = openTrackedItem,
                        onRetry = viewModel::retryFilteredCatalog,
                    )
                }
            }

            // Trending Now
            item(key = "section_trending") {
                PosterSectionRow(
                    title = stringResource(R.string.home_section_trending),
                    sectionState = state.trending,
                    onItemClick = openTrackedItem,
                    onRetry = { viewModel.refreshSection(HomeSection.TRENDING) },
                )
            }

            // Hindi & Bollywood
            if (state.hindiBollywood.items.isNotEmpty() || state.hindiBollywood.isLoading) {
                item(key = "section_hindi_bollywood") {
                    PosterSectionRow(
                        title = stringResource(R.string.home_section_hindi_bollywood),
                        sectionState = state.hindiBollywood,
                        onItemClick = openTrackedItem,
                        onRetry = viewModel::refreshRegionalRows,
                    )
                }
            }

            // South Indian Hits
            if (state.southIndianHits.items.isNotEmpty() || state.southIndianHits.isLoading) {
                item(key = "section_south_indian") {
                    PosterSectionRow(
                        title = stringResource(R.string.home_section_south_indian),
                        sectionState = state.southIndianHits,
                        onItemClick = openTrackedItem,
                        onRetry = viewModel::refreshRegionalRows,
                    )
                }
            }

            // Hollywood
            if (state.hollywood.items.isNotEmpty() || state.hollywood.isLoading) {
                item(key = "section_hollywood") {
                    PosterSectionRow(
                        title = stringResource(R.string.home_section_hollywood),
                        sectionState = state.hollywood,
                        onItemClick = openTrackedItem,
                        onRetry = viewModel::refreshRegionalRows,
                    )
                }
            }

            // K-Dramas
            if (state.kDramas.items.isNotEmpty() || state.kDramas.isLoading) {
                item(key = "section_kdramas") {
                    PosterSectionRow(
                        title = stringResource(R.string.home_section_kdramas),
                        sectionState = state.kDramas,
                        onItemClick = openTrackedItem,
                        onRetry = viewModel::refreshRegionalRows,
                    )
                }
            }

            // Top Anime
            if (state.topAnime.isNotEmpty()) {
                item(key = "section_top_anime") {
                    TopAnimeSectionRow(
                        title = stringResource(R.string.home_section_top_anime),
                        items = state.topAnime,
                        onAnimeClick = { onOpenAnimeDetail(it.anilistId) },
                    )
                }
            }

            // Acclaimed Classics / Top Rated
            item(key = "section_imdb_top_charts") {
                PosterSectionRow(
                    title = stringResource(R.string.home_section_imdb_top_charts),
                    sectionState = state.imdbTopCharts,
                    onItemClick = openTrackedItem,
                    onRetry = { viewModel.refreshSection(HomeSection.IMDB_TOP_CHARTS) },
                )
            }

            // Free Classics (preserving exact key "section_free" for tests)
            item(key = "section_free") {
                PosterSectionRow(
                    title = stringResource(R.string.home_section_free_archive),
                    sectionState = state.freeToWatch,
                    onItemClick = openTrackedItem,
                    onRetry = { viewModel.refreshSection(HomeSection.FREE_TO_WATCH) },
                )
            }

            // Live TV Channels
            item(key = "section_live") {
                LiveTvSectionRow(
                    title = stringResource(R.string.home_section_live_iptv),
                    sectionState = state.liveTv,
                    selectedLanguageFilter = state.liveTvLanguageFilter,
                    onLanguageFilterSelected = viewModel::onLiveTvLanguageSelected,
                    onItemClick = openTrackedItem,
                    onRetry = { viewModel.refreshSection(HomeSection.LIVE_TV) },
                )
            }

            // Paginated "More to Explore"
            if (state.moreDiscoverItems.isNotEmpty()) {
                item(key = "section_more_discover") {
                    PosterSectionRow(
                        title = stringResource(R.string.home_section_more_discover),
                        sectionState = HomeSectionState(items = state.moreDiscoverItems, isLoading = false),
                        onItemClick = openTrackedItem,
                        onRetry = viewModel::loadMoreCatalog,
                    )
                }
            }

            // End-of-scroll loading footer
            if (state.isLoadingMore) {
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
                            color = CinemaAccentBlue,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.home_loading_more),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Top10SectionRow(
    title: String,
    items: List<MediaItem>,
    onItemClick: (MediaItem) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag("home_top10_section"),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 18.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(
                items = items.take(10),
                key = { _, item -> "top10_${item.mediaKey}" },
            ) { index, item ->
                Top10PosterCard(
                    rank = index + 1,
                    item = item,
                    onClick = { onItemClick(item) },
                )
            }
        }
    }
}

@Composable
private fun HomeQuickFilterBar(
    filterState: HomeFilterState,
    onCategorySelected: (SearchCategory) -> Unit,
    onLanguageSelected: (LanguageFilterOption) -> Unit,
    onGenreSelected: (GenreFilterOption) -> Unit,
    onClearFilters: () -> Unit,
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        selectedContainerColor = MaterialTheme.colorScheme.primary,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    )
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.testTag("home_quick_filters"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = filterState.category == SearchCategory.MOVIES,
                    onClick = { onCategorySelected(SearchCategory.MOVIES) },
                    label = { Text(stringResource(R.string.search_tab_movies)) },
                    colors = chipColors,
                    border = null,
                    modifier = Modifier.testTag("home_filter_cat_movies"),
                )
                FilterChip(
                    selected = filterState.category == SearchCategory.TV,
                    onClick = { onCategorySelected(SearchCategory.TV) },
                    label = { Text(stringResource(R.string.search_tab_tv)) },
                    colors = chipColors,
                    border = null,
                    modifier = Modifier.testTag("home_filter_cat_tv"),
                )
            }
            if (filterState.isActive) {
                TextButton(
                    onClick = onClearFilters,
                    modifier = Modifier.testTag("home_clear_filters_button"),
                ) {
                    Text(stringResource(R.string.filter_clear))
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("home_language_chips"),
        ) {
            items(
                items = LanguageFilterOption.entries.filter { it != LanguageFilterOption.ALL },
                key = { "home_lang_${it.name}" },
            ) { option ->
                FilterChip(
                    selected = filterState.language == option,
                    onClick = { onLanguageSelected(option) },
                    label = { Text(option.label) },
                    colors = chipColors,
                    border = null,
                    modifier = Modifier.testTag("home_lang_${option.name.lowercase()}"),
                )
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("home_genre_chips"),
        ) {
            items(
                items = GenreFilterOption.entries.filter { it != GenreFilterOption.ALL },
                key = { "home_genre_${it.name}" },
            ) { option ->
                FilterChip(
                    selected = filterState.genre == option,
                    onClick = { onGenreSelected(option) },
                    label = { Text(option.label) },
                    colors = chipColors,
                    border = null,
                    modifier = Modifier.testTag("home_genre_${option.name.lowercase()}"),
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
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag("home_continue_watching_section"),
    ) {
        Text(
            text = stringResource(R.string.home_section_continue_watching),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 18.dp),
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                items = items,
                key = { it.stableKey },
            ) { cwItem ->
                when (cwItem) {
                    is HomeContinueWatchingItem.Movie -> {
                        val entry = cwItem.entry
                        ContinueWatchingWideCard(
                            title = entry.item.title,
                            subtitle = stringResource(
                                R.string.library_resume_at,
                                DurationUtils.formatDurationMs(entry.positionMs),
                            ),
                            imageUrl = entry.item.backdropUrl ?: entry.item.posterUrl,
                            progressFraction = entry.progressFraction.takeIf { it > 0f },
                            testTag = "home_cw_movie_${entry.item.exactId}",
                            onClick = { onResumeMovie(entry.item) },
                        )
                    }

                    is HomeContinueWatchingItem.Series -> {
                        val entry = cwItem.entry
                        val season = entry.lastWatchedSeason.coerceAtLeast(1)
                        val ep = entry.lastWatchedEpisode.coerceAtLeast(1)
                        val resumeText = if (entry.lastPositionMs > 0L) {
                            "S$season E$ep • ${DurationUtils.formatDurationMs(entry.lastPositionMs)}"
                        } else {
                            "Season $season • Episode $ep"
                        }
                        ContinueWatchingWideCard(
                            title = entry.title,
                            subtitle = resumeText,
                            imageUrl = entry.backdropUrl ?: entry.posterUrl,
                            progressFraction = entry.progressFraction.takeIf { it > 0f },
                            testTag = "home_cw_series_${entry.exactId}",
                            onClick = { onResumeSeries(entry) },
                        )
                    }

                    is HomeContinueWatchingItem.Anime -> {
                        val entry = cwItem.entry
                        val epNum = entry.lastWatchedEpisodeNumber.coerceAtLeast(1)
                        val resumeText = if (entry.lastPositionMs > 0L) {
                            "Ep $epNum • ${DurationUtils.formatDurationMs(entry.lastPositionMs)}"
                        } else {
                            "Episode $epNum"
                        }
                        ContinueWatchingWideCard(
                            title = entry.title,
                            subtitle = resumeText,
                            imageUrl = entry.bannerImageUrl ?: entry.coverImageUrl,
                            progressFraction = null,
                            testTag = "home_cw_anime_${entry.anilistId}",
                            onClick = { onResumeAnime(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueWatchingWideCard(
    title: String,
    subtitle: String,
    imageUrl: String?,
    progressFraction: Float?,
    testTag: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(232.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            PixelSizedImage(
                url = imageUrl,
                contentDescription = "$title resume artwork",
                width = 232.dp,
                height = 130.dp,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0x220F1014), Color(0xCC0F1014)),
                        ),
                    ),
            )
            Surface(
                color = Color(0xCC0F1014),
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Resume $title",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            if (progressFraction != null) {
                LinearProgressIndicator(
                    progress = { progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .align(Alignment.BottomCenter),
                    color = CinemaAccentBlue,
                    trackColor = Color.White.copy(alpha = 0.22f),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PosterSectionRow(
    title: String,
    sectionState: HomeSectionState,
    onItemClick: (MediaItem) -> Unit,
    onRetry: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 18.dp),
        )

        if (sectionState.error != null && sectionState.items.isEmpty()) {
            FriendlyErrorBanner(
                messageRes = sectionState.error.messageRes,
                onRetry = onRetry,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else if (sectionState.isLoading) {
            // Aspect-ratio matched 2:3 shimmer skeletons
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                userScrollEnabled = false,
            ) {
                items(count = 5, key = { "skeleton_poster_$title-$it" }) {
                    Column(modifier = Modifier.width(124.dp)) {
                        ShimmerBox(modifier = Modifier.size(width = 124.dp, height = 186.dp), cornerRadius = 12.dp)
                        Spacer(modifier = Modifier.height(7.dp))
                        ShimmerBox(
                            modifier = Modifier
                                .fillMaxWidth(0.82f)
                                .height(13.dp),
                            cornerRadius = 5.dp,
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        ShimmerBox(
                            modifier = Modifier
                                .fillMaxWidth(0.50f)
                                .height(10.dp),
                            cornerRadius = 5.dp,
                        )
                    }
                }
            }
        } else if (sectionState.items.isEmpty()) {
            Text(
                text = stringResource(R.string.search_no_results),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else {
            if (sectionState.error != null) {
                FriendlyErrorBanner(
                    messageRes = sectionState.error.messageRes,
                    onRetry = onRetry,
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    items = sectionState.items,
                    key = { it.mediaKey },
                ) { item ->
                    PosterCard(
                        item = item,
                        onClick = { onItemClick(item) },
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
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 18.dp),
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
                FilterChip(
                    selected = selectedLanguageFilter == option,
                    onClick = { onLanguageFilterSelected(option) },
                    label = { Text(option.label) },
                    border = null,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.testTag("home_iptv_lang_${option.name.lowercase()}"),
                )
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
                        modifier = Modifier.size(width = 188.dp, height = 160.dp),
                        cornerRadius = 12.dp,
                    )
                }
            }
        } else if (sectionState.items.isEmpty()) {
            Text(
                text = stringResource(R.string.search_no_results),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag("home_top_anime_section"),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 18.dp),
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
                        .clickable(role = Role.Button, onClick = { onAnimeClick(anime) })
                        .testTag("home_anime_card_${anime.anilistId}"),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 124.dp, height = 186.dp)
                            .clip(RoundedCornerShape(12.dp)),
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
                                color = Color(0xCC0F1014),
                                shape = RoundedCornerShape(6.dp),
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
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
