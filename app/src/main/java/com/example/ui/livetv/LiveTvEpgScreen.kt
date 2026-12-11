package com.example.ui.livetv

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.ShimmerBox
import com.example.ui.player.CodecSessionPriority
import com.example.ui.player.OmniCodecResourceCoordinator
import com.example.ui.player.OmniPlaybackLoadProfile
import com.example.ui.player.buildOmniLoadControl
import com.example.ui.theme.CinemaAccentBlue
import com.example.ui.theme.CinemaCtaBg
import com.example.ui.theme.CinemaCtaText
import com.example.ui.theme.OmniIcons

@OptIn(UnstableApi::class)
@Composable
fun LiveTvEpgScreen(
    viewModel: LiveTvEpgViewModel,
    onOpenFullscreenChannel: (EpgChannelEntry, String?) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val sessionId = remember { "live_tv_epg_preview" }

    val exoPlayer = remember {
        runCatching {
            ExoPlayer.Builder(context)
                .setRenderersFactory(
                    OmniCodecResourceCoordinator.buildRenderersFactory(
                        context,
                        CodecSessionPriority.SHORTS_OR_LIVE_TV,
                    ),
                )
                .setLoadControl(buildOmniLoadControl(context, OmniPlaybackLoadProfile.LIVE_TV))
                .build()
        }.getOrNull()
    }

    DisposableEffect(sessionId, exoPlayer) {
        onDispose {
            OmniCodecResourceCoordinator.releaseSession(sessionId, exoPlayer)
        }
    }

    LaunchedEffect(state.activeStreamUrl, state.isMuted, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        player.volume = if (state.isMuted) 0f else 1f
        val streamUrl = state.activeStreamUrl
        if (!streamUrl.isNullOrBlank()) {
            OmniCodecResourceCoordinator.acquireSession(sessionId, CodecSessionPriority.SHORTS_OR_LIVE_TV)
            OmniCodecResourceCoordinator.registerPlayer(sessionId, CodecSessionPriority.SHORTS_OR_LIVE_TV, player)
            player.setMediaItem(Media3Item.fromUri(streamUrl))
            player.prepare()
            player.playWhenReady = true
        } else {
            player.stop()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("live_tv_epg_screen"),
    ) {
        // Docked 16:9 Live Preview Stage
        val active = state.activeEntry
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black),
        ) {
            if (exoPlayer != null && !state.activeStreamUrl.isNullOrBlank() && active?.isRadio != true) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            player = exoPlayer
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) view.player = exoPlayer
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // Radio / Loading / Offline stage art
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.surfaceContainerHigh,
                                    MaterialTheme.colorScheme.background,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.isResolvingPreview) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    } else if (active?.isRadio == true) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = OmniIcons.Radio,
                                contentDescription = null,
                                tint = CinemaAccentBlue,
                                modifier = Modifier.size(44.dp),
                            )
                            Text(
                                text = active.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = active.currentProgramTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.72f),
                            )
                        }
                    } else {
                        Text(
                            text = state.previewErrorMessage ?: stringResource(R.string.live_tv_select_channel),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                }
            }

            // Top-left LIVE indicator & channel badge
            if (active != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        color = Color(0xFFE11D48),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(Color.White),
                            )
                            Text(
                                text = if (active.isRadio) "ON AIR" else "LIVE",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }
                    Surface(
                        color = Color(0xB80F1014),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "CH ${active.channelNumber} • ${active.name}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            // Bottom preview bar: CH - / CH + zapping, Mute, Fullscreen
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xDE0F1014)),
                        ),
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = Color(0xA6181A20),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .height(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { viewModel.zapChannel(-1) }
                            .testTag("live_tv_ch_prev"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "CH -",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }
                    Surface(
                        color = Color(0xA6181A20),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .height(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { viewModel.zapChannel(1) }
                            .testTag("live_tv_ch_next"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "CH +",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = viewModel::toggleMute,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("live_tv_mute_toggle"),
                    ) {
                        Icon(
                            imageVector = if (state.isMuted) OmniIcons.VolumeOff else OmniIcons.VolumeUp,
                            contentDescription = if (state.isMuted) "Unmute" else "Mute",
                            tint = Color.White,
                        )
                    }
                    if (active != null) {
                        Surface(
                            color = CinemaCtaBg,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenFullscreenChannel(active, state.activeStreamUrl) }
                                .testTag("live_tv_open_fullscreen"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = CinemaCtaText,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Watch",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = CinemaCtaText,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Category pills including Live Radio & Lo-Fi
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("live_tv_category_pills"),
        ) {
            items(LiveCategoryTab.entries, key = { it.name }) { tab ->
                val selected = state.selectedCategory == tab
                Surface(
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable(role = Role.Tab) { viewModel.selectCategory(tab) }
                        .testTag("live_cat_${tab.name.lowercase()}"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 14.dp),
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }

        // EPG Channel Guide list
        val visible = state.visibleEntries
        when {
            state.isLoading && visible.isEmpty() -> {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(6, key = { "epg_skel_$it" }) {
                        ShimmerBox(modifier = Modifier.fillMaxWidth().height(76.dp), cornerRadius = 12.dp)
                    }
                }
            }

            visible.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.live_tv_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    IconButton(onClick = viewModel::loadGuide) {
                        Icon(imageVector = Icons.Filled.Refresh, contentDescription = "Refresh guide")
                    }
                }
            }

            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("live_tv_epg_list"),
                ) {
                    items(visible, key = { it.id }) { entry ->
                        val isSelected = entry.id == state.activeEntry?.id
                        EpgChannelRow(
                            entry = entry,
                            isSelected = isSelected,
                            onClick = { viewModel.selectChannel(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpgChannelRow(
    entry: EpgChannelEntry,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (isSelected) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("epg_row_${entry.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Channel badge / station logo
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                if (!entry.logoUrl.isNullOrBlank()) {
                    PixelSizedImage(
                        url = entry.logoUrl,
                        contentDescription = null,
                        width = 44.dp,
                        height = 44.dp,
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Icon(
                        imageVector = if (entry.isRadio) OmniIcons.Radio else OmniIcons.LiveTv,
                        contentDescription = null,
                        tint = if (isSelected) CinemaAccentBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "CH ${entry.channelNumber}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) CinemaAccentBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Text(
                    text = entry.currentProgramTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                LinearProgressIndicator(
                    progress = { entry.programProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = if (isSelected) CinemaAccentBlue else Color.White.copy(alpha = 0.45f),
                    trackColor = Color.White.copy(alpha = 0.10f),
                )
            }
        }
    }
}
