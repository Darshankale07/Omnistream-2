package com.example.ui.details

import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.entity.ContentReactionType
import com.example.ui.components.ContentReactionBar
import com.example.ui.theme.OmniIcons

internal val DetailsCanvasDark = Color(0xFF0E0E1A)
internal val DetailsCardSurface = Color(0xFF151629)
internal val DetailsPillSurface = Color(0xFF1B1D34)
internal val DetailsPurplePinkGradient = Brush.horizontalGradient(
    colors = listOf(
        Color(0xFF6C5CE7),
        Color(0xFF9B51E0),
        Color(0xFFC026D3),
    ),
)
internal val DetailsGoldStar = Color(0xFFFBBF24)
internal val DetailsSecondaryText = Color(0xFFA7AEC8)
internal val DetailsMutedText = Color(0xFF7B83A1)

data class SeasonPillItem(
    val id: String,
    val label: String,
    val selected: Boolean,
    val testTag: String,
)

data class MoreLikeThisPoster(
    val id: String,
    val title: String,
    val posterUrl: String?,
    val ratingText: String?,
    val subtitleText: String?,
)

fun launchShareTitleIntent(
    context: Context,
    title: String,
    year: String? = null,
    deepLinkUrl: String? = null,
) {
    val shareBody = buildString {
        append("Watch ")
        append(title)
        if (!year.isNullOrBlank()) {
            append(" (")
            append(year)
            append(")")
        }
        append(" on OmniStream")
        if (!deepLinkUrl.isNullOrBlank()) {
            append("\n")
            append(deepLinkUrl)
        }
    }
    runCatching {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, shareBody)
        }
        val chooser = Intent.createChooser(sendIntent, "Share $title").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsHeroBackdropHeader(
    title: String,
    backdropUrl: String?,
    posterUrl: String?,
    logoUrl: String?,
    year: String?,
    ratingText: String?,
    runtimeOrSeasonsText: String?,
    ageRating: String?,
    genres: List<String>,
    audioQualityBadges: List<String>,
    isInWatchlist: Boolean,
    backButtonTestTag: String,
    onBack: () -> Unit,
    onToggleWatchlist: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canvasColor = MaterialTheme.colorScheme.background
    val fadeTarget = if (canvasColor == Color.Black) Color.Black else DetailsCanvasDark

    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("details_hero_header"),
    ) {
        // Widescreen hero backdrop fading smoothly into the dark canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(228.dp),
        ) {
            AsyncImage(
                model = backdropUrl ?: posterUrl,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Top subtle scrim for crisp floating icons
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                fadeTarget.copy(alpha = 0.78f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
            // Bottom smooth dissolve into dark canvas
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.36f to fadeTarget.copy(alpha = 0.18f),
                                0.68f to fadeTarget.copy(alpha = 0.76f),
                                0.90f to fadeTarget.copy(alpha = 0.96f),
                                1.0f to fadeTarget,
                            ),
                        ),
                    ),
            )
        }

        // Floating translucent top controls over the hero backdrop
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingHeroCircleButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.details_back_cd),
                onClick = onBack,
                modifier = Modifier.testTag(backButtonTestTag),
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FloatingHeroCircleButton(
                    icon = if (isInWatchlist) OmniIcons.BookmarkFilled else OmniIcons.BookmarkOutline,
                    contentDescription = if (isInWatchlist) {
                        stringResource(R.string.details_watchlist_added)
                    } else {
                        stringResource(R.string.details_watchlist_add)
                    },
                    iconTint = if (isInWatchlist) Color(0xFFC084FC) else Color.White,
                    onClick = onToggleWatchlist,
                    modifier = Modifier.testTag("details_top_bookmark_button"),
                )
                FloatingHeroCircleButton(
                    icon = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.details_action_share),
                    onClick = onShare,
                    modifier = Modifier.testTag("details_top_share_button"),
                )
            }
        }

        // Overlapping vertical poster + Official stylized title logo + 3-row metadata
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 118.dp, start = 18.dp, end = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            // Vertical poster card overlapping the backdrop fade
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DetailsCardSurface,
                border = BorderStroke(1.dp, Color(0x33FFFFFF)),
                shadowElevation = 10.dp,
                modifier = Modifier
                    .width(96.dp)
                    .height(140.dp)
                    .testTag("details_hero_poster"),
            ) {
                AsyncImage(
                    model = posterUrl ?: backdropUrl,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Right column: Official Title Logo (or fallback bold title) + 3 metadata rows
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OfficialTitleLogoOrText(
                    title = title,
                    logoUrl = logoUrl,
                )

                // Row 1: Year • ★ Rating • Runtime/Seasons • Age Rating
                MetadataDotRow(
                    year = year,
                    ratingText = ratingText,
                    runtimeOrSeasonsText = runtimeOrSeasonsText,
                    ageRating = ageRating,
                )

                // Row 2: Genres dot-separated
                val cleanGenres = genres.filter { it.isNotBlank() }.take(4)
                if (cleanGenres.isNotEmpty()) {
                    Text(
                        text = cleanGenres.joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = DetailsSecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("details_genres_row"),
                    )
                }

                // Row 3: Compact pill badges for available audio & quality
                val cleanBadges = audioQualityBadges.filter { it.isNotBlank() }.distinct()
                if (cleanBadges.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .testTag("details_audio_quality_badges"),
                    ) {
                        cleanBadges.forEach { badge ->
                            Surface(
                                color = DetailsPillSurface,
                                shape = RoundedCornerShape(7.dp),
                                border = BorderStroke(1.dp, Color(0x28FFFFFF)),
                            ) {
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = Color(0xFFE2E8F0),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingHeroCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color = Color.White,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0x990E0E1A))
                .border(1.dp, Color(0x33FFFFFF), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun OfficialTitleLogoOrText(
    title: String,
    logoUrl: String?,
) {
    var logoLoaded by remember(logoUrl) { mutableStateOf(false) }
    var logoFailed by remember(logoUrl) { mutableStateOf(false) }

    val shouldAttemptLogo = !logoUrl.isNullOrBlank() && !logoFailed

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (shouldAttemptLogo) {
            AsyncImage(
                model = logoUrl,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                onSuccess = { logoLoaded = true },
                onError = { logoFailed = true },
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .heightIn(max = 62.dp)
                    .testTag("details_official_logo"),
            )
        }
        // Display bold styled typography whenever logo is unavailable, failed, or still loading
        if (!shouldAttemptLogo || !logoLoaded) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.4).sp,
                    lineHeight = 28.sp,
                ),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("details_title_text"),
            )
        }
    }
}

