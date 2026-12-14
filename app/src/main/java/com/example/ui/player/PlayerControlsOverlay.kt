package com.example.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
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
import com.example.data.remote.subtitles.SkipSegment
import com.example.data.remote.subtitles.SkipSegmentType
import com.example.domain.model.MediaItem
import com.example.domain.model.TvEpisode
import com.example.ui.theme.OmniIcons

/**
 * Formats a clean JioHotstar-style top bar title & episode indicator (`Show Name • S1 E12`).
 */
internal fun formatPlayerHeaderTitle(state: PlayerUiState): String {
    val cleanBase = state.baseTitle.ifBlank { state.title }.trim()
    val season = state.seasonNumber
    val episode = state.episodeNumber
    return when {
        state.isSeries && season != null && episode != null -> "$cleanBase • S$season E$episode"
        state.isAnime && episode != null -> {
            val s = season ?: 1
            "$cleanBase • S$s E$episode"
        }
        cleanBase.isNotBlank() -> cleanBase
        else -> state.title
    }
}

internal const val FALLBACK_SKIP_INTRO_WINDOW_MS: Long = 180_000L // First 3 minutes

/**
 * Timestamp-gated JioHotstar floating pill action shown in the bottom-right corner while playback
 * is inside a detected Intro, Recap, Outro, or fallback 3-minute intro window.
 */
internal sealed interface FloatingSkipPillAction {
    data class SkipRecap(val segment: SkipSegment) : FloatingSkipPillAction
    data class SkipIntro(val segment: SkipSegment) : FloatingSkipPillAction
    data object SkipIntroFallback : FloatingSkipPillAction
    data class SkipCredits(val segment: SkipSegment) : FloatingSkipPillAction
    data class NextEpisode(val outroSegment: SkipSegment? = null) : FloatingSkipPillAction
}

internal fun resolveActiveFloatingSkipPill(state: PlayerUiState): FloatingSkipPillAction? {
    if (state.isLive || state.durationMs <= 0L) return null
    val pos = state.currentPositionMs

    // 1. Exact Recap segment takes top priority while inside it
    state.skipSegments.firstOrNull { seg ->
        seg.type == SkipSegmentType.RECAP && pos in seg.startMs until seg.endMs
    }?.let { return FloatingSkipPillAction.SkipRecap(it) }

    // 2. Exact Intro segment
    state.skipSegments.firstOrNull { seg ->
        seg.type == SkipSegmentType.INTRO && pos in seg.startMs until seg.endMs
    }?.let { return FloatingSkipPillAction.SkipIntro(it) }

    // 3. Exact Outro segment: Next Episode when episodic has next ep, otherwise Skip Credits
    state.skipSegments.firstOrNull { seg ->
        seg.type == SkipSegmentType.OUTRO && pos in seg.startMs..seg.endMs
    }?.let { outro ->
        return if (state.hasNextEpisode) {
            FloatingSkipPillAction.NextEpisode(outroSegment = outro)
        } else {
            FloatingSkipPillAction.SkipCredits(segment = outro)
        }
    }

    // 4. Final 90 seconds fallback for Next Episode when no Outro timestamp was provided
    if (state.hasNextEpisode) {
        val remainingMs = (state.durationMs - pos).coerceAtLeast(0L)
        if (remainingMs in 0L..90_000L) {
            return FloatingSkipPillAction.NextEpisode(outroSegment = null)
        }
    }

    // 5. Graceful +85s manual Skip Intro fallback during the first 3 minutes when neither API returned Intro/Recap
    val hasRealIntroOrRecap = state.skipSegments.any {
        it.type == SkipSegmentType.INTRO || it.type == SkipSegmentType.RECAP
    }
    val isEpisodic = state.isSeries || state.isAnime || state.episodeNumber != null
    if (!hasRealIntroOrRecap &&
        state.skipIntroButtonEnabled &&
        isEpisodic &&
        pos in 0L..FALLBACK_SKIP_INTRO_WINDOW_MS
    ) {
        return FloatingSkipPillAction.SkipIntroFallback
    }
    return null
}

/**
 * Smart visibility rule for the floating `Skip Intro` / `Skip Recap` pill:
 * Shown ONLY while playback is inside an active INTRO/RECAP segment, or (for episodic titles
 * without external skip timestamps) during the first 3 minutes (0s..180s).
 */
internal fun shouldShowSkipIntroPill(state: PlayerUiState): Boolean {
    return when (resolveActiveFloatingSkipPill(state)) {
        is FloatingSkipPillAction.SkipIntro,
        is FloatingSkipPillAction.SkipRecap,
        FloatingSkipPillAction.SkipIntroFallback,
        -> true
        else -> false
    }
}

/**
 * Smart visibility rule for the floating `Next Episode` pill:
 * Shown ONLY when a next episode exists and playback has entered an OUTRO segment
 * or reached the final 90 seconds of the current episode.
 */
internal fun shouldShowNextEpisodePill(state: PlayerUiState): Boolean {
    return resolveActiveFloatingSkipPill(state) is FloatingSkipPillAction.NextEpisode
}

