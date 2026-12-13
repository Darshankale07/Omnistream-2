package com.example.ui.details

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.DurationUtils
import com.example.core.ScheduleTimeFormatter
import com.example.data.download.DownloadStatus
import com.example.data.download.OfflineDownloadItem
import com.example.domain.model.FranchiseCollection
import com.example.domain.model.MediaCollectionStatus
import com.example.domain.model.MediaItem
import com.example.domain.model.MultiSourceRatings
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvEpisodeProgress
import com.example.domain.model.TvSeasonSummary
import com.example.domain.model.TvUpcomingEpisode
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.PosterCard
import com.example.ui.components.SourcePill
import com.example.ui.theme.OmniIcons
import java.util.Locale

@Composable
fun CollectionStatusDialog(
    currentStatus: MediaCollectionStatus?,
    onSelectStatus: (MediaCollectionStatus) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_collection_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MediaCollectionStatus.entries.forEach { status ->
                    val selected = currentStatus == status
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) {
                                onSelectStatus(status)
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                            .testTag("collection_status_option_${status.name.lowercase()}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = status.displayLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (currentStatus != null) {
                TextButton(
                    onClick = {
                        onRemove()
                        onDismiss()
                    },
                    modifier = Modifier.testTag("collection_status_remove_button"),
                ) {
                    Text(
                        text = stringResource(R.string.anime_remove_from_list),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
fun MultiSourceRatingsStrip(
    tmdbRating: Double?,
    ratings: MultiSourceRatings?,
    modifier: Modifier = Modifier,
) {
    val badges = remember(tmdbRating, ratings) {
        buildList {
            ratings?.imdbRating?.let { score ->
                add(RatingBadgeSpec("IMDb", String.format(Locale.US, "%.1f/10", score), Color(0xFFF5C518), Color(0xFF141100)))
            }
            ratings?.rottenTomatoesTomatometer?.let { rt ->
                val bg = if (rt >= 60) Color(0xFFFA320A) else Color(0xFF3E6B48)
                add(RatingBadgeSpec("RT", "$rt%", bg, Color.White))
            }
            ratings?.metacriticScore?.let { mc ->
                val bg = when {
                    mc >= 61 -> Color(0xFF2E7D32)
                    mc >= 40 -> Color(0xFFF9A825)
                    else -> Color(0xFFC62828)
                }
                add(RatingBadgeSpec("MC", "$mc", bg, Color.White))
            }
            ratings?.letterboxdRating?.let { lb ->
                add(RatingBadgeSpec("Letterboxd", String.format(Locale.US, "%.1f/5", lb), Color(0xFF00C030), Color(0xFF041C08)))
            }
            tmdbRating?.takeIf { it > 0.0 }?.let { tmdb ->
                add(RatingBadgeSpec("TMDB", String.format(Locale.US, "%.1f", tmdb), Color(0xFF01B4E4), Color(0xFF02161C)))
            }
        }
    }
    if (badges.isEmpty()) return

    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("details_ratings_strip"),
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(items = badges, key = { "rating_badge_${it.label}" }) { badge ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.testTag("rating_badge_${badge.label.lowercase(Locale.US)}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        color = badge.accentBg,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = badge.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badge.accentFg,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = badge.value,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private data class RatingBadgeSpec(
    val label: String,
    val value: String,
    val accentBg: Color,
    val accentFg: Color,
)

@Composable
fun UpcomingEpisodeCountdownBanner(
    upcoming: TvUpcomingEpisode,
    modifier: Modifier = Modifier,
) {
    val countdown = remember(upcoming) {
        ScheduleTimeFormatter.formatCountdown(
            targetEpochSeconds = upcoming.airEpochSeconds,
            fallbackAirDate = upcoming.airDate,
        )
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("details_upcoming_episode_banner"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.details_next_episode_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "S${upcoming.seasonNumber} E${upcoming.episodeNumber} • ${upcoming.episodeTitle}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Surface(
                color = MaterialTheme.colorScheme.secondary,
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = countdown,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
fun TvSeasonsAndEpisodesSection(
    seasons: List<TvSeasonSummary>,
    seasonState: SeasonEpisodesState,
    episodeProgress: Map<Pair<Int, Int>, TvEpisodeProgress>,
    canPlayInApp: Boolean,
    isTvMazeFallback: Boolean,
    onSelectSeason: (Int) -> Unit,
    onPlayEpisode: (TvEpisode) -> Unit,
    onToggleEpisodeWatched: (TvEpisode) -> Unit,
    downloads: List<OfflineDownloadItem> = emptyList(),
    onDownloadEpisode: ((TvEpisode) -> Unit)? = null,
) {
    var dropdownExpanded by remember { mutableStateOf(false) }
    var episodesExpanded by rememberSaveable { mutableStateOf(true) }

    val activeSeason = remember(seasons, seasonState.selectedSeasonNumber) {
        seasons.firstOrNull { it.seasonNumber == seasonState.selectedSeasonNumber } ?: seasons.firstOrNull()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .testTag("details_tv_seasons_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.details_seasons_episodes),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (isTvMazeFallback) {
                    Text(
                        text = stringResource(R.string.details_tvmaze_fallback_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }

            // Expand / collapse episodes toggle
            IconButton(
                onClick = { episodesExpanded = !episodesExpanded },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("details_episodes_expand_toggle"),
            ) {
                Icon(
                    imageVector = if (episodesExpanded) {
                        Icons.Filled.KeyboardArrowUp
                    } else {
                        Icons.Filled.KeyboardArrowDown
                    },
                    contentDescription = if (episodesExpanded) "Collapse episodes" else "Expand episodes",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Season Selector Dropdown
        if (seasons.isNotEmpty()) {
            Box {
                OutlinedButton(
                    onClick = { dropdownExpanded = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("details_season_selector"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val label = buildString {
                            append(activeSeason?.name ?: "Season ${seasonState.selectedSeasonNumber}")
                            val count = activeSeason?.episodeCount?.takeIf { it > 0 }
                                ?: seasonState.episodes.size.takeIf { it > 0 }
                            if (count != null) append(" • $count episodes")
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Select season",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false },
                ) {
                    seasons.forEach { season ->
                        val isSelected = season.seasonNumber == seasonState.selectedSeasonNumber
                        DropdownMenuItem(
                            text = {
                                val countSuffix = if (season.episodeCount > 0) " (${season.episodeCount} eps)" else ""
                                Text(
                                    text = "${season.name}$countSuffix",
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            onClick = {
                                dropdownExpanded = false
                                onSelectSeason(season.seasonNumber)
                            },
                            modifier = Modifier.testTag("season_option_${season.seasonNumber}"),
                        )
                    }
                }
            }

            if (seasons.size > 1) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("details_season_tabs"),
                ) {
                    items(items = seasons, key = { "tv_season_tab_${it.seasonNumber}" }) { season ->
                        val isSelected = season.seasonNumber == seasonState.selectedSeasonNumber
                        androidx.compose.material3.FilterChip(
                            selected = isSelected,
                            onClick = { onSelectSeason(season.seasonNumber) },
                            label = { Text("S${season.seasonNumber}") },
                            modifier = Modifier.testTag("season_tab_${season.seasonNumber}"),
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = episodesExpanded) {
            val episodePages = remember(seasonState.episodes) {
                if (seasonState.episodes.size > 50) seasonState.episodes.chunked(50) else listOf(seasonState.episodes)
            }
            var selectedEpPage by rememberSaveable(seasonState.selectedSeasonNumber) {
                androidx.compose.runtime.mutableIntStateOf(0)
            }
            val safeEpPage = selectedEpPage.coerceIn(0, (episodePages.size - 1).coerceAtLeast(0))
            val displayedEpisodes = episodePages.getOrNull(safeEpPage).orEmpty()

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (episodePages.size > 1 && !seasonState.isLoading && seasonState.error == null) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(episodePages.indices.toList(), key = { "tv_ep_range_$it" }) { pageIdx ->
                            val firstEp = episodePages[pageIdx].firstOrNull()?.episodeNumber ?: 1
                            val lastEp = episodePages[pageIdx].lastOrNull()?.episodeNumber ?: firstEp
                            androidx.compose.material3.FilterChip(
                                selected = pageIdx == safeEpPage,
                                onClick = { selectedEpPage = pageIdx },
                                label = { Text("$firstEp–$lastEp") },
                                modifier = Modifier.testTag("tv_episode_range_$pageIdx"),
                            )
                        }
                    }
                }
                when {
                    seasonState.isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }

                    seasonState.error != null -> {
                        FriendlyErrorBanner(
                            messageRes = seasonState.error.messageRes,
                            onRetry = { onSelectSeason(seasonState.selectedSeasonNumber) },
                        )
                    }

                    seasonState.episodes.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.details_no_episodes_season),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    else -> {
                        displayedEpisodes.forEach { episode ->
                            val progress = episodeProgress[episode.seasonNumber to episode.episodeNumber]
                            val epDownload = downloads.firstOrNull {
                                it.season == episode.seasonNumber && it.episode == episode.episodeNumber
                            }
                            TvEpisodeRowCard(
                                episode = episode,
                                progress = progress,
                                downloadStatus = epDownload?.status,
                                canPlayInApp = canPlayInApp,
                                onPlay = { onPlayEpisode(episode) },
                                onToggleWatched = { onToggleEpisodeWatched(episode) },
                                onDownload = onDownloadEpisode?.let { cb -> { cb(episode) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvEpisodeRowCard(
    episode: TvEpisode,
    progress: TvEpisodeProgress?,
    downloadStatus: DownloadStatus?,
    canPlayInApp: Boolean,
    onPlay: () -> Unit,
    @Suppress("UNUSED_PARAMETER")
    onToggleWatched: () -> Unit,
    onDownload: (() -> Unit)?,
) {
    val isWatched = progress?.watched == true
    val hasResume = !isWatched &&
        progress != null &&
        progress.positionMs >= com.example.domain.model.PlaybackProgressCtaHelper.MIN_RESUME_POSITION_MS

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button) {
                if (canPlayInApp) onPlay()
            }
            .testTag("tv_episode_s${episode.seasonNumber}_e${episode.episodeNumber}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isWatched) {
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 112.dp, height = 68.dp)
                        .clip(RoundedCornerShape(10.dp)),
                ) {
                    PixelSizedImage(
                        url = episode.stillUrl,
                        contentDescription = "Episode ${episode.episodeNumber} thumbnail",
                        width = 112.dp,
                        height = 68.dp,
                        modifier = Modifier.matchParentSize(),
                    )
                    Surface(
                        color = Color(0xBB090B10),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(5.dp),
                    ) {
                        Text(
                            text = "E${episode.episodeNumber}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (isWatched) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondary,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Watched",
                                tint = MaterialTheme.colorScheme.onSecondary,
                                modifier = Modifier
                                    .padding(3.dp)
                                    .size(12.dp),
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = episode.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val metaLine = remember(episode.runtimeMinutes, episode.airDate, episode.imdbRating, episode.rating, progress) {
                        buildList {
                            episode.imdbRating?.let { add(String.format(Locale.US, "★ %.1f IMDb", it)) }
                                ?: episode.rating?.let { add(String.format(Locale.US, "★ %.1f", it)) }
                            episode.runtimeMinutes?.let { add("${it}m") }
                            episode.airDate?.let { add(it) }
                            if (hasResume && progress != null) {
                                if (progress.durationMs > 0L) {
                                    val minsLeft = com.example.domain.model.PlaybackProgressCtaHelper.remainingMinutes(
                                        progress.positionMs,
                                        progress.durationMs,
                                    )
                                    add("${minsLeft}m left")
                                } else {
                                    add("Resume ${DurationUtils.formatDurationMs(progress.positionMs)}")
                                }
                            } else if (isWatched) {
                                add("✓ Watched")
                            }
                        }.joinToString(" • ")
                    }
                    if (metaLine.isNotBlank()) {
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                hasResume -> MaterialTheme.colorScheme.primary
                                isWatched -> MaterialTheme.colorScheme.secondary
                                episode.imdbRating != null -> Color(0xFFF5C518)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (episode.overview.isNotBlank()) {
                        Text(
                            text = episode.overview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (canPlayInApp) {
                        IconButton(
                            onClick = onPlay,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("tv_episode_play_s${episode.seasonNumber}_e${episode.episodeNumber}"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = if (hasResume) "Resume Episode ${episode.episodeNumber}" else "Play Episode ${episode.episodeNumber}",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (onDownload != null) {
                        IconButton(
                            onClick = onDownload,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("tv_episode_download_s${episode.seasonNumber}_e${episode.episodeNumber}"),
                        ) {
                            when (downloadStatus) {
                                DownloadStatus.COMPLETED -> Icon(
                                    imageVector = OmniIcons.DownloadDone,
                                    contentDescription = "Episode ${episode.episodeNumber} downloaded",
                                    tint = MaterialTheme.colorScheme.secondary,
                                )

                                DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )

                                else -> Icon(
                                    imageVector = OmniIcons.Download,
                                    contentDescription = "Download Episode ${episode.episodeNumber}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (hasResume && progress != null) {
                val fraction = if (progress.durationMs > 0L) {
                    com.example.domain.model.PlaybackProgressCtaHelper
                        .progressFraction(progress.positionMs, progress.durationMs)
                        .coerceIn(0.04f, 0.98f)
                } else {
                    0.15f
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}

@Composable
fun FranchiseCollectionRow(
    franchise: FranchiseCollection,
    currentMovieId: String,
    onOpenMovie: (MediaItem) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("details_franchise_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            SourcePill(
                text = stringResource(R.string.details_franchise_badge),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = franchise.name,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                items = franchise.parts,
                key = { "franchise_${it.mediaKey}" },
            ) { part ->
                val isCurrent = part.exactId == currentMovieId
                Box {
                    PosterCard(
                        item = part,
                        onClick = { if (!isCurrent) onOpenMovie(part) },
                        width = 118.dp,
                        posterHeight = 176.dp,
                    )
                    if (isCurrent) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp),
                        ) {
                            Text(
                                text = "NOW",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