@Composable
private fun MetadataDotRow(
    year: String?,
    ratingText: String?,
    runtimeOrSeasonsText: String?,
    ageRating: String?,
) {
    val hasAny = !year.isNullOrBlank() ||
        !ratingText.isNullOrBlank() ||
        !runtimeOrSeasonsText.isNullOrBlank() ||
        !ageRating.isNullOrBlank()
    if (!hasAny) return

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.testTag("details_metadata_row"),
    ) {
        var needsDot = false

        if (!year.isNullOrBlank()) {
            Text(
                text = year,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFE2E8F0),
                maxLines = 1,
            )
            needsDot = true
        }

        if (!ratingText.isNullOrBlank()) {
            if (needsDot) MetadataSeparatorDot()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = null,
                    tint = DetailsGoldStar,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = ratingText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                )
            }
            needsDot = true
        }

        if (!runtimeOrSeasonsText.isNullOrBlank()) {
            if (needsDot) MetadataSeparatorDot()
            Text(
                text = runtimeOrSeasonsText,
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFD1D5EB),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            needsDot = true
        }

        if (!ageRating.isNullOrBlank()) {
            if (needsDot) MetadataSeparatorDot()
            Surface(
                color = Color(0x26FFFFFF),
                shape = RoundedCornerShape(4.dp),
            ) {
                Text(
                    text = ageRating,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color(0xFFF1F5F9),
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun MetadataSeparatorDot() {
    Text(
        text = "•",
        style = MaterialTheme.typography.labelMedium,
        color = DetailsMutedText,
    )
}

@Composable
fun DetailsStreamlinedActionBlock(
    playLabel: String,
    playProgressFraction: Float,
    onPlayClick: () -> Unit,
    downloadLabel: String?,
    isDownloadInProgress: Boolean,
    isDownloaded: Boolean,
    onDownloadClick: (() -> Unit)?,
    isInWatchlist: Boolean,
    watchlistButtonTestTag: String,
    onToggleWatchlist: () -> Unit,
    showTrailer: Boolean,
    trailerButtonTestTag: String,
    onWatchTrailer: () -> Unit,
    onShare: () -> Unit,
    selectedReaction: ContentReactionType?,
    onOpenRateSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 1. Prominent full-width purple-pink gradient primary Play / Resume CTA
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(DetailsPurplePinkGradient)
                .clickable(role = Role.Button, onClick = onPlayClick)
                .testTag("details_play_button"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = playLabel,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (playProgressFraction > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(playProgressFraction.coerceIn(0.03f, 1f))
                            .height(3.dp)
                            .background(Color.White),
                    )
                }
            }
        }

        // 2. Clean dark outlined Download button below Play CTA
        if (downloadLabel != null && onDownloadClick != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = DetailsCardSurface,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isDownloaded) Color(0xFF4ADE80).copy(alpha = 0.55f) else Color(0x2EFFFFFF),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = onDownloadClick)
                    .testTag("details_download_button"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (isDownloadInProgress) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFFC084FC),
                        )
                    } else {
                        Icon(
                            imageVector = if (isDownloaded) OmniIcons.DownloadDone else OmniIcons.Download,
                            contentDescription = null,
                            tint = if (isDownloaded) Color(0xFF4ADE80) else Color.White,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = downloadLabel,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        ),
                        color = if (isDownloaded) Color(0xFF86EFAC) else Color(0xFFF1F5F9),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 3. Evenly spaced JioHotstar-style horizontal icon bar: Watchlist, Trailer, Share, Rate
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp)
                .testTag("details_icon_action_bar"),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HorizontalActionBarItem(
                icon = if (isInWatchlist) Icons.Filled.Check else Icons.Filled.Add,
                label = stringResource(R.string.details_action_watchlist),
                highlighted = isInWatchlist,
                onClick = onToggleWatchlist,
                modifier = Modifier
                    .weight(1f)
                    .testTag(watchlistButtonTestTag),
            )

            if (showTrailer) {
                HorizontalActionBarItem(
                    icon = OmniIcons.Reels,
                    label = stringResource(R.string.details_action_trailer),
                    highlighted = false,
                    onClick = onWatchTrailer,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(trailerButtonTestTag),
                )
            }

            HorizontalActionBarItem(
                icon = Icons.Filled.Share,
                label = stringResource(R.string.details_action_share),
                highlighted = false,
                onClick = onShare,
                modifier = Modifier
                    .weight(1f)
                    .testTag("details_share_button"),
            )

            val rateLabel = when (selectedReaction) {
                ContentReactionType.LOVE -> stringResource(R.string.reaction_love)
                ContentReactionType.LIKE -> stringResource(R.string.reaction_like)
                ContentReactionType.NOT_FOR_ME -> stringResource(R.string.reaction_not_for_me)
                null -> stringResource(R.string.details_action_rate)
            }
            HorizontalActionBarItem(
                icon = if (selectedReaction != null) OmniIcons.Heart else OmniIcons.HeartOutline,
                label = rateLabel,
                highlighted = selectedReaction != null,
                highlightTint = if (selectedReaction == ContentReactionType.LOVE) {
                    Color(0xFFF472B6)
                } else {
                    Color(0xFFA78BFA)
                },
                onClick = onOpenRateSheet,
                modifier = Modifier
                    .weight(1f)
                    .testTag("details_rate_button"),
            )
        }
    }
}

