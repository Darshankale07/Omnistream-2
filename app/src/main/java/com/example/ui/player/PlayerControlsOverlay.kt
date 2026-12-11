package com.example.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.anime.domain.model.AnimeEpisode
import com.example.core.DurationUtils
import com.example.domain.model.MediaItem
import com.example.domain.model.TvEpisode
import com.example.ui.theme.OmniIcons

@Composable
internal fun PlayerControlsOverlay(
    state: PlayerUiState,
    canUsePip: Boolean,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRewind: () -> Unit,
    onForward: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipIntro: () -> Unit,
    onNextEpisode: () -> Unit,
    onOpenSwitchServer: () -> Unit,
    onOpenEpisodesDrawer: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenAudioSubtitles: () -> Unit,
    onCycleAspectRatio: () -> Unit,
    onLockScreen: () -> Unit,
    onEnterPip: () -> Unit,
    onToggleFullscreen: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xCC000000),
                        Color(0x22000000),
                        Color(0x22000000),
                        Color(0xDD000000),
                    ),
                ),
            )
            .safeDrawingPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("player_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.details_back_cd),
                    tint = Color.White,
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = state.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (state.supportsServerSwitch) {
                Surface(
                    onClick = onOpenSwitchServer,
                    color = Color(0x99141A26),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .testTag("player_switch_server_button"),
                ) {
                    Text(
                        text = state.activeServerDisplayName ?: stringResource(R.string.player_switch_server),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            if (state.hasEpisodesDrawer) {
                TextButton(
                    onClick = onOpenEpisodesDrawer,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("player_episodes_drawer_button"),
                ) {
                    Text(
                        text = stringResource(R.string.player_episodes_drawer_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                }
            }
            if (state.isLive) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiary,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.padding(horizontal = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.player_live_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            IconButton(
                onClick = onLockScreen,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("player_lock_screen_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.player_lock_screen_cd),
                    tint = Color.White,
                )
            }
            if (canUsePip) {
                IconButton(
                    onClick = onEnterPip,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("player_pip_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.PictureInPicture,
                        contentDescription = stringResource(R.string.player_pip_cd),
                        tint = Color.White,
                    )
                }
            }
        }

        // Center playback buttons
        Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            if (!state.isLive) {
                IconButton(
                    onClick = onRewind,
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("player_rewind_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.Replay10,
                        contentDescription = stringResource(R.string.player_rewind_cd),
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = CircleShape,
                modifier = Modifier.size(64.dp),
            ) {
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("player_play_pause_button"),
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) OmniIcons.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (state.isPlaying) R.string.player_pause_cd else R.string.player_play_cd,
                        ),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }

            if (!state.isLive) {
                IconButton(
                    onClick = onForward,
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("player_forward_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.Forward10,
                        contentDescription = stringResource(R.string.player_forward_cd),
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
        }

        // Bottom Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!state.isLive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onSkipIntro,
                        modifier = Modifier
                            .height(40.dp)
                            .testTag("player_skip_intro_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.player_skip_intro),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                    if (state.hasNextEpisode) {
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onNextEpisode,
                            modifier = Modifier
                                .height(40.dp)
                                .testTag("player_next_episode_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.player_next_episode),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            if (!state.isLive && state.durationMs > 0L) {
                OttScrubBar(
                    positionMs = state.currentPositionMs,
                    bufferedPositionMs = state.bufferedPositionMs,
                    durationMs = state.durationMs,
                    onSeekTo = onSeekTo,
                    skipSegments = state.skipSegments,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (!state.isLive) {
                    Text(
                        text = "${DurationUtils.formatDurationMs(state.currentPositionMs)} / ${
                            DurationUtils.formatDurationMs(state.durationMs)
                        }",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                } else {
                    Text(
                        text = "Live Stream",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!state.isLive) {
                        TextButton(
                            onClick = onOpenQuality,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("player_quality_button"),
                        ) {
                            Text(
                                text = state.selectedQualityLabel,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        TextButton(
                            onClick = onOpenSpeed,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("player_speed_button"),
                        ) {
                            Text(
                                text = "${state.playbackSpeed}x",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }

                    TextButton(
                        onClick = onCycleAspectRatio,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("player_aspect_ratio_button"),
                    ) {
                        Text(
                            text = state.aspectRatioMode.label,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }

                    IconButton(
                        onClick = onOpenAudioSubtitles,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("player_subtitles_button"),
                    ) {
                        Icon(
                            imageVector = OmniIcons.Subtitles,
                            contentDescription = stringResource(R.string.player_audio_subtitles_title),
                            tint = if (state.selectedSubtitleLabel != null || state.activeAudioVariantId != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color.White
                            },
                        )
                    }

                    IconButton(
                        onClick = onToggleFullscreen,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("player_fullscreen_button"),
                    ) {
                        Icon(
                            imageVector = OmniIcons.Fullscreen,
                            contentDescription = stringResource(R.string.player_fullscreen_cd),
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactPortraitPlayerHud(
    state: PlayerUiState,
    onMinimize: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRewind: () -> Unit,
    onForward: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onOpenQuality: () -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenMoreOptions: () -> Unit,
    onEnterFullscreen: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xAA000000), Color.Transparent, Color(0xCC000000)),
                ),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onMinimize,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("portrait_player_minimize_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.watch_minimize_cd),
                    tint = Color.White,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!state.isLive) {
                    TextButton(
                        onClick = onOpenQuality,
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("portrait_player_quality_button"),
                    ) {
                        Text(
                            text = state.selectedQualityLabel,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    IconButton(
                        onClick = onOpenSpeed,
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("portrait_player_speed_button"),
                    ) {
                        Icon(OmniIcons.Speed, contentDescription = stringResource(R.string.player_speed_title), tint = Color.White)
                    }
                }
                IconButton(
                    onClick = onOpenMoreOptions,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("portrait_player_settings_button"),
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.player_more_options_title), tint = Color.White)
                }
            }
        }

        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!state.isLive) {
                IconButton(
                    onClick = onRewind,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("portrait_player_rewind_button"),
                ) {
                    Icon(OmniIcons.Replay10, contentDescription = "-10s", tint = Color.White, modifier = Modifier.size(30.dp))
                }
            }
            IconButton(
                onClick = onTogglePlayPause,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000))
                    .testTag("portrait_player_play_pause_button"),
            ) {
                Icon(
                    imageVector = if (state.isPlaying) OmniIcons.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (state.isPlaying) R.string.player_pause else R.string.player_play),
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }
            if (!state.isLive) {
                IconButton(
                    onClick = onForward,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("portrait_player_forward_button"),
                ) {
                    Icon(OmniIcons.Forward10, contentDescription = "+10s", tint = Color.White, modifier = Modifier.size(30.dp))
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!state.isLive && state.durationMs > 0L) {
                OttScrubBar(
                    positionMs = state.currentPositionMs,
                    bufferedPositionMs = state.bufferedPositionMs,
                    durationMs = state.durationMs,
                    onSeekTo = onSeekTo,
                    skipSegments = state.skipSegments,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            IconButton(
                onClick = onEnterFullscreen,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("portrait_player_fullscreen_button"),
            ) {
                Icon(
                    imageVector = OmniIcons.Fullscreen,
                    contentDescription = stringResource(R.string.watch_fullscreen_cd),
                    tint = Color.White,
                )
            }
        }
    }
}

@Composable
internal fun DualSubtitleOverlay(
    primaryText: String?,
    secondaryText: String?,
    style: SubtitleStylePreferences,
    modifier: Modifier = Modifier,
) {
    val bgColor = Color(style.backgroundOpacity.argbBackgroundColor)
    val textColor = Color(style.color.argbColor)
    val fontSizeSp = style.size.textSizeSp.sp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!secondaryText.isNullOrBlank()) {
            Surface(
                color = if (style.backgroundOpacity == SubtitleBgOpacityOption.TRANSPARENT) {
                    Color.Black.copy(alpha = 0.45f)
                } else {
                    bgColor
                },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = secondaryText,
                    color = Color(0xFF9BE7FF),
                    fontSize = (fontSizeSp.value * 0.85f).sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
        if (!primaryText.isNullOrBlank()) {
            Surface(
                color = bgColor,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = primaryText,
                    color = textColor,
                    fontSize = fontSizeSp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun FullscreenRightSideDrawer(
    state: PlayerUiState,
    onSelectSeason: (Int) -> Unit,
    onSelectSeriesEpisode: (TvEpisode) -> Unit,
    onSelectAnimeEpisode: (AnimeEpisode) -> Unit,
    onSelectUpNextItem: (MediaItem) -> Unit,
    onSwitchServer: (String?, String) -> Unit,
    onClose: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(0) }

    Surface(
        color = Color(0xEB0C1018),
        shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = Modifier
            .width(320.dp)
            .fillMaxHeight()
            .testTag("fullscreen_right_drawer"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = activeTab == 0, onClick = { activeTab = 0 }, label = { Text("Episodes") })
                    FilterChip(selected = activeTab == 1, onClick = { activeTab = 1 }, label = { Text("Up Next") })
                    FilterChip(selected = activeTab == 2, onClick = { activeTab = 2 }, label = { Text("Source") })
                }
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White)
                }
            }

            if (activeTab == 0 && state.isSeries && state.availableSeasons.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.availableSeasons.take(5).forEach { seasonNum ->
                        FilterChip(
                            selected = seasonNum == state.seasonNumber,
                            onClick = { onSelectSeason(seasonNum) },
                            label = { Text("S$seasonNum") },
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (activeTab) {
                    0 -> {
                        if (state.isSeries) {
                            items(state.seasonEpisodes, key = { "fs_s${it.seasonNumber}_e${it.episodeNumber}" }) { ep ->
                                val current = ep.seasonNumber == state.seasonNumber && ep.episodeNumber == state.episodeNumber
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.06f))
                                        .clickable { onSelectSeriesEpisode(ep) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("E${ep.episodeNumber}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    Text(ep.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        } else if (state.isAnime) {
                            items(state.animeEpisodes, key = { "fs_ep_${it.number}" }) { ep ->
                                val current = ep.number == state.episodeNumber
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.06f))
                                        .clickable { onSelectAnimeEpisode(ep) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("Ep ${ep.number}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    Text(ep.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }

                    1 -> {
                        items(state.upNextItems, key = { "fs_up_${it.exactId}" }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .clickable { onSelectUpNextItem(item) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(item.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }

                    2 -> {
                        items(state.serverStatuses, key = { "fs_srv_${it.id}" }) { srv ->
                            val isActive = srv.id == state.providerId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.06f))
                                    .clickable { onSwitchServer(srv.id, srv.displayName) }
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(srv.displayName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (isActive) {
                                    Icon(Icons.Filled.Check, contentDescription = "Active", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
