package com.example.ui.home

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.core.UrlSecurity
import com.example.domain.model.MediaItem
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.ShimmerBox
import com.example.ui.player.CodecSessionPriority
import com.example.ui.player.OmniCodecResourceCoordinator
import com.example.ui.player.OmniPlaybackLoadProfile
import com.example.ui.player.buildOmniLoadControl
import com.example.ui.theme.CinemaCtaBg
import com.example.ui.theme.CinemaCtaText
import com.example.ui.theme.rememberAmbientWashColor
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Mainstream cinema Hero Billboard carousel with:
 * - Subtle 14% Palette ambient backdrop wash (cached via 64-entry LRU)
 * - Optional 3-second muted inline preview crossfade coordinated through OmniCodecResourceCoordinator
 * - Deduplicated year/type/rating metadata line
 * - Solid white primary "Watch Now" CTA with bold dark text + matte "+ My List" pill
 */
@Composable
fun HomeHeroBannerCarousel(
    items: List<MediaItem>,
    savedMediaKeys: Set<String>,
    isLoading: Boolean,
    onWatchNow: (MediaItem) -> Unit,
    onToggleMyList: (MediaItem) -> Unit,
    onOpenDetails: (MediaItem) -> Unit,
    previewUrlProvider: (MediaItem) -> String? = { null },
    modifier: Modifier = Modifier,
) {
    if (isLoading && items.isEmpty()) {
        ShimmerBox(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(272.dp),
            cornerRadius = 18.dp,
        )
        return
    }
    if (items.isEmpty()) return

    val pagerState = rememberPagerState(pageCount = { items.size })
    val activeItem = items.getOrNull(pagerState.currentPage) ?: items.first()
    val ambientWash = rememberAmbientWashColor(
        imageUrl = activeItem.backdropUrl ?: activeItem.posterUrl,
        fallback = MaterialTheme.colorScheme.secondary,
    )

    // Auto-advance every 6.5s when user is not scrolling
    LaunchedEffect(items.size, pagerState.isScrollInProgress, pagerState.currentPage) {
        if (items.size <= 1 || pagerState.isScrollInProgress) return@LaunchedEffect
        delay(6_500L)
        val nextPage = (pagerState.currentPage + 1) % items.size
        pagerState.animateScrollToPage(nextPage)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ambientWash,
                        ambientWash.copy(alpha = ambientWash.alpha * 0.45f),
                        Color.Transparent,
                    ),
                ),
            )
            .testTag("home_hero_carousel"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HorizontalPager(
                state = pagerState,
                contentPadding = PaddingValues(horizontal = 16.dp),
                pageSpacing = 12.dp,
                modifier = Modifier.fillMaxWidth(),
            ) { page ->
                val item = items[page]
                val isCurrent = pagerState.currentPage == page && !pagerState.isScrollInProgress
                val isSaved = item.mediaKey in savedMediaKeys
                val previewUrl = remember(item.mediaKey) {
                    previewUrlProvider(item)?.let { UrlSecurity.sanitizeHttpsUrlOrNull(it) }
                }
                HeroBannerSlide(
                    item = item,
                    isCurrentPage = isCurrent,
                    previewStreamUrl = previewUrl,
                    isSaved = isSaved,
                    onWatchNow = { onWatchNow(item) },
                    onToggleMyList = { onToggleMyList(item) },
                    onOpenDetails = { onOpenDetails(item) },
                )
            }

            if (items.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(items.size) { idx ->
                        val selected = pagerState.currentPage == idx
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 3.dp)
                                .height(4.dp)
                                .width(if (selected) 22.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) {
                                        Color.White
                                    } else {
                                        Color.White.copy(alpha = 0.28f)
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun HeroBannerSlide(
    item: MediaItem,
    isCurrentPage: Boolean,
    previewStreamUrl: String?,
    isSaved: Boolean,
    onWatchNow: () -> Unit,
    onToggleMyList: () -> Unit,
    onOpenDetails: () -> Unit,
) {
    val context = LocalContext.current
    val previewSessionId = remember(item.mediaKey) { "hero_preview_${item.mediaKey}" }
    var previewPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var previewReady by remember { mutableStateOf(false) }

    // 3-second muted preview crossfade when a valid HTTPS preview stream exists
    LaunchedEffect(isCurrentPage, previewStreamUrl) {
        previewReady = false
        if (!isCurrentPage || previewStreamUrl.isNullOrBlank()) {
            previewPlayer?.let { p ->
                OmniCodecResourceCoordinator.releaseSession(previewSessionId, p)
            }
            previewPlayer = null
            return@LaunchedEffect
        }
        delay(3_000L)
        OmniCodecResourceCoordinator.acquireSession(previewSessionId, CodecSessionPriority.INLINE_PREVIEW)
        val player = runCatching {
            ExoPlayer.Builder(context)
                .setRenderersFactory(
                    OmniCodecResourceCoordinator.buildRenderersFactory(
                        context,
                        CodecSessionPriority.INLINE_PREVIEW,
                    ),
                )
                .setLoadControl(buildOmniLoadControl(context, OmniPlaybackLoadProfile.PREVIEW))
                .build()
                .apply {
                    volume = 0f
                    repeatMode = Player.REPEAT_MODE_ONE
                    addListener(
                        object : Player.Listener {
                            override fun onRenderedFirstFrame() {
                                previewReady = true
                            }
                        },
                    )
                    setMediaItem(Media3Item.fromUri(previewStreamUrl))
                    prepare()
                    playWhenReady = true
                }
        }.getOrNull()
        if (player != null) {
            OmniCodecResourceCoordinator.registerPlayer(
                previewSessionId,
                CodecSessionPriority.INLINE_PREVIEW,
                player,
            )
            previewPlayer = player
        } else {
            OmniCodecResourceCoordinator.releaseSession(previewSessionId, null)
        }
    }

    DisposableEffect(previewSessionId) {
        onDispose {
            previewPlayer?.let { p ->
                OmniCodecResourceCoordinator.releaseSession(previewSessionId, p)
            }
            previewPlayer = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(272.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onOpenDetails)
            .testTag("home_hero_slide_${item.exactId}"),
    ) {
        PixelSizedImage(
            url = item.backdropUrl ?: item.posterUrl,
            contentDescription = "${item.title} featured banner",
            width = 420.dp,
            height = 272.dp,
            modifier = Modifier.fillMaxSize(),
        )

        // Muted 3s preview crossfade layer
        AnimatedVisibility(
            visible = previewReady && previewPlayer != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            val activePlayer = previewPlayer
            if (activePlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            player = activePlayer
                        }
                    },
                    update = { view ->
                        if (view.player !== activePlayer) view.player = activePlayer
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Smooth cinema bottom vignette
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color(0x1A0F1014),
                            0.42f to Color(0x660F1014),
                            0.78f to Color(0xD90F1014),
                            1.0f to Color(0xF50F1014),
                        ),
                    ),
                ),
        )

        // Subtle top-right rating pill only (zero clutter)
        item.rating?.takeIf { it > 0.0 }?.let { score ->
            Surface(
                color = Color(0xB80F1014),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(14.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Star,
                        contentDescription = null,
                        tint = Color(0xFFF5C518),
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = String.format(Locale.US, "%.1f", score),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }
        }

        // Bottom title + deduplicated metadata + solid white Watch Now CTA + matte My List
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val metaText = formatHeroBannerMetadata(item)
            if (metaText.isNotBlank()) {
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.80f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("home_hero_meta_${item.exactId}"),
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onWatchNow,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CinemaCtaBg,
                        contentColor = CinemaCtaText,
                    ),
                    modifier = Modifier
                        .weight(1.25f)
                        .height(48.dp)
                        .testTag("home_hero_watch_${item.exactId}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.details_watch_now),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }

                OutlinedButton(
                    onClick = onToggleMyList,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color(0x52181A20),
                        contentColor = Color.White,
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (isSaved) Color.White else Color.White.copy(alpha = 0.24f),
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("home_hero_mylist_${item.exactId}"),
                ) {
                    Icon(
                        imageVector = if (isSaved) Icons.Filled.Check else Icons.Filled.Add,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isSaved) {
                            stringResource(R.string.home_hero_in_list)
                        } else {
                            stringResource(R.string.home_hero_my_list)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Formats Featured Hero Banner metadata cleanly (e.g. "2026 • Movie • ★ 8.7") without ever
 * repeating the release year even when `item.subtitle` already contains the year.
 */
internal fun formatHeroBannerMetadata(item: MediaItem): String {
    val cleanYear = item.year?.trim()?.take(4)?.takeIf { it.isNotBlank() }
    val yearRegex = Regex("""^\d{4}$""")
    val seenLower = linkedSetOf<String>()
    val parts = mutableListOf<String>()

    if (cleanYear != null) {
        parts += cleanYear
        seenLower += cleanYear.lowercase()
    }

    val cleanedSubtitleTokens = item.subtitle
        .split('•', '·', '|')
        .map { it.trim() }
        .filter { token ->
            if (token.isEmpty()) return@filter false
            if (token.startsWith("★")) return@filter false
            if (cleanYear != null && (token == cleanYear || token.contains(cleanYear) && yearRegex.matches(token))) {
                return@filter false
            }
            if (cleanYear != null && yearRegex.matches(token)) return@filter false
            seenLower.add(token.lowercase())
        }

    if (cleanedSubtitleTokens.isNotEmpty()) {
        parts.addAll(cleanedSubtitleTokens.take(2))
    } else {
        val typeLabel = when {
            item.source.isLive -> "Live TV"
            item.source.isAnime -> "Anime"
            item.source.isSeries -> "Series"
            else -> "Movie"
        }
        if (seenLower.add(typeLabel.lowercase())) {
            parts += typeLabel
        }
    }

    item.rating?.takeIf { it > 0.0 }?.let { score ->
        parts += String.format(Locale.US, "★ %.1f", score)
    }

    return parts.joinToString(" • ")
}