@Composable
private fun HorizontalActionBarItem(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlightTint: Color = Color(0xFFC084FC),
) {
    val contentColor = if (highlighted) highlightTint else Color(0xFFE2E8F0)
    Column(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (highlighted) highlightTint else DetailsSecondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun DetailsAvailabilitySynopsisCastBlock(
    availabilitySummary: String?,
    synopsis: String,
    castOrStudioLine: String?,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(synopsis) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!availabilitySummary.isNullOrBlank()) {
            Text(
                text = availabilitySummary,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Color(0xFFCBD5F5),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("details_availability_summary"),
            )
        }

        if (synopsis.isNotBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = synopsis,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        lineHeight = 20.sp,
                    ),
                    color = DetailsSecondaryText,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("details_synopsis_text"),
                )
                if (synopsis.length > 130) {
                    Text(
                        text = stringResource(
                            if (expanded) R.string.watch_synopsis_less else R.string.watch_synopsis_more,
                        ),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = Color(0xFFA78BFA),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 32.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) { expanded = !expanded }
                            .padding(vertical = 4.dp)
                            .testTag("details_synopsis_toggle"),
                    )
                }
            }
        }

        if (!castOrStudioLine.isNullOrBlank()) {
            Text(
                text = castOrStudioLine,
                style = MaterialTheme.typography.bodySmall,
                color = DetailsMutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("details_cast_line"),
            )
        }
    }
}

