package com.example.anime.ui.detail

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeStatus
import com.example.anime.ui.catalog.RateLimitCachedBanner
import com.example.anime.ui.catalog.mapAnimeErrorRes
import com.example.core.UrlSecurity
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.ShimmerBox
import com.example.ui.components.SourcePill

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AnimeDetailScreen(
    viewModel: AnimeDetailViewModel,
    onBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER")
    onPlayEpisode: (anilistId: Int, episode: AnimeEpisode, audioTrack: AnimeAudioTrack, animeTitle: String) -> Unit = { _, _, _, _ -> },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val linkErrorMessage = stringResource(R.string.error_open_link_failed)

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbarMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets.statusBars,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("anime_detail_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.details_back_cd),
                        )
                    }
                },
                title = {
                    Text(
                        text = state.item?.title.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("anime_detail_topbar_title"),
                    )
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background),
        ) {
            when {
                state.isLoadingDetails -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        ShimmerBox(modifier = Modifier.fillMaxWidth().height(250.dp), cornerRadius = 0.dp)
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ShimmerBox(modifier = Modifier.fillMaxWidth(0.75f).height(26.dp), cornerRadius = 8.dp)
                            ShimmerBox(modifier = Modifier.fillMaxWidth().height(80.dp), cornerRadius = 12.dp)
                        }
                    }
                }

                state.detailError != null && state.item == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                    ) {
                        FriendlyErrorBanner(
                            messageRes = mapAnimeErrorRes(state.detailError!!),
                            onRetry = { viewModel.loadDetails(forceRefresh = true) },
                        )
                    }
                }

                state.item != null -> {
                    val item = state.item!!
                    val collection = state.collectionEntry
                    val trailerUrl = remember(item.trailerYoutubeId, item.trailerSite) {
                        UrlSecurity.buildAnimeTrailerUrlOrNull(item.trailerYoutubeId, item.trailerSite)
                    }
                    val allChips = remember(item.genres, item.tags) {
                        (item.genres + item.tags).distinct().take(12)
                    }
                    val statusLabelRes = remember(item.status) { mapAnimeStatusLabelRes(item.status) }
                    val watchedCount = collection?.lastWatchedEpisodeNumber ?: 0
                    val totalEpisodes = item.episodeCount ?: collection?.totalEpisodes
                    val canIncrement = totalEpisodes == null || totalEpisodes <= 0 || watchedCount < totalEpisodes

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("anime_detail_list"),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        state.rateLimitNoticeSeconds?.let { retrySec ->
                            item(key = "anime_detail_rate_limit") {
                                RateLimitCachedBanner(
                                    retryAfterSeconds = retrySec,
                                    onRetry = { viewModel.loadDetails(forceRefresh = true) },
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                                )
                            }
                        }

                        // Banner + Cover Hero
                        item(key = "anime_hero") {
                            Box(modifier = Modifier.fillMaxWidth().height(276.dp)) {
                                PixelSizedImage(
                                    url = item.bannerImageUrl ?: item.coverImageUrl,
                                    contentDescription = "${item.title} banner",
                                    width = 420.dp,
                                    height = 276.dp,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(
                                                    Color(0x55090B10),
                                                    Color(0x99090B10),
                                                    MaterialTheme.colorScheme.background,
                                                ),
                                            ),
                                        ),
                                )
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.Bottom,
                                ) {
                                    PixelSizedImage(
                                        url = item.coverImageUrl,
                                        contentDescription = "${item.title} cover",
                                        width = 104.dp,
                                        height = 152.dp,
                                        modifier = Modifier.clip(RoundedCornerShape(12.dp)),
                                    )
                                    Spacer(modifier = Modifier.width(16.dp))
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            statusLabelRes?.let { resId ->
                                                SourcePill(
                                                    text = stringResource(resId),
                                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                )
                                            }
                                            item.format?.takeIf { it.isNotBlank() }?.let { fmt ->
                                                SourcePill(
                                                    text = fmt,
                                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.headlineSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            item.seasonYear?.let {
                                                Text(
                                                    text = it.toString(),
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            item.episodeCount?.let {
                                                Text(
                                                    text = "$it eps",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            item.averageScore?.let { score ->
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Star,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                    Text(
                                                        text = "$score%",
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            }
                                        }
                                        item.studio?.takeIf { it.isNotBlank() }?.let { studioName ->
                                            Text(
                                                text = "${stringResource(R.string.anime_studio_label)}: $studioName",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.testTag("anime_detail_studio"),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Trailer CTA (from AniList trailer ID)
                        if (trailerUrl != null) {
                            item(key = "anime_trailer_cta") {
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        if (!openAllowedHttpsUrl(context, trailerUrl)) {
                                            viewModel.showMessage(linkErrorMessage)
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp)
                                        .height(50.dp)
                                        .testTag("anime_watch_trailer_button"),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.onSurface,
                                        contentColor = MaterialTheme.colorScheme.background,
                                    ),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.anime_watch_trailer),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }

                        // My List + "+1 Episode Watched" Progress Tracker
                        item(key = "anime_collection_controls") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.anime_tab_collection),
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        if (collection != null) {
                                            OutlinedButton(
                                                onClick = viewModel::removeFromCollection,
                                                modifier = Modifier
                                                    .height(48.dp)
                                                    .testTag("anime_remove_collection_button"),
                                            ) {
                                                Text("Remove", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }

                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        AnimeCollectionStatus.entries.forEach { status ->
                                            FilterChip(
                                                selected = collection?.status == status,
                                                onClick = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    viewModel.setCollectionStatus(status)
                                                },
                                                label = { Text(status.label) },
                                                modifier = Modifier.testTag("anime_set_status_${status.name.lowercase()}"),
                                            )
                                        }
                                    }

                                    // Watched episode progress + "+1 Episode Watched" button
                                    val progressLabel = if (totalEpisodes != null && totalEpisodes > 0) {
                                        stringResource(R.string.anime_watched_progress, watchedCount, totalEpisodes)
                                    } else {
                                        stringResource(R.string.anime_watched_progress_open, watchedCount)
                                    }
                                    Text(
                                        text = progressLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag("anime_watched_progress_label"),
                                    )
                                    if (totalEpisodes != null && totalEpisodes > 0) {
                                        val fraction = (watchedCount.toFloat() / totalEpisodes.toFloat()).coerceIn(0f, 1f)
                                        LinearProgressIndicator(
                                            progress = { fraction },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(6.dp)
                                                .clip(RoundedCornerShape(4.dp)),
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.incrementEpisodeWatched()
                                        },
                                        enabled = canIncrement,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .testTag("anime_increment_episode_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.anime_increment_episode),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }

                        // Synopsis (HTML & spoiler tags stripped)
                        if (item.synopsis.isNotBlank()) {
                            item(key = "anime_synopsis") {
                                Column(
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.details_overview),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = item.synopsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        // Genres & Spoiler-free Tags
                        if (allChips.isNotEmpty()) {
                            item(key = "anime_tags") {
                                FlowRow(
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    allChips.forEach { tag ->
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            shape = RoundedCornerShape(20.dp),
                                        ) {
                                            Text(
                                                text = tag,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun openAllowedHttpsUrl(context: Context, rawUrl: String): Boolean {
    val safeUrl = UrlSecurity.sanitizeAnimeStreamingUrlOrNull(rawUrl) ?: return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

private fun mapAnimeStatusLabelRes(status: AnimeStatus?): Int? = when (status) {
    AnimeStatus.RELEASING -> R.string.anime_status_releasing
    AnimeStatus.FINISHED -> R.string.anime_status_finished
    AnimeStatus.NOT_YET_RELEASED -> R.string.anime_status_upcoming
    AnimeStatus.HIATUS -> R.string.anime_status_hiatus
    AnimeStatus.CANCELLED -> R.string.anime_status_cancelled
    null -> null
}
