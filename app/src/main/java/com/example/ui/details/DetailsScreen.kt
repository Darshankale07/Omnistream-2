package com.example.ui.details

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.DurationUtils
import com.example.data.download.DownloadStatus
import com.example.data.download.OfflineDownloadItem
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.CastMember
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaDetails
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.SubtitleLanguagePreference
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvEpisodeProgress
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.PosterCard
import com.example.ui.components.ShimmerBox
import com.example.ui.components.SourcePill
import com.example.ui.download.DownloadPickerBottomSheet
import com.example.ui.theme.OmniIcons
import java.util.Locale

@Composable
fun DetailsScreen(
    viewModel: DetailsViewModel,
    onBack: () -> Unit,
    onPlay: (MediaItem) -> Unit,
    onPlayEpisode: (MediaItem, TvEpisode) -> Unit = { _, _ -> },
    onOpenSimilar: (MediaItem) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val haptics = LocalHapticFeedback.current
    var showCollectionDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbarMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding()),
        ) {
            when (val loadState = state.loadState) {
                DetailsLoadState.Loading -> DetailsSkeleton()

                is DetailsLoadState.Error -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 72.dp),
                    ) {
                        FriendlyErrorBanner(
                            messageRes = loadState.error.messageRes,
                            onRetry = viewModel::loadDetails,
                        )
                    }
                }

                is DetailsLoadState.Success -> {
                    DetailsContent(
                        details = loadState.details,
                        isInWatchlist = state.isInWatchlist,
                        collectionEntry = state.collectionEntry,
                        resumePositionMs = state.resumePositionMs,
                        seasonState = state.seasonState,
                        episodeProgress = state.episodeProgress,
                        downloads = state.downloads,
                        preferredAudioLanguage = state.preferredAudioLanguage,
                        preferredSubtitleLanguage = state.preferredSubtitleLanguage,
                        onOpenCollectionPicker = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showCollectionDialog = true
                        },
                        onOpenLanguagePicker = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showLanguageDialog = true
                        },
                        onPlay = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            val item = loadState.details.item
                            if (item.source.isSeries) {
                                val targetSeason = state.collectionEntry?.lastWatchedSeason?.coerceAtLeast(1) ?: 1
                                val targetEpisode = state.collectionEntry?.lastWatchedEpisode?.coerceAtLeast(1) ?: 1
                                val epObj = state.seasonState.episodes.firstOrNull {
                                    it.seasonNumber == targetSeason && it.episodeNumber == targetEpisode
                                } ?: state.seasonState.episodes.firstOrNull()
                                    ?: TvEpisode(
                                        seasonNumber = targetSeason,
                                        episodeNumber = targetEpisode,
                                        title = "Episode $targetEpisode",
                                    )
                                onPlayEpisode(item, epObj)
                            } else {
                                onPlay(item)
                            }
                        },
                        onDownloadMovie = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.requestMovieDownload()
                        },
                        onSelectSeason = viewModel::selectSeason,
                        onPlayEpisode = { ep ->
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onPlayEpisode(loadState.details.item, ep)
                        },
                        onDownloadEpisode = { ep ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.requestEpisodeDownload(ep)
                        },
                        onToggleEpisodeWatched = { ep ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.toggleEpisodeWatched(ep)
                        },
                        onOpenSimilar = onOpenSimilar,
                    )
                }
            }

            // Floating Back Button
            Surface(
                color = Color(0xAA090B10),
                shape = CircleShape,
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(14.dp)
                    .size(48.dp)
                    .align(Alignment.TopStart),
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("details_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.details_back_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }

    if (showCollectionDialog) {
        CollectionStatusDialog(
            currentStatus = state.collectionEntry?.status,
            onSelectStatus = { status -> viewModel.setCollectionStatus(status) },
            onRemove = { viewModel.removeFromCollection() },
            onDismiss = { showCollectionDialog = false },
        )
    }

    if (showLanguageDialog) {
        DefaultPlaybackLanguageDialog(
            currentAudio = state.preferredAudioLanguage,
            currentSubtitle = state.preferredSubtitleLanguage,
            onSelectAudio = viewModel::setPreferredAudioLanguage,
            onSelectSubtitle = viewModel::setPreferredSubtitleLanguage,
            onDismiss = { showLanguageDialog = false },
        )
    }

    DownloadPickerBottomSheet(
        sheetState = state.downloadSheetState,
        onDismiss = viewModel::dismissDownloadSheet,
        onConfirmDownload = viewModel::confirmDownload,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsContent(
    details: MediaDetails,
    isInWatchlist: Boolean,
    collectionEntry: MediaCollectionEntry?,
    resumePositionMs: Long,
    seasonState: SeasonEpisodesState,
    episodeProgress: Map<Pair<Int, Int>, TvEpisodeProgress>,
    downloads: List<OfflineDownloadItem>,
    preferredAudioLanguage: AudioLanguagePreference,
    preferredSubtitleLanguage: SubtitleLanguagePreference,
    onOpenCollectionPicker: () -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onPlay: () -> Unit,
    onDownloadMovie: () -> Unit,
    onSelectSeason: (Int) -> Unit,
    onPlayEpisode: (TvEpisode) -> Unit,
    onDownloadEpisode: (TvEpisode) -> Unit,
    onToggleEpisodeWatched: (TvEpisode) -> Unit,
    onOpenSimilar: (MediaItem) -> Unit,
) {
    val item = details.item
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("details_content_list"),
        contentPadding = PaddingValues(bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Backdrop + Poster Header
        item(key = "details_hero") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp),
            ) {
                PixelSizedImage(
                    url = item.backdropUrl ?: item.posterUrl,
                    contentDescription = "${item.title} backdrop",
                    width = 420.dp,
                    height = 320.dp,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color(0x66090B10),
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
                        url = item.posterUrl,
                        contentDescription = "${item.title} poster",
                        width = 104.dp,
                        height = 152.dp,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)),
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val badgeLabel = when (item.source) {
                            MediaSource.ARCHIVE_MOVIE -> "ARCHIVE.ORG • FREE"
                            MediaSource.IPTV_CHANNEL -> "IPTV-ORG • LIVE TV"
                            MediaSource.CINEMETA_MOVIE -> "MOVIE • HD"
                            MediaSource.CINEMETA_SERIES -> "SERIES • HD"
                            MediaSource.TMDB_TV -> "SERIES • HD"
                            MediaSource.TVMAZE_TV -> "SERIES • GUIDE"
                            MediaSource.TMDB_MOVIE -> "MOVIE • HD"
                            MediaSource.ANIME -> "ANIME • HD"
                        }
                        val badgeBg = when (item.source) {
                            MediaSource.ARCHIVE_MOVIE -> MaterialTheme.colorScheme.secondary
                            MediaSource.IPTV_CHANNEL -> MaterialTheme.colorScheme.tertiary
                            MediaSource.TVMAZE_TV -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.primaryContainer
                        }
                        val badgeFg = when (item.source) {
                            MediaSource.ARCHIVE_MOVIE -> MaterialTheme.colorScheme.onSecondary
                            MediaSource.IPTV_CHANNEL -> MaterialTheme.colorScheme.onTertiary
                            MediaSource.TVMAZE_TV -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onPrimaryContainer
                        }
                        SourcePill(text = badgeLabel, containerColor = badgeBg, contentColor = badgeFg)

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
                            item.year?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DurationUtils.formatRuntimeMinutes(item.durationSeconds)?.let { runtime ->
                                Text(
                                    text = runtime,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            item.rating?.takeIf { it > 0.0 }?.let { rating ->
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
                                        text = String.format(Locale.US, "%.1f", rating),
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

        // Primary In-App Watch Now / Resume CTA + Categorized Collection + Audio/Subtitle Preview Pill
        item(key = "details_actions") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val playLabel = when {
                        item.source.isLive -> stringResource(R.string.details_play_live)
                        item.source.isSeries && collectionEntry != null ->
                            "Resume S${collectionEntry.lastWatchedSeason.coerceAtLeast(1)} E${collectionEntry.lastWatchedEpisode.coerceAtLeast(1)}"
                        item.source.isSeries -> "Watch S1 E1"
                        resumePositionMs > 0L -> stringResource(
                            R.string.details_resume,
                            DurationUtils.formatDurationMs(resumePositionMs),
                        )
                        else -> stringResource(R.string.details_watch_now)
                    }
                    Button(
                        onClick = onPlay,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("details_play_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = playLabel,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // MovieBox-style Download CTA right next to Watch Now on Movie Details
                    if (item.source.isMovie) {
                        val movieDownload = downloads.firstOrNull { it.season == null && it.episode == null }
                        val isDownloaded = movieDownload?.status == DownloadStatus.COMPLETED
                        val isDownloading = movieDownload?.status?.isActive == true
                        OutlinedButton(
                            onClick = onDownloadMovie,
                            modifier = Modifier
                                .height(50.dp)
                                .testTag("details_download_button"),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isDownloaded) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            when {
                                isDownloaded -> Icon(
                                    imageVector = OmniIcons.DownloadDone,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(20.dp),
                                )

                                isDownloading -> CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )

                                else -> Icon(
                                    imageVector = OmniIcons.Download,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = when {
                                    isDownloaded -> stringResource(R.string.download_downloaded)
                                    isDownloading -> stringResource(R.string.download_downloading)
                                    else -> stringResource(R.string.download_action)
                                },
                                color = if (isDownloaded) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val savedStatus = collectionEntry?.status
                        OutlinedButton(
                            onClick = onOpenCollectionPicker,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .testTag("details_watchlist_button"),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isInWatchlist || savedStatus != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            ),
                        ) {
                            Icon(
                                imageVector = if (isInWatchlist || savedStatus != null) OmniIcons.BookmarkFilled else OmniIcons.BookmarkOutline,
                                contentDescription = null,
                                tint = if (isInWatchlist || savedStatus != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = savedStatus?.displayLabel ?: if (isInWatchlist) {
                                    stringResource(R.string.details_watchlist_added)
                                } else {
                                    stringResource(R.string.anime_add_to_list)
                                },
                                color = if (isInWatchlist || savedStatus != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Collection / Watchlist button row for Movies (so Download sits cleanly right next to Watch Now)
                if (item.source.isMovie) {
                    val savedStatus = collectionEntry?.status
                    OutlinedButton(
                        onClick = onOpenCollectionPicker,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("details_watchlist_button"),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isInWatchlist || savedStatus != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Icon(
                            imageVector = if (isInWatchlist || savedStatus != null) OmniIcons.BookmarkFilled else OmniIcons.BookmarkOutline,
                            contentDescription = null,
                            tint = if (isInWatchlist || savedStatus != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = savedStatus?.displayLabel ?: if (isInWatchlist) {
                                stringResource(R.string.details_watchlist_added)
                            } else {
                                stringResource(R.string.anime_add_to_list)
                            },
                            color = if (isInWatchlist || savedStatus != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Inline Audio Language (Dub) & Subtitle Preview Pill
                if (!item.source.isLive) {
                    Surface(
                        onClick = onOpenLanguagePicker,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("details_audio_subtitle_pill"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = OmniIcons.Subtitles,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(
                                        R.string.details_audio_subtitle_pill,
                                        preferredAudioLanguage.label,
                                        preferredSubtitleLanguage.label,
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = "Change",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        // Multi-Source Ratings Strip (IMDb, Rotten Tomatoes, Metacritic, Letterboxd)
        if (item.rating != null || details.ratings?.hasAnyExternalScore() == true) {
            item(key = "details_multi_ratings") {
                MultiSourceRatingsStrip(
                    tmdbRating = item.rating,
                    ratings = details.ratings,
                )
            }
        }

        // Genres
        if (details.genres.isNotEmpty()) {
            item(key = "details_genres") {
                FlowRow(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    details.genres.forEach { genre ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Text(
                                text = genre,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }

        // Overview
        if (item.overview.isNotBlank()) {
            item(key = "details_overview") {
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
                        text = item.overview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // TV Series Upcoming Episode Countdown (from keyless TVmaze schedule)
        details.upcomingEpisode?.let { upcoming ->
            if (item.source.isSeries) {
                item(key = "details_tv_upcoming") {
                    UpcomingEpisodeCountdownBanner(
                        upcoming = upcoming,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
        }

        // TV Series Season Selector & Expandable Episode List (Always playable & downloadable in-app)
        if (item.source.isSeries && details.seasons.isNotEmpty()) {
            item(key = "details_tv_seasons") {
                TvSeasonsAndEpisodesSection(
                    seasons = details.seasons,
                    seasonState = seasonState,
                    episodeProgress = episodeProgress,
                    canPlayInApp = true,
                    isTvMazeFallback = details.isTvMazeFallback,
                    onSelectSeason = onSelectSeason,
                    onPlayEpisode = onPlayEpisode,
                    onToggleEpisodeWatched = onToggleEpisodeWatched,
                    downloads = downloads,
                    onDownloadEpisode = onDownloadEpisode,
                )
            }
        }

        // Movie Franchise / Collection Row
        details.franchiseCollection?.let { franchise ->
            if (franchise.parts.isNotEmpty()) {
                item(key = "details_franchise") {
                    FranchiseCollectionRow(
                        franchise = franchise,
                        currentMovieId = item.exactId,
                        onOpenMovie = onOpenSimilar,
                    )
                }
            }
        }

        // Cast
        if (details.cast.isNotEmpty()) {
            item(key = "details_cast") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.details_cast),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(items = details.cast, key = { it.id }) { member ->
                            CastCard(member)
                        }
                    }
                }
            }
        }

        // Similar Titles
        if (details.similar.isNotEmpty()) {
            item(key = "details_similar") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.details_similar),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(items = details.similar, key = { it.mediaKey }) { similarItem ->
                            PosterCard(
                                item = similarItem,
                                onClick = { onOpenSimilar(similarItem) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DefaultPlaybackLanguageDialog(
    currentAudio: AudioLanguagePreference,
    currentSubtitle: SubtitleLanguagePreference,
    onSelectAudio: (AudioLanguagePreference) -> Unit,
    onSelectSubtitle: (SubtitleLanguagePreference) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_language_sheet_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = stringResource(R.string.settings_audio_language_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AudioLanguagePreference.entries.forEach { option ->
                        FilterChip(
                            selected = currentAudio == option,
                            onClick = { onSelectAudio(option) },
                            label = { Text(option.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            modifier = Modifier.testTag("details_pick_audio_${option.code}"),
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_subtitle_language_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SubtitleLanguagePreference.entries.forEach { option ->
                        FilterChip(
                            selected = currentSubtitle == option,
                            onClick = { onSelectSubtitle(option) },
                            label = { Text(option.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ),
                            modifier = Modifier.testTag("details_pick_sub_${option.code}"),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
}

@Composable
private fun CastCard(member: CastMember) {
    Column(
        modifier = Modifier.width(96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PixelSizedImage(
            url = member.profileUrl,
            contentDescription = member.name,
            width = 76.dp,
            height = 76.dp,
            modifier = Modifier.clip(CircleShape),
        )
        Text(
            text = member.name,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (member.character.isNotBlank()) {
            Text(
                text = member.character,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DetailsSkeleton() {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ShimmerBox(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp),
            cornerRadius = 0.dp,
        )
        Column(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShimmerBox(modifier = Modifier.fillMaxWidth(0.7f).height(26.dp), cornerRadius = 8.dp)
            ShimmerBox(modifier = Modifier.fillMaxWidth().height(48.dp), cornerRadius = 12.dp)
            ShimmerBox(modifier = Modifier.fillMaxWidth().height(90.dp), cornerRadius = 12.dp)
        }
    }
}
