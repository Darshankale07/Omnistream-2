package com.example.ui.home

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.example.ui.components.MidnightGlassPillButton
import com.example.ui.components.MidnightGradientPlayButton
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.ShimmerBox
import com.example.ui.player.CodecSessionPriority
import com.example.ui.player.OmniCodecResourceCoordinator
import com.example.ui.player.OmniPlaybackLoadProfile
import com.example.ui.player.buildOmniLoadControl
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandGradientColors
import com.example.ui.theme.BrandMagentaPurple
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.rememberAmbientWashColor
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Midnight Glass Full-Bleed Hero Featured Billboard (~436.dp):
 * - Full-bleed poster/backdrop melting cleanly into canvas (#07070F / #000000)
 * - Subtle blue-violet ambient wave accent along the bottom edge
 * - "NOW STREAMING" micro-label, bold display title, deduplicated metadata
 * - Glowing gradient Play pill CTA + frosted glass Details pill CTA
 * - Animated pill pager indicators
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
                .height(436.dp),
            cornerRadius = 0.dp,
        )
        return
    }
    if (items.isEmpty()) return

    val pagerState = rememberPagerState(pageCount = { items.size })
    val activeItem = items.getOrNull(pagerState.currentPage) ?: items.first()
    val ambientWash = rememberAmbientWashColor(
        imageUrl = activeItem.backdropUrl ?: activeItem.posterUrl,
        fallback = BrandVividViolet,
    )
    val canvasColor = MaterialTheme.colorScheme.background

    LaunchedEffect(items.size, pagerState.isScrollInProgress, pagerState.currentPage) {
        if (items.size <= 1 || pagerState.isScrollInProgress) return@LaunchedEffect
        delay(6_500L)
        val nextPage = (pagerState.currentPage + 1) % items.size
        pagerState.animateScrollToPage(nextPage)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(436.dp)
            .background(canvasColor)
            .testTag("home_hero_carousel"),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            val isCurrent = pagerState.currentPage == page && !pagerState.isScrollInProgress
            val previewUrl = remember(item.mediaKey) {
                previewUrlProvider(item)?.let { UrlSecurity.sanitizeHttpsUrlOrNull(it) }
            }
            HeroBillboardSlide(
                item = item,
                canvasColor = canvasColor,
                ambientWash = ambientWash,
                isCurrentPage = isCurrent,
                previewStreamUrl = previewUrl,
                onPlay = { onWatchNow(item) },
                onDetails = { onOpenDetails(item) },
            )
        }

        // Animated pill pager dots anchored cleanly at the bottom
        if (items.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(items.size) { idx ->
                    val selected = pagerState.currentPage == idx
                    val dotWidth by animateDpAsState(
                        targetValue = if (selected) 24.dp else 6.dp,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                        label = "hero_dot_$idx",
                    )
                    Box(
                        modifier = Modifier
                            .height(5.dp)
                            .width(dotWidth)
                            .clip(CircleShape)
                            .background(
                                brush = if (selected) {
                                    Brush.horizontalGradient(BrandGradientColors)
                                } else {
                                    Brush.horizontalGradient(
                                        listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.28f)),
                                    )
                                },
                            ),
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun HeroBillboardSlide(
    item: MediaItem,
    canvasColor: Color,
    ambientWash: Color,
    isCurrentPage: Boolean,
    previewStreamUrl: String?,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
) {
    val context = LocalContext.current
    val previewSessionId = remember(item.mediaKey) { "hero_preview_${item.mediaKey}" }
    var previewPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var previewReady by remember { mutableStateOf(false) }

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
            .fillMaxSize()
            .clickable(role = Role.Button, onClick = onDetails)
            .testTag("home_hero_slide_${item.exactId}"),
    ) {
        PixelSizedImage(
            url = item.backdropUrl ?: item.posterUrl,
            contentDescription = "${item.title} featured banner",
            width = 480.dp,
            height = 436.dp,
            modifier = Modifier.fillMaxSize(),
        )

        // Muted 3s preview crossfade layer when stream is available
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

        // Top-to-bottom multi-stop vignette melting cleanly into Midnight Canvas / AMOLED
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to canvasColor.copy(alpha = 0.62f),
                            0.22f to Color.Transparent,
                            0.48f to canvasColor.copy(alpha = 0.25f),
                            0.74f to canvasColor.copy(alpha = 0.86f),
                            1.0f to canvasColor,
                        ),
                    ),
                ),
        )

        // Subtle 14% Palette ambient tint wash
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            ambientWash.copy(alpha = 0.14f),
                            canvasColor,
                        ),
                    ),
                ),
        )

        // Subtle blue-violet ambient wave ribbon accent along the bottom edge
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .align(Alignment.BottomCenter),
        ) {
            val w = size.width
            val h = size.height
            val wave = Path().apply {
                moveTo(0f, h * 0.78f)
                cubicTo(w * 0.28f, h * 0.20f, w * 0.68f, h * 1.05f, w, h * 0.42f)
            }
            drawPath(
                path = wave,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        BrandElectricBlue.copy(alpha = 0.26f),
                        BrandVividViolet.copy(alpha = 0.30f),
                        BrandMagentaPurple.copy(alpha = 0.22f),
                    ),
                ),
                style = Stroke(width = 2.dp.toPx()),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        BrandVividViolet.copy(alpha = 0.16f),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.5f, h * 0.9f),
                    radius = w * 0.55f,
                ),
                radius = w * 0.55f,
                center = Offset(w * 0.5f, h * 0.9f),
            )
        }

        // Foreground Hero typography + CTAs
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.home_hero_now_streaming),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                color = BrandElectricBlue,
            )

            Text(
                text = item.title,
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val metaText = formatHeroBannerMetadata(item)
            if (metaText.isNotBlank()) {
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("home_hero_meta_${item.exactId}"),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MidnightGradientPlayButton(
                    text = stringResource(R.string.player_play),
                    icon = Icons.Filled.PlayArrow,
                    onClick = onPlay,
                    modifier = Modifier
                        .weight(1.15f)
                        .testTag("home_hero_watch_${item.exactId}"),
                )

                MidnightGlassPillButton(
                    text = stringResource(R.string.home_hero_details),
                    icon = OmniIcons.InfoCircle,
                    onClick = onDetails,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("home_hero_details_${item.exactId}"),
                )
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
