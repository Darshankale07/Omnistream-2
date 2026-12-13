package com.example.ui.details

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.download.DownloadStatus
import com.example.data.download.OfflineDownloadItem
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.PlaybackProgressCtaHelper
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvEpisodeProgress
import com.example.domain.model.TvSeasonSummary
import com.example.domain.model.TvUpcomingEpisode
import com.example.ui.theme.OmniIcons

private const val SERIES_EPISODES_PAGE_SIZE = 100

@Composable
internal fun UpcomingEpisodeBanner(
    upcoming: TvUpcomingEpisode,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = DetailsCardSurface,
        border = BorderStroke(1.dp, Color(0x33A78BFA)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .testTag("details_upcoming_episode_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = OmniIcons.Bell,
                contentDescription = null,
                tint = Color(0xFFC084FC),
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.details_next_episode_label),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                    ),
                    color = Color(0xFFC084FC),
                )
                Text(
                    text = "S${upcoming.seasonNumber} E${upcoming.episodeNumber} • ${upcoming.episodeTitle}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    upcoming.airDate?.takeIf { it.isNotBlank() },
                    upcoming.networkName?.takeIf { it.isNotBlank() },
                ).joinToString(" • ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = DetailsSecondaryText,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TvSeasonsAndEpisodesSection(
    seasons: List<TvSeasonSummary>,
    selectedSeasonNumber: Int,
    episodes: List<TvEpisode>,
    isLoadingSeason: Boolean,
    episodeProgress: Map<Pair<Int, Int>, TvEpisodeProgress>,
    episodeDownloads: Map<Pair<Int, Int>, OfflineDownloadItem>,
    preferredAudioLanguage: AudioLanguagePreference,
    fallbackBackdropUrl: String?,
    onSelectSeason: (Int) -> Unit,
    onOpenLanguageSheet: () -> Unit,
    onPlayEpisode: (TvEpisode) -> Unit,
    onDownloadEpisode: (TvEpisode) -> Unit,
) {
    val activeSeason = remember(seasons, selectedSeasonNumber) {
        seasons.firstOrNull { it.seasonNumber == selectedSeasonNumber } ?: seasons.firstOrNull()
    }
    val seasonLabel = activeSeason?.name?.takeIf { it.isNotBlank() } ?: "Season $selectedSeasonNumber"

    val seasonPills = remember(seasons, selectedSeasonNumber) {
        if (seasons.isNotEmpty()) {
            seasons.map { s ->
                SeasonPillItem(
                    id = "tv_season_${s.seasonNumber}",
                    label = "Season ${s.seasonNumber}",
                    selected = s.seasonNumber == selectedSeasonNumber,
                    testTag = "season_tab_${s.seasonNumber}",
                )
            }
        } else {
            listOf(
                SeasonPillItem(
                    id = "tv_season_1",
                    label = "Season 1",
                    selected = true,
                    testTag = "season_tab_1",
                ),
            )
        }
    }

    val episodePages = remember(episodes) {
        if (episodes.size > SERIES_EPISODES_PAGE_SIZE) {
            episodes.chunked(SERIES_EPISODES_PAGE_SIZE)
        } else {
            listOf(episodes)
        }
    }
    var selectedPageIndex by remember(selectedSeasonNumber, episodes.size) { mutableIntStateOf(0) }
    val safePageIndex = selectedPageIndex.coerceIn(0, (episodePages.size - 1).coerceAtLeast(0))
    val visibleEpisodes = episodePages.getOrNull(safePageIndex).orEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("details_tv_seasons_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Horizontal scrollable gradient Season selector pills
        GradientSeasonSelectorRow(
            seasons = seasonPills,
            onSelect = { pill ->
                val targetSeasonNum = pill.id.removePrefix("tv_season_").toIntOrNull()
                if (targetSeasonNum != null) {
                    onSelectSeason(targetSeasonNum)
                }
            },
            modifier = Modifier.testTag("details_season_selector"),
        )

        // Episodes header + compact audio preference toggle pill on the right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val epCount = episodes.size.takeIf { it > 0 } ?: activeSeason?.episodeCount?.takeIf { it > 0 }
                Text(
                    text = if (epCount != null) "Episodes $seasonLabel ($epCount)" else "Episodes $seasonLabel",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Compact audio / dub preference chip on right
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = 36.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(DetailsPillSurface)
                    .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(999.dp))
                    .clickable(role = Role.Button, onClick = onOpenLanguageSheet)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("details_episodes_audio_toggle"),
                contentAlignment = Alignment.Center,
            ) {
                val audioLabel = if (preferredAudioLanguage == AudioLanguagePreference.AUTO) {
                    "SUB / DUB"
                } else {
                    preferredAudioLanguage.label
                }
                Text(
                    text = audioLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color(0xFFD8B4FE),
                    maxLines = 1,
                )
            }
        }

        // Fast range selector for 100+ episode seasons
        if (episodePages.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(episodePages) { index, page ->
                    val firstNum = page.firstOrNull()?.episodeNumber ?: 1
                    val lastNum = page.lastOrNull()?.episodeNumber ?: firstNum
                    FilterChip(
                        selected = index == safePageIndex,
                        onClick = { selectedPageIndex = index },
                        label = { Text("$firstNum–$lastNum") },
                        modifier = Modifier.testTag("tv_episode_range_$index"),
                    )
                }
            }
        }

        if (isLoadingSeason) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = Color(0xFFC084FC),
                )
            }
        } else if (visibleEpisodes.isEmpty()) {
            Text(
                text = stringResource(R.string.details_no_episodes_season),
                style = MaterialTheme.typography.bodyMedium,
                color = DetailsSecondaryText,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                visibleEpisodes.forEach { episode ->
                    val key = episode.seasonNumber to episode.episodeNumber
                    val progress = episodeProgress[key]
                    val downloadItem = episodeDownloads[key]
                    val isWatched = progress?.watched == true
                    val hasPartialProgress = !isWatched &&
                        progress != null &&
                        progress.positionMs >= PlaybackProgressCtaHelper.MIN_RESUME_POSITION_MS
                    val progressFrac = if (hasPartialProgress && progress != null) {
                        if (progress.durationMs > 0L) {
                            PlaybackProgressCtaHelper.progressFraction(progress.positionMs, progress.durationMs)
                        } else {
                            0.18f
                        }
                    } else {
                        0f
                    }
                    val durationBadge = buildString {
                        episode.runtimeMinutes?.takeIf { it > 0 }?.let { mins ->
                            append("${mins}m • ")
                        }
                        append("1080p")
                    }
                    val audioSummary = if (preferredAudioLanguage != AudioLanguagePreference.AUTO) {
                        "${preferredAudioLanguage.label} • English"
                    } else {
                        "Hindi • English"
                    }
                    val bottomMeta = buildList {
                        add("1080p")
                        add(audioSummary)
                        if (hasPartialProgress && progress != null && progress.durationMs > 0L) {
                            val minsLeft = PlaybackProgressCtaHelper.remainingMinutes(
                                progress.positionMs,
                                progress.durationMs,
                            )
                            add("${minsLeft}m left")
                        } else if (!episode.airDate.isNullOrBlank()) {
                            add(episode.airDate)
                        }
                    }.joinToString(" • ")

                    RichEpisodeCard(
                        episodeNumber = episode.episodeNumber,
                        title = episode.title,
                        description = episode.overview.ifBlank {
                            "Stream Season ${episode.seasonNumber}, Episode ${episode.episodeNumber} in HD."
                        },
                        thumbnailUrl = episode.stillUrl ?: fallbackBackdropUrl,
                        durationBadge = durationBadge,
                        bottomMetaLine = bottomMeta,
                        isWatched = isWatched,
                        progressFraction = progressFrac,
                        isDownloading = downloadItem?.status == DownloadStatus.DOWNLOADING ||
                            downloadItem?.status == DownloadStatus.QUEUED,
                        isDownloaded = downloadItem?.status == DownloadStatus.COMPLETED,
                        cardTestTag = "tv_episode_s${episode.seasonNumber}_e${episode.episodeNumber}",
                        playTargetTestTag = "tv_episode_play_s${episode.seasonNumber}_e${episode.episodeNumber}",
                        downloadButtonTestTag = "tv_episode_download_s${episode.seasonNumber}_e${episode.episodeNumber}",
                        onPlayClick = { onPlayEpisode(episode) },
                        onDownloadClick = { onDownloadEpisode(episode) },
                    )
                }
            }
        }
    }
}
