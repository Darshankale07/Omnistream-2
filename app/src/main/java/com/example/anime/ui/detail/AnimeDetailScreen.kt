package com.example.anime.ui.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.ui.catalog.mapAnimeErrorRes
import com.example.data.download.DownloadStatus
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.ShimmerBox
import com.example.ui.components.SourcePill
import com.example.ui.download.DownloadPickerBottomSheet
import com.example.ui.theme.OmniIcons

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AnimeDetailScreen(
    viewModel: AnimeDetailViewModel,
    onBack: () -> Unit,
    onPlayEpisode: (anilistId: Int, episode: AnimeEpisode, audioTrack: AnimeAudioTrack, animeTitle: String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }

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
                    val epState = state.episodesState
                    val allChips = remember(item.genres, item.tags) {
                        (item.genres + item.tags).distinct().take(12)
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("anime_detail_list"),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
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
                                        SourcePill(
                                            text = "ANILIST #${item.anilistId}",
                                            containerColor = MaterialTheme.colorScheme.secondary,
                                            contentColor = MaterialTheme.colorScheme.onSecondary,
                                        )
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
                                    }
                                }
                            }
                        }

                        // Primary Watch Now / Continue Watching CTA (always visible for zero-friction playback)
                        val resumeEp = collection?.lastWatchedEpisodeId?.takeIf { it.isNotBlank() }?.let { epId ->
                            AnimeEpisode(
                                episodeId = epId,
                                number = collection.lastWatchedEpisodeNumber.coerceAtLeast(1),
                                title = "Episode ${collection.lastWatchedEpisodeNumber.coerceAtLeast(1)}",
                            )
                        }
                        val firstAvailableEp = epState.episodes.firstOrNull()
                        val primaryEp = resumeEp ?: firstAvailableEp
                        if (primaryEp != null) {
                            item(key = "anime_continue_cta") {
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onPlayEpisode(
                                            item.anilistId,
                                            primaryEp,
                                            epState.audioTrack,
                                            item.title,
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp)
                                        .height(50.dp)
                                        .testTag("anime_continue_episode_button"),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (resumeEp != null) {
                                            stringResource(R.string.anime_continue_ep, resumeEp.number)
                                        } else {
                                            "${stringResource(R.string.details_watch_now)} • Ep ${primaryEp.number} (${epState.audioTrack.name})"
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                }
                            }
                        }

                        // User Collection Category Selector
                        item(key = "anime_collection_controls") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "My Collection",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        if (collection != null) {
                                            OutlinedButton(
                                                onClick = viewModel::removeFromCollection,
                                                modifier = Modifier.height(40.dp),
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
                                }
                            }
                        }

                        // Synopsis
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

                        // Episodes Header + SUB/DUB Toggle
                        item(key = "anime_episodes_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.anime_episodes_title),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AnimeAudioTrack.entries.forEach { track ->
                                        FilterChip(
                                            selected = epState.audioTrack == track,
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                viewModel.selectAudioTrack(track)
                                            },
                                            label = {
                                                Text(
                                                    text = if (track == AnimeAudioTrack.SUB) {
                                                        stringResource(R.string.anime_audio_sub)
                                                    } else {
                                                        stringResource(R.string.anime_audio_dub)
                                                    },
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            },
                                            modifier = Modifier.testTag("anime_audio_${track.apiParam}"),
                                        )
                                    }
                                }
                            }
                        }

                        // Episodes List / States (loads automatically with zero manual setup)
                        when {
                            epState.isLoading -> {
                                item(key = "anime_episodes_loading") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 24.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }

                            epState.error != null -> {
                                item(key = "anime_episodes_error") {
                                    FriendlyErrorBanner(
                                        messageRes = mapAnimeErrorRes(epState.error),
                                        onRetry = viewModel::retryEpisodes,
                                        modifier = Modifier.padding(horizontal = 20.dp),
                                    )
                                }
                            }

                            else -> {
                                items(
                                    items = epState.episodes,
                                    key = { "${epState.audioTrack.name}:${it.episodeId}" },
                                ) { ep ->
                                    val isLastWatched = collection?.lastWatchedEpisodeNumber == ep.number
                                    val epDownload = state.downloads.firstOrNull {
                                        it.episodeId == ep.episodeId || it.episode == ep.number
                                    }
                                    EpisodeRowCard(
                                        episode = ep,
                                        isLastWatched = isLastWatched,
                                        downloadStatus = epDownload?.status,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onPlayEpisode(item.anilistId, ep, epState.audioTrack, item.title)
                                        },
                                        onDownload = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.requestEpisodeDownload(ep)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    DownloadPickerBottomSheet(
        sheetState = state.downloadSheetState,
        onDismiss = viewModel::dismissDownloadSheet,
        onConfirmDownload = viewModel::confirmDownload,
    )
}

@Composable
private fun EpisodeRowCard(
    episode: AnimeEpisode,
    isLastWatched: Boolean,
    downloadStatus: DownloadStatus?,
    onClick: () -> Unit,
    onDownload: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("anime_episode_${episode.number}"),
        colors = CardDefaults.cardColors(
            containerColor = if (isLastWatched) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isLastWatched) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = episode.number.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = episode.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (episode.isFiller) {
                    Text(
                        text = "Filler",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            IconButton(
                onClick = onDownload,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("anime_episode_download_${episode.number}"),
            ) {
                when (downloadStatus) {
                    DownloadStatus.COMPLETED -> Icon(
                        imageVector = OmniIcons.DownloadDone,
                        contentDescription = "Episode ${episode.number} downloaded",
                        tint = MaterialTheme.colorScheme.secondary,
                    )

                    DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )

                    else -> Icon(
                        imageVector = OmniIcons.Download,
                        contentDescription = "Download episode ${episode.number}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "Play episode ${episode.number}",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}
