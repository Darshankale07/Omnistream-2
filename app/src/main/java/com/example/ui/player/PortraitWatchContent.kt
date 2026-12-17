package com.example.ui.player

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.anime.domain.model.AnimeEpisode
import com.example.domain.model.MediaItem
import com.example.domain.model.TvEpisode
import com.example.ui.theme.OmniIcons
import java.util.Locale

/**
 * Below-the-player Portrait Watch Screen metadata, expandable synopsis, compact action pills,
 * active-highlighted Season/Episode selector, and "Up Next" list.
 */
@Composable
fun PortraitWatchMetadataContent(
    state: PlayerUiState,
    ambientGlowColor: Color,
    onToggleMyList: () -> Unit,
    onDownload: () -> Unit,
    onOpenAudioSubtitles: () -> Unit,
    onOpenWatchParty: () -> Unit,
    onOpenMoreOptions: () -> Unit,
    onOpenSwitchServer: () -> Unit,
    onSelectSeason: (Int) -> Unit,
    onSelectSeriesEpisode: (TvEpisode) -> Unit,
    onSelectAnimeEpisode: (AnimeEpisode) -> Unit,
    onSelectUpNextItem: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var synopsisExpanded by remember(state.baseTitle) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ambientGlowColor.copy(alpha = 0.24f),
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background,
                    ),
                ),
            ),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .testTag("portrait_watch_metadata_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Title, metadata pills & expandable synopsis
            item(key = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.title.ifBlank { state.baseTitle },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.testTag("portrait_watch_title"),
                    )

                    val metaBadges = buildList {
                        state.year?.takeIf { it.isNotBlank() }?.let { add(it) }
                        state.rating?.takeIf { it > 0.0 }?.let {
                            add("★ ${String.format(Locale.US, "%.1f", it)}")
                        }
                        if (!state.activeServerDisplayName.isNullOrBlank()) {
                            add(state.activeServerDisplayName)
                        }
                        if (state.selectedQualityLabel.isNotBlank()) {
                            add(state.selectedQualityLabel)
                        }
                    }
                    if (metaBadges.isNotEmpty()) {
                        Text(
                            text = metaBadges.joinToString("  •  "),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (state.overview.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { synopsisExpanded = !synopsisExpanded }
                                .padding(vertical = 2.dp)
                                .testTag("portrait_watch_synopsis"),
                        ) {
                            Text(
                                text = state.overview,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    if (synopsisExpanded) R.string.watch_synopsis_less else R.string.watch_synopsis_more,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }

            // Compact Action Pills Row (My List, Download, Audio & Subtitles, Watch Party, More, Switch Server)
            item(key = "actions") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    item {
                        WatchActionPill(
                            icon = if (state.isInMyList) OmniIcons.BookmarkFilled else OmniIcons.BookmarkOutline,
                            label = stringResource(
                                if (state.isInMyList) R.string.watch_action_in_list else R.string.watch_action_my_list,
                            ),
                            highlighted = state.isInMyList,
                            onClick = onToggleMyList,
                            tag = "watch_pill_my_list",
                        )
                    }
                    if (!state.isLive) {
                        item {
                            WatchActionPill(
                                icon = OmniIcons.Download,
                                label = stringResource(R.string.watch_action_download),
                                highlighted = state.isDownloadEnqueued,
                                onClick = onDownload,
                                tag = "watch_pill_download",
                            )
                        }
                    }
                    item {
                        WatchActionPill(
                            icon = OmniIcons.Subtitles,
                            label = stringResource(R.string.watch_action_audio_sub),
                            highlighted = state.selectedSubtitleLabel != null || state.secondarySubtitleLabel != null,
                            onClick = onOpenAudioSubtitles,
                            tag = "watch_pill_audio_subs",
                        )
                    }
                    item {
                        WatchActionPill(
                            icon = OmniIcons.Groups,
                            label = if (state.watchParty.isActive) {
                                "Party ${state.watchParty.roomCode}"
                            } else {
                                stringResource(R.string.watch_action_watch_party)
                            },
                            highlighted = state.watchParty.isActive,
                            onClick = onOpenWatchParty,
                            tag = "watch_pill_watch_party",
                        )
                    }
                    item {
                        WatchActionPill(
                            icon = Icons.Filled.MoreVert,
                            label = stringResource(R.string.watch_action_more),
                            highlighted = state.audioDsp.enabled || state.videoCalibration.isModified || state.abRepeat.isActive,
                            onClick = onOpenMoreOptions,
                            tag = "watch_pill_more",
                        )
                    }
                }
            }

            // Season & Episode Selector highlighting active episode
            if (state.isSeries && state.seasonEpisodes.isNotEmpty()) {
                item(key = "series_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Text(
                            text = stringResource(R.string.player_episodes_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.testTag("portrait_episodes_header"),
                        )
                        if (state.availableSeasons.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(state.availableSeasons, key = { it }) { season ->
                                    FilterChip(
                                        selected = season == state.seasonNumber,
                                        onClick = { onSelectSeason(season) },
                                        label = {
                                            Text(
                                                text = "Season $season",
                                                fontWeight = if (season == state.seasonNumber) FontWeight.SemiBold else FontWeight.Medium,
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                            labelColor = MaterialTheme.colorScheme.onSurface,
                                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                items(
                    items = state.seasonEpisodes,
                    key = { "s${it.seasonNumber}_e${it.episodeNumber}" },
                ) { ep ->
                    val isCurrent = ep.seasonNumber == state.seasonNumber && ep.episodeNumber == state.episodeNumber
                    PortraitEpisodeRow(
                        numberLabel = "E${ep.episodeNumber}",
                        title = ep.title,
                        overview = ep.overview,
                        thumbnailUrl = ep.stillUrl,
                        isCurrent = isCurrent,
                        onClick = { onSelectSeriesEpisode(ep) },
                    )
                }
            } else if (state.isAnime && state.animeEpisodes.isNotEmpty()) {
                item(key = "anime_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Text(
                            text = stringResource(R.string.player_episodes_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.testTag("portrait_episodes_header"),
                        )
                    }
                }
                items(
                    items = state.animeEpisodes,
                    key = { it.episodeId.ifBlank { "ep_${it.number}" } },
                ) { ep ->
                    val isCurrent = ep.number == state.episodeNumber
                    PortraitEpisodeRow(
                        numberLabel = "Ep ${ep.number}",
                        title = ep.title,
                        overview = "",
                        thumbnailUrl = null,
                        isCurrent = isCurrent,
                        onClick = { onSelectAnimeEpisode(ep) },
                    )
                }
            }

            // Up Next Recommendations List
            if (state.upNextItems.isNotEmpty()) {
                item(key = "up_next_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Text(
                            text = stringResource(R.string.watch_up_next_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
                items(
                    items = state.upNextItems,
                    key = { "${it.source.name}_${it.exactId}" },
                ) { nextItem ->
                    UpNextMediaRow(
                        item = nextItem,
                        onClick = { onSelectUpNextItem(nextItem) },
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun WatchActionPill(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    Surface(
        color = if (highlighted) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun PortraitEpisodeRow(
    numberLabel: String,
    title: String,
    overview: String,
    thumbnailUrl: String?,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (isCurrent) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = RoundedCornerShape(12.dp),
        border = if (isCurrent) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("portrait_episode_row_$numberLabel"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model = thumbnailUrl,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(104.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = if (isCurrent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = numberLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                    )
                    if (isCurrent) {
                        Text(
                            text = "• Playing",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                Text(
                    text = title.ifBlank { numberLabel },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (overview.isNotBlank()) {
                    Text(
                        text = overview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun UpNextMediaRow(
    item: MediaItem,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("portrait_up_next_${item.exactId}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AsyncImage(
                model = item.backdropUrl ?: item.posterUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(108.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    item.year,
                    item.rating?.takeIf { it > 0.0 }?.let { "★ ${String.format(Locale.US, "%.1f", it)}" },
                ).joinToString(" • ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.player_play),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
