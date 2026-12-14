package com.example.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.ShimmerBase
import com.example.ui.theme.ShimmerHighlight
import java.io.File
import java.util.Locale

/**
 * Pixel-sized Coil image loader so Coil decodes bitmaps at exact target pixels rather than full resolution.
 */
@Composable
fun PixelSizedImage(
    url: String?,
    contentDescription: String?,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderIcon: Boolean = true,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val widthPx = with(density) { width.roundToPx().coerceAtLeast(1) }
    val heightPx = with(density) { height.roundToPx().coerceAtLeast(1) }

    val request = remember(url, widthPx, heightPx) {
        if (url.isNullOrBlank()) {
            null
        } else {
            val imageData: Any = if (url.startsWith("/")) File(url) else url
            ImageRequest.Builder(context)
                .data(imageData)
                .size(widthPx, heightPx)
                .precision(Precision.EXACT)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .crossfade(200)
                .build()
        }
    }

    Box(
        modifier = modifier
            .size(width = width, height = height)
            .background(MaterialTheme.colorScheme.surfaceContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (placeholderIcon) {
            Icon(
                imageVector = OmniIcons.Movie,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 12.dp,
) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val offsetX by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer_x",
    )
    val baseColor = MaterialTheme.colorScheme.surfaceContainer
    val highlightColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val brush = Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(offsetX, 0f),
        end = Offset(offsetX + 320f, 180f),
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(brush),
    )
}

@Composable
fun PosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 124.dp,
    posterHeight: Dp = 186.dp,
    rankBadge: Int? = null,
) {
    val cardDescription = remember(item.title, item.subtitle, item.rating, rankBadge) {
        buildString {
            if (rankBadge != null) append("Rank $rankBadge, ")
            append(item.title)
            if (item.subtitle.isNotBlank()) append(", ${item.subtitle}")
            item.rating?.let { append(", rated ${String.format(Locale.US, "%.1f", it)}") }
        }
    }

    Column(
        modifier = modifier
            .width(width)
            .clip(RoundedCornerShape(12.dp))
            .pressScaleClickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = cardDescription }
            .testTag("poster_card_${item.mediaKey}"),
    ) {
        Box(
            modifier = Modifier
                .size(width = width, height = posterHeight)
                .clip(RoundedCornerShape(12.dp))
                .border(
                    width = 0.75.dp,
                    brush = com.example.ui.theme.GlassSpecularBorderBrush,
                    shape = RoundedCornerShape(12.dp),
                ),
        ) {
            PixelSizedImage(
                url = item.posterUrl,
                contentDescription = null,
                width = width,
                height = posterHeight,
            )

            // Subtle midnight bottom vignette
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xCC07070F)),
                        ),
                    ),
            )

            if (rankBadge != null) {
                Surface(
                    color = Color(0xD90B0D18),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(0.75.dp, Color(0x38FFFFFF)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            imageVector = OmniIcons.Flame,
                            contentDescription = null,
                            tint = com.example.ui.theme.RankFlameOrange,
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = "#$rankBadge",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            } else if (item.source == MediaSource.ARCHIVE_MOVIE) {
                SourcePill(
                    text = "FREE",
                    containerColor = Color(0xD9121423),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp),
                )
            }

            if (item.rating != null && item.rating > 0.0) {
                Surface(
                    color = Color(0xCC07070F),
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(0.5.dp, Color(0x24FFFFFF)),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            tint = com.example.ui.theme.RatingGold,
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f", item.rating),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            val microBadge = remember(item.source, item.originalLanguage, item.subtitle) {
                resolvePosterMicroBadge(item)
            }
            if (microBadge != null) {
                Surface(
                    color = Color(0xCC07070F),
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(0.5.dp, Color(0x28FFFFFF)),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(7.dp)
                        .testTag("poster_micro_badge_${item.mediaKey}"),
                ) {
                    Text(
                        text = microBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(7.dp))

        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val cleanSubtitle = remember(item.subtitle, item.source) {
            sanitizePosterSubtitle(item)
        }
        if (cleanSubtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = cleanSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun resolvePosterMicroBadge(item: MediaItem): String? {
    if (item.hasHindiDub) return "Hindi Dub"
    val subLower = item.subtitle.lowercase(Locale.US)
    val isReturningSeries = item.source.isSeries && (
        subLower.contains("new season") ||
            subLower.contains("returning") ||
            subLower.contains("airing") ||
            Regex("""s\d{2,}|season\s*[2-9]""").containsMatchIn(subLower)
        )
    if (isReturningSeries) return "New Season"

    return resolveConciseLanguageBadge(item.originalLanguage)
}

internal fun resolveConciseLanguageBadge(rawLang: String?): String? {
    val code = rawLang?.trim()?.lowercase(Locale.US)?.substringBefore("-")?.substringBefore("_")
        ?: return null
    return when (code) {
        "hi", "hin", "hindi" -> "Hindi"
        "ta", "tam", "tamil" -> "Tamil"
        "te", "tel", "telugu" -> "Telugu"
        "ml", "mal", "malayalam" -> "Malayalam"
        "kn", "kan", "kannada" -> "Kannada"
        "ko", "kor", "korean" -> "Korean"
        "ja", "jpn", "japanese" -> "Japanese"
        "mr", "mar", "marathi" -> "Marathi"
        "bn", "ben", "bengali" -> "Bengali"
        else -> null
    }
}

private fun sanitizePosterSubtitle(item: MediaItem): String {
    val raw = item.subtitle.trim()
    if (raw.isEmpty()) return ""
    if (item.source.isSeries && Regex("""(?i)\b(ep|episode)\s*\d+\b""").containsMatchIn(raw)) {
        return "New Season"
    }
    return raw
}

/**
 * Midnight Glass Ranked Poster Card (kept compatible with Top10PosterCard callers).
 */
@Composable
fun Top10PosterCard(
    rank: Int,
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PosterCard(
        item = item,
        onClick = onClick,
        modifier = modifier.testTag("top10_card_${rank}_${item.mediaKey}"),
        width = 128.dp,
        posterHeight = 192.dp,
        rankBadge = rank,
    )
}

@Composable
fun LiveChannelCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 188.dp,
    height: Dp = 106.dp,
) {
    val desc = "${item.title}, Live TV channel, ${item.subtitle}"
    MidnightGlassSurface(
        modifier = modifier
            .width(width)
            .pressScaleClickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc }
            .testTag("live_channel_card_${item.exactId}"),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surfaceContainerHigh,
                                MaterialTheme.colorScheme.surface,
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (!item.posterUrl.isNullOrBlank()) {
                    PixelSizedImage(
                        url = item.posterUrl,
                        contentDescription = null,
                        width = 120.dp,
                        height = 60.dp,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    Icon(
                        imageVector = OmniIcons.LiveTv,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp),
                    )
                }

                // LIVE pill
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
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
                                .background(MaterialTheme.colorScheme.tertiary),
                        )
                        Text(
                            text = stringResource(R.string.player_live_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.subtitle.ifBlank { "Live Broadcast" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun SourcePill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

@Composable
fun FriendlyErrorBanner(
    @StringRes messageRes: Int,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("friendly_error_banner"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.testTag("error_retry_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_retry))
            }
        }
    }
}
