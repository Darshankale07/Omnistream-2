package com.example.ui.clips

import android.content.Intent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.ui.theme.CinemaAccentBlue
import com.example.ui.theme.CinemaCtaBg
import com.example.ui.theme.CinemaCtaText
import com.example.ui.theme.OmniIcons
import com.example.ui.player.CodecSessionPriority
import com.example.ui.player.OmniCodecResourceCoordinator
import com.example.ui.player.OmniPlaybackLoadProfile
import com.example.ui.player.buildOmniLoadControl
import kotlinx.coroutines.delay

/**
 * Instagram Reels-style full-screen vertical video clips experience with:
 * - Edge-to-edge VerticalPager with 3-video pre-fetch (current + prev + next)
 * - Clean unboxed right action rail (Like/Boost, Reviews sheet, Open Full Title, Mute, More)
 * - Expandable 2-line caption & subtle 2dp bottom scrub progress bar
 * - Double-tap animated heart burst & hold-2x clean viewing mode
 */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipsScreen(
    viewModel: ClipsViewModel,
    onOpenFullTitle: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var reviewsSheetClip by remember { mutableStateOf<ShortClipItem?>(null) }
    var moreSheetClip by remember { mutableStateOf<ShortClipItem?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("clips_screen"),
    ) {
        when {
            state.isLoading && state.clips.isEmpty() -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    Text(
                        text = stringResource(R.string.clips_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.8f),
                    )
                }
            }

            state.clips.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = OmniIcons.Reels,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.size(48.dp),
                    )
                    Text(
                        text = stringResource(R.string.clips_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                    Button(
                        onClick = viewModel::loadClips,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CinemaCtaBg,
                            contentColor = CinemaCtaText,
                        ),
                        modifier = Modifier.testTag("clips_retry_button"),
                    ) {
                        Icon(imageVector = Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }

            else -> {
                val pagerState = rememberPagerState(pageCount = { state.clips.size })
                VerticalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1, // Pre-fetch current + previous + next (3-video window)
                    key = { index -> state.clips[index].id },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("clips_vertical_pager"),
                ) { page ->
                    val clip = state.clips[page]
                    val isActivePage = pagerState.currentPage == page
                    val isLiked = clip.id in state.likedClipIds
                    ClipPagerItem(
                        clip = clip,
                        isActivePage = isActivePage,
                        isMuted = state.isMuted,
                        isLiked = isLiked,
                        onToggleLike = { viewModel.toggleLike(clip) },
                        onDoubleTapLike = { viewModel.markLikedFromDoubleTap(clip) },
                        onToggleMute = viewModel::toggleMute,
                        onOpenReviews = { reviewsSheetClip = clip },
                        onOpenFullTitle = { onOpenFullTitle(clip.linkedAnimeTitle ?: clip.title) },
                        onOpenMore = { moreSheetClip = clip },
                    )
                }

                // Minimalist floating top header
                Text(
                    text = stringResource(R.string.nav_clips),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                )
            }
        }
    }

    // Reviews modal bottom sheet
    reviewsSheetClip?.let { clip ->
        var draft by remember(clip.id) { mutableStateOf("") }
        val reviews = viewModel.reviewsForClip(clip)
        ModalBottomSheet(
            onDismissRequest = { reviewsSheetClip = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "${clip.title} • Reviews",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(reviews, key = { it.id }) { rev ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = rev.author,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = Color(0xFFF5C518),
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "${rev.rating}/5",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Text(
                                    text = rev.comment,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("Share a quick thought...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            if (draft.isNotBlank()) {
                                viewModel.addReview(clip.id, draft)
                                draft = ""
                            }
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Send,
                            contentDescription = "Post review",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }

    // More options bottom sheet
    moreSheetClip?.let { clip ->
        ModalBottomSheet(
            onDismissRequest = { moreSheetClip = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = clip.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            moreSheetClip = null
                            onOpenFullTitle(clip.linkedAnimeTitle ?: clip.title)
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White)
                        Text("Find full title", style = MaterialTheme.typography.bodyLarge, color = Color.White)
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            moreSheetClip = null
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, "Watch ${clip.title} on OmniStream")
                            }
                            runCatching { context.startActivity(Intent.createChooser(share, "Share clip")) }
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(imageVector = Icons.Filled.Share, contentDescription = null, tint = Color.White)
                        Text("Share", style = MaterialTheme.typography.bodyLarge, color = Color.White)
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ClipPagerItem(
    clip: ShortClipItem,
    isActivePage: Boolean,
    isMuted: Boolean,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    onDoubleTapLike: () -> Unit,
    onToggleMute: () -> Unit,
    onOpenReviews: () -> Unit,
    onOpenFullTitle: () -> Unit,
    onOpenMore: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val sessionId = remember(clip.id) { "clip_${clip.id}" }

    var isPausedByTap by remember(clip.id) { mutableStateOf(false) }
    var isHolding2x by remember(clip.id) { mutableStateOf(false) }
    var showHeartBurst by remember(clip.id) { mutableStateOf(false) }
    var captionExpanded by remember(clip.id) { mutableStateOf(false) }
    var progress by remember(clip.id) { mutableFloatStateOf(0f) }

    val exoPlayer = remember(clip.id, clip.videoUrl) {
        runCatching {
            ExoPlayer.Builder(context)
                .setRenderersFactory(
                    OmniCodecResourceCoordinator.buildRenderersFactory(
                        context,
                        CodecSessionPriority.SHORTS_OR_LIVE_TV,
                    ),
                )
                .setLoadControl(buildOmniLoadControl(context, OmniPlaybackLoadProfile.PREVIEW))
                .build()
                .apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    setMediaItem(Media3Item.fromUri(clip.videoUrl))
                    prepare()
                }
        }.getOrNull()
    }

    DisposableEffect(sessionId, exoPlayer) {
        onDispose {
            OmniCodecResourceCoordinator.releaseSession(sessionId, exoPlayer)
        }
    }

    LaunchedEffect(isActivePage, isPausedByTap, isMuted, isHolding2x, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        player.volume = if (isMuted) 0f else 1f
        player.setPlaybackSpeed(if (isHolding2x) 2.0f else 1.0f)
        if (isActivePage && !isPausedByTap) {
            OmniCodecResourceCoordinator.acquireSession(sessionId, CodecSessionPriority.SHORTS_OR_LIVE_TV)
            OmniCodecResourceCoordinator.registerPlayer(sessionId, CodecSessionPriority.SHORTS_OR_LIVE_TV, player)
            player.playWhenReady = true
        } else {
            player.playWhenReady = false
        }
    }

    LaunchedEffect(isActivePage, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (isActivePage) {
            val dur = player.duration
            val pos = player.currentPosition
            if (dur > 0L) {
                progress = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            }
            delay(180L)
        }
    }

    LaunchedEffect(showHeartBurst) {
        if (showHeartBurst) {
            delay(650L)
            showHeartBurst = false
        }
    }

    val overlayAlpha by animateFloatAsState(
        targetValue = if (isHolding2x) 0f else 1f,
        animationSpec = tween(durationMillis = 180),
        label = "clip_chrome_alpha",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(clip.id) {
                detectTapGestures(
                    onTap = { isPausedByTap = !isPausedByTap },
                    onDoubleTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDoubleTapLike()
                        showHeartBurst = true
                    },
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        isHolding2x = true
                    },
                    onPress = {
                        tryAwaitRelease()
                        if (isHolding2x) {
                            isHolding2x = false
                        }
                    },
                )
            }
            .testTag("clip_item_${clip.id}"),
    ) {
        if (exoPlayer != null) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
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
        }

        // Bottom cinema readability gradient
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xD90F1014)),
                    ),
                ),
        )

        // Hold 2x clean viewing pill
        AnimatedVisibility(
            visible = isHolding2x,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 18.dp),
        ) {
            Surface(
                color = Color(0xB80F1014),
                shape = RoundedCornerShape(20.dp),
            ) {
                Text(
                    text = "2x Speed",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }

        // Pause indicator
        AnimatedVisibility(
            visible = isPausedByTap && !isHolding2x,
            enter = fadeIn() + scaleIn(initialScale = 0.85f),
            exit = fadeOut() + scaleOut(targetScale = 0.85f),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Surface(
                color = Color(0x990F1014),
                shape = CircleShape,
                modifier = Modifier.size(64.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Paused",
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }
        }

        // Double-tap animated heart burst
        AnimatedVisibility(
            visible = showHeartBurst,
            enter = scaleIn(initialScale = 0.4f) + fadeIn(),
            exit = scaleOut(targetScale = 1.35f) + fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Icon(
                imageVector = OmniIcons.Heart,
                contentDescription = null,
                tint = Color(0xFFFF3B5C),
                modifier = Modifier.size(96.dp),
            )
        }

        // Clean unboxed right action rail
        if (overlayAlpha > 0.05f) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 30.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                val displayLikes = clip.likeCount + if (isLiked) 1 else 0
                RailActionButton(
                    icon = if (isLiked) OmniIcons.Heart else OmniIcons.HeartOutline,
                    tint = if (isLiked) Color(0xFFFF3B5C) else Color.White,
                    label = formatCompactCount(displayLikes),
                    contentDescription = "Like clip",
                    testTag = "clip_like_${clip.id}",
                    onClick = onToggleLike,
                )
                RailActionButton(
                    icon = Icons.Filled.Star,
                    tint = Color.White,
                    label = "Reviews",
                    contentDescription = "Open reviews",
                    testTag = "clip_reviews_${clip.id}",
                    onClick = onOpenReviews,
                )
                RailActionButton(
                    icon = Icons.Filled.PlayArrow,
                    tint = Color.White,
                    label = "Watch",
                    contentDescription = "Open full title",
                    testTag = "clip_watch_full_${clip.id}",
                    onClick = onOpenFullTitle,
                )
                RailActionButton(
                    icon = if (isMuted) OmniIcons.VolumeOff else OmniIcons.VolumeUp,
                    tint = Color.White,
                    label = if (isMuted) "Muted" else "Sound",
                    contentDescription = if (isMuted) "Unmute" else "Mute",
                    testTag = "clip_mute_${clip.id}",
                    onClick = onToggleMute,
                )
                RailActionButton(
                    icon = Icons.Filled.MoreVert,
                    tint = Color.White,
                    label = "",
                    contentDescription = "More options",
                    testTag = "clip_more_${clip.id}",
                    onClick = onOpenMore,
                )
            }

            // Bottom-left title + expandable 2-line caption
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(0.76f)
                    .padding(start = 16.dp, bottom = 24.dp)
                    .clickable { captionExpanded = !captionExpanded },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = clip.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = clip.caption,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = if (captionExpanded) 6 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Subtle 2dp bottom scrub progress bar
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .align(Alignment.BottomCenter),
            color = CinemaAccentBlue,
            trackColor = Color.White.copy(alpha = 0.22f),
        )
    }
}

@Composable
private fun RailActionButton(
    icon: ImageVector,
    tint: Color,
    label: String,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp)
            .testTag(testTag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(30.dp),
        )
        if (label.isNotBlank()) {
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

private fun formatCompactCount(count: Int): String = when {
    count >= 1_000_000 -> String.format("%.1fM", count / 1_000_000f)
    count >= 1_000 -> String.format("%.1fK", count / 1_000f)
    else -> count.toString()
}