@Composable
internal fun FloatingSmartSkipPill(
    action: FloatingSkipPillAction,
    onSkipSegment: (SkipSegment) -> Unit,
    onSkipIntroFallback: () -> Unit,
    onNextEpisode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPrimaryAccent = action is FloatingSkipPillAction.NextEpisode
    val (label, testTagName, onClick) = when (action) {
        is FloatingSkipPillAction.SkipRecap -> Triple(
            stringResource(R.string.player_skip_recap),
            "player_skip_recap_button",
            { onSkipSegment(action.segment) },
        )
        is FloatingSkipPillAction.SkipIntro -> Triple(
            stringResource(R.string.player_skip_intro_exact),
            "player_skip_intro_button",
            { onSkipSegment(action.segment) },
        )
        FloatingSkipPillAction.SkipIntroFallback -> Triple(
            stringResource(R.string.player_skip_intro),
            "player_skip_intro_button",
            onSkipIntroFallback,
        )
        is FloatingSkipPillAction.SkipCredits -> Triple(
            stringResource(R.string.player_skip_credits),
            "player_skip_credits_button",
            { onSkipSegment(action.segment) },
        )
        is FloatingSkipPillAction.NextEpisode -> Triple(
            if (action.outroSegment != null) {
                "${stringResource(R.string.player_skip_credits)} • ${stringResource(R.string.player_next_episode)}"
            } else {
                stringResource(R.string.player_next_episode)
            },
            "player_next_episode_button",
            onNextEpisode,
        )
    }

    Surface(
        onClick = onClick,
        color = if (isPrimaryAccent) Color(0xFF6C5CE7) else Color(0xD90E0E1A),
        shape = RoundedCornerShape(999.dp),
        border = if (isPrimaryAccent) {
            BorderStroke(1.dp, Color(0xFF8B5CF6))
        } else {
            BorderStroke(1.dp, Color.White.copy(alpha = 0.35f))
        },
        modifier = modifier
            .height(44.dp)
            .testTag(testTagName),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isPrimaryAccent) FontWeight.Bold else FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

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
    onOpenCast: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onSkipSegment: (SkipSegment) -> Unit = { onSkipIntro() },
) {
    val headerTitle = remember(state.baseTitle, state.title, state.isSeries, state.isAnime, state.seasonNumber, state.episodeNumber) {
        formatPlayerHeaderTitle(state)
    }
    val activeSkipPill = resolveActiveFloatingSkipPill(state)
    val remainingMs = if (state.durationMs > 0L) (state.durationMs - state.currentPositionMs).coerceAtLeast(0L) else 0L

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xD607070F),
                        Color(0x2807070F),
                        Color(0x2807070F),
                        Color(0xE607070F),
                    ),
                ),
            )
            .safeDrawingPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        // Top Bar: Back (left), clean Title & Episode indicator, Cast + Settings (top right)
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
                text = headerTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("player_header_title"),
            )
            if (state.isLive) {
                Surface(
                    color = Color(0xFFE11D48),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.padding(horizontal = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.player_live_badge),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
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
            IconButton(
                onClick = onOpenCast,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("player_cast_button"),
            ) {
                Icon(
                    imageVector = OmniIcons.Cast,
                    contentDescription = stringResource(R.string.player_cast_title),
                    tint = if (state.lanCastUrl != null) Color(0xFF8B5CF6) else Color.White,
                )
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("fullscreen_more_options_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.player_more_options_title),
                    tint = Color.White,
                )
            }
        }

        // Center Controls: -10s Rewind | Crisp Play/Pause | +10s Forward
        Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            if (!state.isLive) {
                IconButton(
                    onClick = onRewind,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(Color(0x4D000000))
                        .testTag("player_rewind_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.Replay10,
                        contentDescription = stringResource(R.string.player_rewind_cd),
                        tint = Color.White,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }

            Surface(
                color = Color(0xCC0E0E1A),
                shape = CircleShape,
                border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.25f)),
                modifier = Modifier.size(68.dp),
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
                        tint = Color.White,
                        modifier = Modifier.size(38.dp),
                    )
                }
            }

            if (!state.isLive) {
                IconButton(
                    onClick = onForward,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(Color(0x4D000000))
                        .testTag("player_forward_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.Forward10,
                        contentDescription = stringResource(R.string.player_forward_cd),
                        tint = Color.White,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
        }

        // Bottom Bar: Smart Action Pills + Seekbar + Time + Single Clean Row of Quick-Access Buttons
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (activeSkipPill != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FloatingSmartSkipPill(
                        action = activeSkipPill,
                        onSkipSegment = onSkipSegment,
                        onSkipIntroFallback = onSkipIntro,
                        onNextEpisode = onNextEpisode,
                    )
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = DurationUtils.formatDurationMs(state.currentPositionMs),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier.testTag("player_time_current"),
                    )
                    Text(
                        text = "-${DurationUtils.formatDurationMs(remainingMs)} / ${DurationUtils.formatDurationMs(state.durationMs)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.testTag("player_time_remaining"),
                    )
                }
            } else if (state.isLive) {
                Text(
                    text = "Live Stream",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFF8B5CF6),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            // Single clean row of quick-access buttons:
            // Quality | Audio & Subtitles | Episodes | Speed | Lock Screen | Fit / Fullscreen
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 2.dp)
                    .testTag("player_bottom_quick_actions_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!state.isLive) {
                        QuickPlayerActionChip(
                            icon = OmniIcons.HighQuality,
                            label = state.selectedQualityLabel,
                            onClick = onOpenQuality,
                            tag = "player_quality_button",
                        )
                    }
                    QuickPlayerActionChip(
                        icon = OmniIcons.Subtitles,
                        label = "Audio & Subtitles",
                        highlighted = state.selectedSubtitleLabel != null || state.activeAudioVariantId != null,
                        onClick = onOpenAudioSubtitles,
                        tag = "player_subtitles_button",
                    )
                    if (state.hasEpisodesDrawer) {
                        QuickPlayerActionChip(
                            icon = Icons.Filled.PlayArrow,
                            label = stringResource(R.string.player_episodes_drawer_title),
                            onClick = onOpenEpisodesDrawer,
                            tag = "player_episodes_drawer_button",
                        )
                    }
                    if (!state.isLive) {
                        QuickPlayerActionChip(
                            icon = OmniIcons.Speed,
                            label = PlayerSettingsCatalog.formatSpeedLabel(state.playbackSpeed),
                            highlighted = state.playbackSpeed != 1.0f,
                            onClick = onOpenSpeed,
                            tag = "player_speed_button",
                        )
                    }
                    QuickPlayerActionChip(
                        icon = Icons.Filled.Lock,
                        label = "Lock",
                        onClick = onLockScreen,
                        tag = "player_lock_screen_button",
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuickPlayerActionChip(
                        icon = OmniIcons.Fullscreen,
                        label = when (state.aspectRatioMode) {
                            OttAspectRatioMode.FIT -> "Fit"
                            OttAspectRatioMode.FILL -> "Zoom"
                            else -> "Fill"
                        },
                        onClick = onCycleAspectRatio,
                        tag = "player_fit_button",
                    )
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
private fun QuickPlayerActionChip(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
    tag: String,
) {
    Surface(
        onClick = onClick,
        color = if (highlighted) Color(0x3D6C5CE7) else Color.Transparent,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .height(44.dp)
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlighted) Color(0xFFA78BFA) else Color.White,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
            )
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
    onOpenCast: () -> Unit = {},
    onOpenMoreOptions: () -> Unit,
    onEnterFullscreen: () -> Unit,
) {
    val headerTitle = remember(state.baseTitle, state.title, state.isSeries, state.isAnime, state.seasonNumber, state.episodeNumber) {
        formatPlayerHeaderTitle(state)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xCC07070F), Color.Transparent, Color(0xDD07070F)),
                ),
            ),
    ) {
        // Top bar: Minimize, clean title/ep, Cast + Settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 4.dp, vertical = 2.dp),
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
            Text(
                text = headerTitle,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onOpenCast,
                modifier = Modifier
                    .size(44.dp)
                    .testTag("portrait_player_cast_button"),
            ) {
                Icon(
                    imageVector = OmniIcons.Cast,
                    contentDescription = stringResource(R.string.player_cast_title),
                    tint = if (state.lanCastUrl != null) Color(0xFF8B5CF6) else Color.White,
                )
            }
            IconButton(
                onClick = onOpenMoreOptions,
                modifier = Modifier
                    .size(44.dp)
                    .testTag("portrait_player_settings_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.player_more_options_title),
                    tint = Color.White,
                )
            }
        }

        // Center Controls: -10s | Play/Pause | +10s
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
                    .background(Color(0xA60E0E1A))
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

        // Bottom Bar: Seekbar + Time + Fullscreen toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!state.isLive && state.durationMs > 0L) {
                Text(
                    text = DurationUtils.formatDurationMs(state.currentPositionMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
                OttScrubBar(
                    positionMs = state.currentPositionMs,
                    bufferedPositionMs = state.bufferedPositionMs,
                    durationMs = state.durationMs,
                    onSeekTo = onSeekTo,
                    skipSegments = state.skipSegments,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = DurationUtils.formatDurationMs(state.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.8f),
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
        color = Color(0xEB0E0E1A),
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
                }
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White)
                }
            }

            if (activeTab == 0 && state.isSeries && state.availableSeasons.size > 1) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.availableSeasons.forEach { seasonNum ->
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
                contentPadding = PaddingValues(bottom = 12.dp),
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
                                        .background(if (current) Color(0x406C5CE7) else Color.White.copy(alpha = 0.06f))
                                        .clickable { onSelectSeriesEpisode(ep) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("E${ep.episodeNumber}", color = Color(0xFF8B5CF6), fontWeight = FontWeight.Bold)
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
                                        .background(if (current) Color(0x406C5CE7) else Color.White.copy(alpha = 0.06f))
                                        .clickable { onSelectAnimeEpisode(ep) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("Ep ${ep.number}", color = Color(0xFF8B5CF6), fontWeight = FontWeight.Bold)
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
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color(0xFF8B5CF6))
                            }
                        }
                    }
                }
            }
        }
    }
}
