package com.example.anime.ui.catalog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeStatus
import com.example.core.ScheduleTimeFormatter
import com.example.domain.model.AnimeAiringScheduleEntry
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.ShimmerBox
import com.example.ui.components.SourcePill

private val ANIME_GENRES = listOf(
    "Action",
    "Adventure",
    "Comedy",
    "Drama",
    "Fantasy",
    "Mystery",
    "Romance",
    "Sci-Fi",
    "Slice of Life",
    "Supernatural",
    "Thriller",
)

private val ANIME_STATUS_FILTERS = listOf(
    AnimeStatus.RELEASING to "Airing",
    AnimeStatus.FINISHED to "Finished",
    AnimeStatus.NOT_YET_RELEASED to "Upcoming",
)

private val ANIME_SEGMENT_LABELS = listOf(
    "Discover",
    "Schedule (IST)",
    "My Anime",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnimeCatalogScreen(
    viewModel: AnimeCatalogViewModel,
    onOpenAnimeDetail: (Int) -> Unit,
    onResumeAnimeEpisode: (AnimeCollectionEntry) -> Unit,
    onOpenSearch: (() -> Unit)? = null,
    onOpenAiringAlerts: (() -> Unit)? = null,
    onOpenMore: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showInlineAnimeSearch by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        com.example.ui.components.MidnightFloatingHeader(
            isScrolled = true,
            onOpenSearch = {
                if (onOpenSearch != null) onOpenSearch() else showInlineAnimeSearch = !showInlineAnimeSearch
            },
            onOpenAiringAlerts = {
                if (onOpenAiringAlerts != null) onOpenAiringAlerts() else selectedTab = 1
            },
            onOpenProfileMore = onOpenMore,
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Clean Midnight Glass 3-segment switcher: Discover | Schedule (IST) | My Anime
        com.example.ui.components.MidnightGlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(999.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ANIME_SEGMENT_LABELS.forEachIndexed { index, label ->
                    val selected = !showInlineAnimeSearch && selectedTab == index
                    val pillShape = RoundedCornerShape(999.dp)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(pillShape)
                            .then(
                                if (selected) {
                                    Modifier.background(com.example.ui.theme.BrandPrimaryBrush)
                                } else {
                                    Modifier.background(Color.Transparent)
                                },
                            )
                            .clickable(role = Role.Tab) {
                                showInlineAnimeSearch = false
                                selectedTab = index
                            }
                            .padding(vertical = 10.dp)
                            .testTag("anime_mode_tab_$index"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (showInlineAnimeSearch) {
            AnimeSearchTab(
                state = state.search,
                onQueryChange = viewModel::onSearchQueryChange,
                onGenreChange = viewModel::onGenreFilterChange,
                onStatusChange = viewModel::onStatusFilterChange,
                onRetry = viewModel::retrySearch,
                onOpenAnimeDetail = onOpenAnimeDetail,
            )
        } else {
            when (selectedTab) {
                0 -> AnimeDiscoverTab(
                    state = state,
                    onRefresh = { viewModel.refreshFeeds(forceRefresh = true) },
                    onRetrySection = viewModel::retrySection,
                    onOpenAnimeDetail = onOpenAnimeDetail,
                )

                1 -> AnimeAiringScheduleTab(
                    state = state.schedule,
                    onSelectDay = viewModel::onScheduleDaySelected,
                    onRefresh = { viewModel.loadSchedule(forceRefresh = true) },
                    onOpenAnimeDetail = onOpenAnimeDetail,
                )

                else -> AnimeCollectionTab(
                    entries = state.collection,
                    onOpenAnimeDetail = onOpenAnimeDetail,
                    onResumeEpisode = onResumeAnimeEpisode,
                    onRemove = viewModel::removeFromCollection,
                )
            }
        }
    }
}

@Composable
private fun AnimeAiringScheduleTab(
    state: AnimeScheduleUiState,
    onSelectDay: (Int) -> Unit,
    onRefresh: () -> Unit,
    onOpenAnimeDetail: (Int) -> Unit,
) {
    val entriesByDay = remember(state.entries) {
        state.entries.groupBy { entry ->
            ScheduleTimeFormatter.localDayOfWeekIndex(entry.airingAtEpochSeconds * 1000L)
        }
    }
    val todayIndex = remember {
        ScheduleTimeFormatter.localDayOfWeekIndex(System.currentTimeMillis())
    }
    val dayEntries = remember(entriesByDay, state.selectedDayIndex) {
        entriesByDay[state.selectedDayIndex].orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("anime_schedule_tab"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.anime_schedule_subtitle),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onRefresh,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("anime_schedule_refresh_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Refresh airing schedule",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // Mon - Sun 7-day rolling tabs
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("anime_schedule_day_tabs"),
        ) {
            items(
                count = ScheduleTimeFormatter.DAY_LABELS.size,
                key = { "schedule_day_$it" },
            ) { dayIndex ->
                val dayLabel = ScheduleTimeFormatter.DAY_LABELS[dayIndex]
                val count = entriesByDay[dayIndex]?.size ?: 0
                val isToday = dayIndex == todayIndex
                val labelText = buildString {
                    append(dayLabel)
                    if (isToday) append(" •")
                    if (count > 0) append(" ($count)")
                }
                FilterChip(
                    selected = state.selectedDayIndex == dayIndex,
                    onClick = { onSelectDay(dayIndex) },
                    label = { Text(labelText) },
                    modifier = Modifier.testTag("anime_schedule_day_$dayIndex"),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (state.rateLimitRetryAfterSeconds != null && state.entries.isNotEmpty()) {
            RateLimitCachedBanner(
                retryAfterSeconds = state.rateLimitRetryAfterSeconds,
                onRetry = onRefresh,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        when {
            state.error != null && state.entries.isEmpty() -> {
                Box(modifier = Modifier.padding(20.dp)) {
                    FriendlyErrorBanner(
                        messageRes = mapAnimeErrorRes(state.error),
                        onRetry = onRefresh,
                    )
                }
            }

            state.isLoading && state.entries.isEmpty() -> {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(5, key = { "schedule_skel_$it" }) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ShimmerBox(modifier = Modifier.size(64.dp, 92.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ShimmerBox(modifier = Modifier.fillMaxWidth(0.75f).height(18.dp), cornerRadius = 6.dp)
                                ShimmerBox(modifier = Modifier.fillMaxWidth(0.45f).height(14.dp), cornerRadius = 6.dp)
                            }
                        }
                    }
                }
            }

            dayEntries.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.anime_schedule_empty_day),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.testTag("anime_schedule_list"),
                ) {
                    items(
                        items = dayEntries,
                        key = { "${it.anilistId}_${it.episodeNumber}_${it.airingAtEpochSeconds}" },
                    ) { entry ->
                        AnimeScheduleRowCard(
                            entry = entry,
                            onClick = { onOpenAnimeDetail(entry.anilistId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimeScheduleRowCard(
    entry: AnimeAiringScheduleEntry,
    onClick: () -> Unit,
) {
    val airTimeLocal = remember(entry.airingAtEpochSeconds) {
        ScheduleTimeFormatter.formatLocalAirTime(entry.airingAtEpochSeconds)
    }
    val airDateLocal = remember(entry.airingAtEpochSeconds) {
        ScheduleTimeFormatter.formatLocalShortDate(entry.airingAtEpochSeconds)
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("anime_schedule_item_${entry.anilistId}_ep${entry.episodeNumber}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PixelSizedImage(
                url = entry.coverImageUrl,
                contentDescription = "${entry.title} cover",
                width = 60.dp,
                height = 86.dp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourcePill(
                        text = "EP ${entry.episodeNumber}",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    SourcePill(
                        text = airTimeLocal,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = airDateLocal,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnimeDiscoverTab(
    state: AnimeCatalogUiState,
    onRefresh: () -> Unit,
    onRetrySection: (AnimeFeedSection) -> Unit,
    onOpenAnimeDetail: (Int) -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier
            .fillMaxSize()
            .testTag("anime_discover_pull_refresh"),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            state.rateLimitNoticeSeconds?.let { retrySec ->
                item(key = "anime_rate_limit_notice") {
                    RateLimitCachedBanner(
                        retryAfterSeconds = retrySec,
                        onRetry = onRefresh,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
            item(key = "anime_trending") {
                AnimeCarouselSection(
                    title = stringResource(R.string.anime_section_trending),
                    sectionState = state.trending,
                    onItemClick = { onOpenAnimeDetail(it.anilistId) },
                    onRetry = { onRetrySection(AnimeFeedSection.TRENDING) },
                )
            }
            item(key = "anime_airing") {
                AnimeCarouselSection(
                    title = stringResource(R.string.anime_section_airing),
                    sectionState = state.airing,
                    onItemClick = { onOpenAnimeDetail(it.anilistId) },
                    onRetry = { onRetrySection(AnimeFeedSection.CURRENTLY_AIRING) },
                )
            }
            item(key = "anime_top_rated") {
                AnimeCarouselSection(
                    title = stringResource(R.string.anime_section_top_rated),
                    sectionState = state.topRated,
                    onItemClick = { onOpenAnimeDetail(it.anilistId) },
                    onRetry = { onRetrySection(AnimeFeedSection.TOP_RATED) },
                )
            }
            item(key = "anime_popular_season") {
                AnimeCarouselSection(
                    title = stringResource(R.string.anime_section_popular_season),
                    sectionState = state.popularThisSeason,
                    onItemClick = { onOpenAnimeDetail(it.anilistId) },
                    onRetry = { onRetrySection(AnimeFeedSection.POPULAR_THIS_SEASON) },
                )
            }
        }
    }
}

@Composable
internal fun RateLimitCachedBanner(
    retryAfterSeconds: Int,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("anime_rate_limit_cached_banner"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.anime_rate_limit_cached, retryAfterSeconds.coerceAtLeast(1)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onRetry,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("anime_rate_limit_retry_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.action_retry),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun AnimeCarouselSection(
    title: String,
    sectionState: AnimeSectionUiState,
    onItemClick: (AnimeItem) -> Unit,
    onRetry: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        when {
            sectionState.error != null && sectionState.items.isEmpty() -> {
                FriendlyErrorBanner(
                    messageRes = mapAnimeErrorRes(sectionState.error),
                    onRetry = onRetry,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }

            sectionState.isLoading -> {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    userScrollEnabled = false,
                ) {
                    items(5, key = { "anime_skel_$title-$it" }) {
                        Column(modifier = Modifier.width(128.dp)) {
                            ShimmerBox(modifier = Modifier.size(128.dp, 192.dp))
                            Spacer(modifier = Modifier.height(8.dp))
                            ShimmerBox(modifier = Modifier.fillMaxWidth(0.85f).height(14.dp), cornerRadius = 6.dp)
                        }
                    }
                }
            }

            else -> {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(items = sectionState.items, key = { it.anilistId }) { item ->
                        AnimePosterCard(item = item, onClick = { onItemClick(item) })
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimePosterCard(
    item: AnimeItem,
    onClick: () -> Unit,
) {
    val desc = remember(item.title, item.averageScore, item.episodeCount) {
        buildString {
            append(item.title)
            item.averageScore?.let { append(", score $it percent") }
            item.episodeCount?.let { append(", $it episodes") }
        }
    }
    Column(
        modifier = Modifier
            .width(128.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc }
            .testTag("anime_card_${item.anilistId}"),
    ) {
        Box(
            modifier = Modifier
                .size(128.dp, 192.dp)
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
        ) {
            PixelSizedImage(
                url = item.coverImageUrl,
                contentDescription = null,
                width = 128.dp,
                height = 192.dp,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC090B10)))),
            )
            if (item.status == AnimeStatus.RELEASING) {
                SourcePill(
                    text = "AIRING",
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                )
            }
            item.averageScore?.takeIf { it > 0 }?.let { score ->
                Surface(
                    color = Color(0xCC090B10),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "$score%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            if (item.hasHindiDub || com.example.anime.data.remote.anilist.AnimeIdMappingRepository.hasKnownHindiDub(item.anilistId)) {
                Surface(
                    color = Color(0xDD6C5CE7),
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(7.dp)
                        .testTag("anime_hindi_dub_badge_${item.anilistId}"),
                ) {
                    Text(
                        text = "Hindi Dub",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = remember(item.seasonYear, item.episodeCount) {
            listOfNotNull(
                item.seasonYear?.toString(),
                item.episodeCount?.let { "$it ep" },
            ).joinToString(" • ")
        }
        if (meta.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AnimeSearchTab(
    state: AnimeSearchUiState,
    onQueryChange: (String) -> Unit,
    onGenreChange: (String?) -> Unit,
    onStatusChange: (AnimeStatus?) -> Unit,
    onRetry: () -> Unit,
    onOpenAnimeDetail: (Int) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            placeholder = { Text(stringResource(R.string.anime_search_hint)) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.search_clear_cd))
                    }
                }
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .testTag("anime_search_input"),
        )

        // Status filter chips
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "status_all") {
                FilterChip(
                    selected = state.selectedStatus == null,
                    onClick = { onStatusChange(null) },
                    label = { Text(stringResource(R.string.anime_filter_all)) },
                )
            }
            items(ANIME_STATUS_FILTERS, key = { it.first.name }) { (status, label) ->
                FilterChip(
                    selected = state.selectedStatus == status,
                    onClick = { onStatusChange(if (state.selectedStatus == status) null else status) },
                    label = { Text(label) },
                )
            }
        }

        // Genre filter chips
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "genre_all") {
                FilterChip(
                    selected = state.selectedGenre == null,
                    onClick = { onGenreChange(null) },
                    label = { Text("All Genres") },
                )
            }
            items(ANIME_GENRES, key = { it }) { genre ->
                FilterChip(
                    selected = state.selectedGenre == genre,
                    onClick = { onGenreChange(if (state.selectedGenre == genre) null else genre) },
                    label = { Text(genre) },
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.error != null -> {
                    Box(modifier = Modifier.padding(20.dp)) {
                        FriendlyErrorBanner(
                            messageRes = mapAnimeErrorRes(state.error),
                            onRetry = onRetry,
                        )
                    }
                }

                state.isLoading -> {
                    LazyColumn(
                        contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(5, key = { "anime_search_skel_$it" }) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ShimmerBox(modifier = Modifier.size(72.dp, 104.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ShimmerBox(modifier = Modifier.fillMaxWidth(0.75f).height(18.dp), cornerRadius = 6.dp)
                                    ShimmerBox(modifier = Modifier.fillMaxWidth(0.5f).height(14.dp), cornerRadius = 6.dp)
                                }
                            }
                        }
                    }
                }

                !state.hasSearched -> {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Type a title or choose a genre/status filter to explore AniList.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                state.results.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.search_no_results),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(items = state.results, key = { it.anilistId }) { item ->
                            AnimeSearchRow(item = item, onClick = { onOpenAnimeDetail(item.anilistId) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimeSearchRow(
    item: AnimeItem,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("anime_search_row_${item.anilistId}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelSizedImage(
                url = item.coverImageUrl,
                contentDescription = null,
                width = 72.dp,
                height = 104.dp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    item.seasonYear?.toString(),
                    item.episodeCount?.let { "$it episodes" },
                    item.averageScore?.let { "★ $it%" },
                ).joinToString(" • ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (item.genres.isNotEmpty()) {
                    Text(
                        text = item.genres.take(3).joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun AnimeCollectionTab(
    entries: List<AnimeCollectionEntry>,
    onOpenAnimeDetail: (Int) -> Unit,
    onResumeEpisode: (AnimeCollectionEntry) -> Unit,
    onRemove: (Int) -> Unit,
) {
    var selectedStatus by rememberSaveable { mutableStateOf(AnimeCollectionStatus.WATCHING) }
    val filtered by remember(entries, selectedStatus) {
        derivedStateOf { entries.filter { it.status == selectedStatus } }
    }
    val countsByStatus by remember(entries) {
        derivedStateOf { entries.groupingBy { it.status }.eachCount() }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(AnimeCollectionStatus.entries, key = { it.name }) { status ->
                val count = countsByStatus[status] ?: 0
                FilterChip(
                    selected = selectedStatus == status,
                    onClick = { selectedStatus = status },
                    label = { Text("${status.label} ($count)") },
                    modifier = Modifier.testTag("collection_status_${status.name.lowercase()}"),
                )
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.anime_collection_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items = filtered, key = { it.anilistId }) { entry ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(role = Role.Button) { onOpenAnimeDetail(entry.anilistId) }
                            .testTag("anime_collection_card_${entry.anilistId}"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PixelSizedImage(
                                url = entry.coverImageUrl,
                                contentDescription = null,
                                width = 68.dp,
                                height = 98.dp,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = entry.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val progressText = if (entry.totalEpisodes != null && entry.totalEpisodes > 0) {
                                    "Episode ${entry.lastWatchedEpisodeNumber} / ${entry.totalEpisodes}"
                                } else {
                                    "Last watched: Ep ${entry.lastWatchedEpisodeNumber}"
                                }
                                Text(
                                    text = progressText,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (entry.totalEpisodes != null && entry.totalEpisodes > 0) {
                                    val fraction = (entry.lastWatchedEpisodeNumber.toFloat() / entry.totalEpisodes.toFloat())
                                        .coerceIn(0f, 1f)
                                    LinearProgressIndicator(
                                        progress = { fraction },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                    )
                                }
                            }
                            if (!entry.lastWatchedEpisodeId.isNullOrBlank()) {
                                IconButton(
                                    onClick = { onResumeEpisode(entry) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = "Resume ${entry.title}",
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onRemove(entry.anilistId) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "Remove ${entry.title}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun mapAnimeErrorRes(reason: AnimeErrorReason): Int = when (reason) {
    AnimeErrorReason.RATE_LIMITED -> R.string.anime_error_rate_limited
    AnimeErrorReason.PROVIDER_NOT_CONFIGURED -> R.string.anime_error_provider_unconfigured
    AnimeErrorReason.NON_HTTPS_BLOCKED -> R.string.error_stream_not_https
    AnimeErrorReason.NO_PLAYABLE_STREAM -> R.string.error_stream_unverified
    AnimeErrorReason.NOT_FOUND -> R.string.anime_error_no_episodes
    else -> R.string.error_network_friendly
}