@Composable
fun GradientSeasonSelectorRow(
    seasons: List<SeasonPillItem>,
    onSelect: (SeasonPillItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("details_season_tabs"),
        contentPadding = PaddingValues(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(items = seasons, key = { it.id }) { season ->
            val shape = RoundedCornerShape(999.dp)
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(shape)
                    .then(
                        if (season.selected) {
                            Modifier.background(DetailsPurplePinkGradient)
                        } else {
                            Modifier
                                .background(DetailsCardSurface)
                                .border(1.dp, Color(0x26FFFFFF), shape)
                        },
                    )
                    .clickable(role = Role.Tab) { onSelect(season) }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
                    .testTag(season.testTag),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = season.label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (season.selected) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = if (season.selected) Color.White else DetailsSecondaryText,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun RichEpisodeCard(
    episodeNumber: Int,
    title: String,
    description: String,
    thumbnailUrl: String?,
    durationBadge: String,
    bottomMetaLine: String,
    isWatched: Boolean,
    progressFraction: Float,
    isDownloading: Boolean,
    isDownloaded: Boolean,
    cardTestTag: String,
    playTargetTestTag: String? = null,
    downloadButtonTestTag: String? = null,
    onPlayClick: () -> Unit,
    onDownloadClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = DetailsCardSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isWatched) Color(0xFF4ADE80).copy(alpha = 0.35f) else Color(0x1CFFFFFF),
        ),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onPlayClick)
            .testTag(cardTestTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: 16:9 episode thumbnail with subtle play overlay & duration/quality badge
            Box(
                modifier = Modifier
                    .width(136.dp)
                    .height(78.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF1E213A))
                    .then(
                        if (playTargetTestTag != null) {
                            Modifier
                                .clickable(role = Role.Button, onClick = onPlayClick)
                                .testTag(playTargetTestTag)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                AsyncImage(
                    model = thumbnailUrl,
                    contentDescription = "$episodeNumber. $title",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                // Subtle darkening scrim for play icon & badge legibility
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.12f),
                                    Color.Black.copy(alpha = 0.42f),
                                ),
                            ),
                        ),
                )
                // Centered translucent play circle overlay
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xAA0E0E1A))
                        .border(1.dp, Color(0x55FFFFFF), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Play Episode $episodeNumber",
                        tint = Color.White,
                        modifier = Modifier.size(19.dp),
                    )
                }
                // Bottom-left duration / quality pill badge
                if (durationBadge.isNotBlank()) {
                    Surface(
                        color = Color(0xCC0A0B14),
                        shape = RoundedCornerShape(5.dp),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 6.dp, bottom = if (progressFraction > 0f) 7.dp else 6.dp),
                    ) {
                        Text(
                            text = durationBadge,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = Color.White,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }
                // Watched indicator badge in top-right of thumbnail
                if (isWatched) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(Color(0xDD16A34A)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Watched",
                            tint = Color.White,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
                // Slim watched progress bar at bottom edge of thumbnail
                if (progressFraction > 0f && !isWatched) {
                    LinearProgressIndicator(
                        progress = { progressFraction.coerceIn(0.04f, 0.98f) },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(3.dp),
                        color = Color(0xFFC026D3),
                        trackColor = Color.White.copy(alpha = 0.25f),
                    )
                }
            }

            // Right: Episode number & title, 2-line description, bottom audio/quality metadata
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val formattedTitle = remember(episodeNumber, title) {
                        val trimmed = title.trim()
                        if (trimmed.startsWith("$episodeNumber.")) {
                            trimmed
                        } else {
                            "$episodeNumber. ${trimmed.ifBlank { "Episode $episodeNumber" }}"
                        }
                    }
                    Text(
                        text = formattedTitle,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        ),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (onDownloadClick != null) {
                        IconButton(
                            onClick = onDownloadClick,
                            modifier = Modifier
                                .size(48.dp)
                                .then(
                                    if (downloadButtonTestTag != null) {
                                        Modifier.testTag(downloadButtonTestTag)
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            when {
                                isDownloading -> CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF8B5CF6),
                                )
                                isDownloaded -> Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Color(0x286C5CE7))
                                        .border(1.dp, Color(0xFF8B5CF6), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = OmniIcons.DownloadDone,
                                        contentDescription = stringResource(R.string.download_downloaded),
                                        tint = Color(0xFF8B5CF6),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                else -> Icon(
                                    imageVector = OmniIcons.Download,
                                    contentDescription = stringResource(R.string.download_action),
                                    tint = DetailsSecondaryText,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineHeight = 16.sp,
                        ),
                        color = DetailsSecondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (bottomMetaLine.isNotBlank()) {
                    Text(
                        text = bottomMetaLine,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = DetailsMutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun MoreLikeThisCarousel(
    posters: List<MoreLikeThisPoster>,
    onSelectPoster: (MoreLikeThisPoster) -> Unit,
    modifier: Modifier = Modifier,
    sectionTestTag: String = "details_similar",
) {
    if (posters.isEmpty()) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(sectionTestTag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.details_more_like_this),
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
            ),
            color = Color.White,
            modifier = Modifier.padding(horizontal = 18.dp),
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(items = posters, key = { it.id }) { poster ->
                Column(
                    modifier = Modifier
                        .width(114.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { onSelectPoster(poster) }
                        .testTag("more_like_this_${poster.id}"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(166.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(DetailsCardSurface)
                            .border(1.dp, Color(0x1EFFFFFF), RoundedCornerShape(12.dp)),
                    ) {
                        AsyncImage(
                            model = poster.posterUrl,
                            contentDescription = poster.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (!poster.ratingText.isNullOrBlank()) {
                            Surface(
                                color = Color(0xCC0A0B14),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Star,
                                        contentDescription = null,
                                        tint = DetailsGoldStar,
                                        modifier = Modifier.size(10.dp),
                                    )
                                    Text(
                                        text = poster.ratingText,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = poster.title,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = Color(0xFFE2E8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RateTitleModalSheet(
    title: String,
    selectedReaction: ContentReactionType?,
    onToggleReaction: (ContentReactionType) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF141628),
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        modifier = Modifier.testTag("details_rate_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.details_rate_sheet_title, title),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                ),
                color = Color.White,
            )
            Text(
                text = stringResource(R.string.details_rate_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = DetailsSecondaryText,
            )
            Spacer(modifier = Modifier.height(2.dp))
            ContentReactionBar(
                selectedReaction = selectedReaction,
                onSelectReaction = { reaction ->
                    onToggleReaction(reaction)
                    onDismiss()
                },
            )
        }
    }
}
