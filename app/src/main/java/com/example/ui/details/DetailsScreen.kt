package com.example.ui.details

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.core.FriendlyError
import com.example.core.UrlSecurity
import com.example.data.download.DownloadStatus
import com.example.data.download.OfflineDownloadItem
import com.example.data.local.entity.ContentReactionType
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.FranchiseCollection
import com.example.domain.model.MediaDetails
import com.example.domain.model.MediaItem
import com.example.domain.model.PlaybackProgressCtaHelper
import com.example.domain.model.PrimaryPlayCta
import com.example.domain.model.SubtitleLanguagePreference
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvEpisodeProgress
import com.example.ui.download.DownloadPickerBottomSheet
import com.example.ui.download.DownloadSheetUiState
import java.util.Locale

@Composable
fun DetailsScreen(
    viewModel: DetailsViewModel,
    onBack: () -> Unit,
    onPlay: (MediaItem) -> Unit,
    onPlayEpisode: (MediaItem, TvEpisode) -> Unit = { item, _ -> onPlay(item) },
    onOpenSimilar: (MediaItem) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showLanguageSheet by remember { mutableStateOf(false) }
    var showRateSheet by remember { mutableStateOf(false) }

    val canvasColor = if (MaterialTheme.colorScheme.background == Color.Black) {
        Color.Black
    } else {
        DetailsCanvasDark
    }

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearSnackbarMessage()
    }

    val currentDetails = (state.loadState as? DetailsLoadState.Success)?.details

    Scaffold(
        containerColor = canvasColor,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(canvasColor)
                .padding(bottom = innerPadding.calculateBottomPadding()),
            contentAlignment = Alignment.TopCenter,
        ) {
            when (val loadState = state.loadState) {
                DetailsLoadState.Loading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Color(0xFFC084FC))
                    }
                }

                is DetailsLoadState.Error -> {
                    DetailsErrorView(
                        error = loadState.error,
                        onRetry = { viewModel.loadDetails() },
                        onBack = onBack,
                    )
                }

                is DetailsLoadState.Success -> {
                    val details = loadState.details
                    val movieDownload = remember(state.downloads) {
                        state.downloads.firstOrNull { it.season == null && it.episode == null }
                    }
                    val episodeDownloads = remember(state.downloads) {
                        state.downloads
                            .filter { it.season != null && it.episode != null }
                            .associateBy { (it.season ?: 1) to (it.episode ?: 1) }
                    }
                    val isPreparingDownload = state.downloadSheetState is DownloadSheetUiState.Resolving

                    DetailsContent(
                        details = details,
                        isInWatchlist = state.isInWatchlist,
                        selectedSeasonNumber = state.seasonState.selectedSeasonNumber,
                        seasonEpisodes = state.seasonState.episodes,
                        isLoadingSeason = state.seasonState.isLoading,
                        episodeProgress = state.episodeProgress,
                        moviePositionMs = state.playbackHistory?.positionMs ?: state.resumePositionMs,
                        movieDurationMs = state.playbackHistory?.durationMs ?: 0L,
                        preferredAudioLanguage = state.preferredAudioLanguage,
                        preferredSubtitleLanguage = state.preferredSubtitleLanguage,
                        movieDownload = movieDownload,
                        episodeDownloads = episodeDownloads,
                        isPreparingDownload = isPreparingDownload,
                        selectedReaction = state.selectedReaction,
                        onBack = onBack,
                        onPlay = onPlay,
                        onPlayEpisode = onPlayEpisode,
                        onToggleWatchlist = { viewModel.toggleWatchlist() },
                        onSelectSeason = { seasonNum -> viewModel.selectSeason(seasonNum) },
                        onWatchTrailer = {
                            val trailerUrl = details.trailerYoutubeId?.let { id ->
                                UrlSecurity.buildAnimeTrailerUrlOrNull(id, "youtube")
                            }
                            if (trailerUrl != null) {
                                openExternalTrailerUrl(context, trailerUrl)
                            }
                        },
                        onShare = {
                            val shareLink = details.imdbId?.takeIf { it.startsWith("tt") }?.let {
                                "https://www.imdb.com/title/$it/"
                            }
                            launchShareTitleIntent(
                                context = context,
                                title = details.item.title,
                                year = details.item.year,
                                deepLinkUrl = shareLink,
                            )
                        },
                        onOpenRateSheet = { showRateSheet = true },
                        onOpenLanguageSheet = { showLanguageSheet = true },
                        onDownloadMovie = { viewModel.requestMovieDownload() },
                        onDownloadEpisode = { ep -> viewModel.requestEpisodeDownload(ep) },
                        onOpenSimilar = onOpenSimilar,
                    )
                }
            }
        }
    }

    val activeTitle = currentDetails?.item?.title
    if (showRateSheet && activeTitle != null) {
        RateTitleModalSheet(
            title = activeTitle,
            selectedReaction = state.selectedReaction,
            onToggleReaction = { viewModel.toggleReaction(it) },
            onDismiss = { showRateSheet = false },
        )
    }

    DownloadPickerBottomSheet(
        sheetState = state.downloadSheetState,
        onDismiss = { viewModel.dismissDownloadSheet() },
        onConfirmDownload = { spec -> viewModel.confirmDownload(spec) },
    )

    if (showLanguageSheet) {
        DetailsLanguagePickerSheet(
            selectedAudio = state.preferredAudioLanguage,
            selectedSubtitle = state.preferredSubtitleLanguage,
            onSelectAudio = { viewModel.setPreferredAudioLanguage(it) },
            onSelectSubtitle = { viewModel.setPreferredSubtitleLanguage(it) },
            onDismiss = { showLanguageSheet = false },
        )
    }
}

@Composable
private fun DetailsContent(
    details: MediaDetails,
    isInWatchlist: Boolean,
    selectedSeasonNumber: Int,
    seasonEpisodes: List<TvEpisode>,
    isLoadingSeason: Boolean,
    episodeProgress: Map<Pair<Int, Int>, TvEpisodeProgress>,
    moviePositionMs: Long,
    movieDurationMs: Long,
    preferredAudioLanguage: AudioLanguagePreference,
    preferredSubtitleLanguage: SubtitleLanguagePreference,
    movieDownload: OfflineDownloadItem?,
    episodeDownloads: Map<Pair<Int, Int>, OfflineDownloadItem>,
    isPreparingDownload: Boolean,
    selectedReaction: ContentReactionType?,
    onBack: () -> Unit,
    onPlay: (MediaItem) -> Unit,
    onPlayEpisode: (MediaItem, TvEpisode) -> Unit,
    onToggleWatchlist: () -> Unit,
    onSelectSeason: (Int) -> Unit,
    onWatchTrailer: () -> Unit,
    onShare: () -> Unit,
    onOpenRateSheet: () -> Unit,
    onOpenLanguageSheet: () -> Unit,
    onDownloadMovie: () -> Unit,
    onDownloadEpisode: (TvEpisode) -> Unit,
    onOpenSimilar: (MediaItem) -> Unit,
) {
    val item = details.item
    val primaryCta = remember(item, episodeProgress, details.seasons, seasonEpisodes, moviePositionMs, movieDurationMs) {
        when {
            item.source.isLive -> PrimaryPlayCta(label = "Watch Live")
            item.source.isSeries -> PlaybackProgressCtaHelper.computeSeriesCta(
                episodeProgress = episodeProgress,
                seasons = details.seasons,
                loadedSeasonEpisodes = seasonEpisodes,
            )
            else -> {
                val effectiveDurationMs = movieDurationMs.takeIf { it > 0L }
                    ?: item.durationSeconds?.takeIf { it > 0L }?.times(1000L)
                    ?: 0L
                PlaybackProgressCtaHelper.computeMovieCta(
                    positionMs = moviePositionMs,
                    durationMs = effectiveDurationMs,
                )
            }
        }
    }

    val effectiveRating = remember(details.ratings, item.rating) {
        val score = details.ratings?.imdbRating ?: item.rating
        score?.takeIf { it > 0.0 }?.let { String.format(Locale.US, "%.1f", it) }
    }

    val runtimeOrSeasonsText = remember(details, item) {
        when {
            item.source.isSeries -> {
                val count = details.numberOfSeasons ?: details.seasons.size
                when {
                    count > 1 -> "$count Seasons"
                    count == 1 -> "1 Season"
                    else -> null
                }
            }
            item.source.isLive -> details.channelCategory?.takeIf { it.isNotBlank() } ?: "Live TV"
            else -> item.durationSeconds?.takeIf { it > 0L }?.let(::formatMovieRuntime)
        }
    }

    val audioQualityBadges = remember(item, preferredAudioLanguage) {
        if (item.source.isLive) {
            listOf("LIVE", "HD")
        } else {
            val langBadge = buildAudioLanguagesLabel(item.originalLanguage, preferredAudioLanguage)
            buildList {
                add(langBadge)
                if (item.source.isSeries) {
                    add("SUB / DUB")
                }
                add("1080p")
            }
        }
    }

    val availabilitySummary = remember(item, details, preferredAudioLanguage) {
        when {
            item.source.isLive -> listOfNotNull(
                details.channelCountry?.takeIf { it.isNotBlank() },
                details.channelCategory?.takeIf { it.isNotBlank() },
                "Live HD Stream",
            ).joinToString(" • ")

            item.source.isSeries -> {
                val seasonCount = details.numberOfSeasons ?: details.seasons.size
                val seasonRange = when {
                    seasonCount > 1 -> "Seasons 1–$seasonCount"
                    seasonCount == 1 -> "Season 1"
                    else -> "TV Series"
                }
                val langs = buildAudioLanguagesCommaList(item.originalLanguage, preferredAudioLanguage)
                "$seasonRange • $langs • 720p | 1080p"
            }

            else -> {
                val langs = buildAudioLanguagesCommaList(item.originalLanguage, preferredAudioLanguage)
                "Full Movie • $langs • 720p | 1080p"
            }
        }
    }

    val castLine = remember(details.cast) {
        val names = details.cast.mapNotNull { it.name.trim().takeIf { n -> n.isNotEmpty() } }.take(5)
        if (names.isNotEmpty()) "Cast: ${names.joinToString(", ")}" else null
    }

    val targetDownloadEpisode = remember(primaryCta, seasonEpisodes, selectedSeasonNumber) {
        val s = primaryCta.targetSeason ?: selectedSeasonNumber
        val e = primaryCta.targetEpisode ?: 1
        seasonEpisodes.firstOrNull { it.seasonNumber == s && it.episodeNumber == e }
            ?: seasonEpisodes.firstOrNull()
            ?: TvEpisode(seasonNumber = s, episodeNumber = e, title = "Episode $e")
    }

    val activeDownloadItem = if (item.source.isSeries) {
        episodeDownloads[targetDownloadEpisode.seasonNumber to targetDownloadEpisode.episodeNumber]
    } else {
        movieDownload
    }

    val isDownloading = isPreparingDownload ||
        activeDownloadItem?.status == DownloadStatus.DOWNLOADING ||
        activeDownloadItem?.status == DownloadStatus.QUEUED
    val isDownloaded = activeDownloadItem?.status == DownloadStatus.COMPLETED
    val downloadButtonLabel = when {
        item.source.isLive -> null
        isPreparingDownload -> stringResource(R.string.download_resolving_stream)
        isDownloaded -> stringResource(R.string.download_downloaded)
        isDownloading -> {
            val pct = ((activeDownloadItem?.progressFraction ?: 0f) * 100f).toInt()
            if (pct > 0) "Downloading $pct%" else stringResource(R.string.download_downloading)
        }
        item.source.isSeries -> "Download S${targetDownloadEpisode.seasonNumber} E${targetDownloadEpisode.episodeNumber}"
        else -> stringResource(R.string.download_action)
    }

    val hasTrailer = remember(details.trailerYoutubeId) {
        !details.trailerYoutubeId.isNullOrBlank() &&
            UrlSecurity.buildAnimeTrailerUrlOrNull(details.trailerYoutubeId, "youtube") != null
    }

    val similarPosters = remember(details.similar) {
        details.similar.map { sim ->
            MoreLikeThisPoster(
                id = sim.mediaKey,
                title = sim.title,
                posterUrl = sim.posterUrl ?: sim.backdropUrl,
                ratingText = sim.rating?.takeIf { it > 0.0 }?.let { String.format(Locale.US, "%.1f", it) },
                subtitleText = sim.year,
            )
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 840.dp)
            .navigationBarsPadding()
            .testTag("details_content_list"),
        contentPadding = PaddingValues(bottom = 44.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1 & 2. Hero Backdrop + Floating Top Controls + Poster + Official Title Logo + Metadata
        item(key = "details_hero") {
            DetailsHeroBackdropHeader(
                title = item.title,
                backdropUrl = item.backdropUrl,
                posterUrl = item.posterUrl,
                logoUrl = details.logoUrl,
                year = item.year,
                ratingText = effectiveRating,
                runtimeOrSeasonsText = runtimeOrSeasonsText,
                ageRating = details.ageRating,
                genres = details.genres,
                audioQualityBadges = audioQualityBadges,
                isInWatchlist = isInWatchlist,
                backButtonTestTag = "details_back_button",
                onBack = onBack,
                onToggleWatchlist = onToggleWatchlist,
                onShare = onShare,
            )
        }

        // 3. Streamlined Action Block (Full-width gradient Play CTA, outlined Download, 4-icon bar)
        item(key = "details_actions") {
            DetailsStreamlinedActionBlock(
                playLabel = primaryCta.label,
                playProgressFraction = primaryCta.progressFraction,
                onPlayClick = {
                    if (item.source.isSeries) {
                        val targetSeason = primaryCta.targetSeason ?: selectedSeasonNumber
                        val targetEpisode = primaryCta.targetEpisode ?: 1
                        val matchedEpisode = seasonEpisodes.firstOrNull {
                            it.seasonNumber == targetSeason && it.episodeNumber == targetEpisode
                        } ?: TvEpisode(
                            seasonNumber = targetSeason,
                            episodeNumber = targetEpisode,
                            title = "Episode $targetEpisode",
                        )
                        onPlayEpisode(item, matchedEpisode)
                    } else {
                        onPlay(item)
                    }
                },
                downloadLabel = downloadButtonLabel,
                isDownloadInProgress = isDownloading,
                isDownloaded = isDownloaded,
                onDownloadClick = if (item.source.isLive) {
                    null
                } else {
                    {
                        if (item.source.isSeries) {
                            onDownloadEpisode(targetDownloadEpisode)
                        } else {
                            onDownloadMovie()
                        }
                    }
                },
                isInWatchlist = isInWatchlist,
                watchlistButtonTestTag = "details_watchlist_button",
                onToggleWatchlist = onToggleWatchlist,
                showTrailer = hasTrailer,
                trailerButtonTestTag = "details_trailer_button",
                onWatchTrailer = onWatchTrailer,
                onShare = onShare,
                selectedReaction = selectedReaction,
                onOpenRateSheet = onOpenRateSheet,
            )
        }

        // 4. Availability Summary, 3-line Expandable Synopsis & Single-line Cast
        item(key = "details_synopsis_cast") {
            DetailsAvailabilitySynopsisCastBlock(
                availabilitySummary = availabilitySummary,
                synopsis = item.overview,
                castOrStudioLine = castLine,
            )
        }

        // Optional upcoming episode countdown banner for airing TV series
        if (details.upcomingEpisode != null) {
            item(key = "details_upcoming_episode") {
                UpcomingEpisodeBanner(upcoming = details.upcomingEpisode)
            }
        }

        // 5. TV Seasons & Rich 16:9 Episode Cards
        if (item.source.isSeries && (details.seasons.isNotEmpty() || seasonEpisodes.isNotEmpty())) {
            item(key = "details_tv_seasons") {
                TvSeasonsAndEpisodesSection(
                    seasons = details.seasons,
                    selectedSeasonNumber = selectedSeasonNumber,
                    episodes = seasonEpisodes,
                    isLoadingSeason = isLoadingSeason,
                    episodeProgress = episodeProgress,
                    episodeDownloads = episodeDownloads,
                    preferredAudioLanguage = preferredAudioLanguage,
                    fallbackBackdropUrl = item.backdropUrl ?: item.posterUrl,
                    onSelectSeason = onSelectSeason,
                    onOpenLanguageSheet = onOpenLanguageSheet,
                    onPlayEpisode = { episode -> onPlayEpisode(item, episode) },
                    onDownloadEpisode = onDownloadEpisode,
                )
            }
        }

        // Franchise Collection (Movies belonging to a series/saga)
        if (details.franchiseCollection != null && details.franchiseCollection.parts.isNotEmpty()) {
            item(key = "details_franchise") {
                FranchiseCollectionSection(
                    collection = details.franchiseCollection,
                    currentMovieId = item.exactId,
                    onSelectPart = onOpenSimilar,
                )
            }
        }

        // 6. "More Like This" Horizontal Poster Carousel
        if (similarPosters.isNotEmpty()) {
            item(key = "details_similar_carousel") {
                MoreLikeThisCarousel(
                    posters = similarPosters,
                    onSelectPoster = { clicked ->
                        details.similar.firstOrNull { it.mediaKey == clicked.id }?.let(onOpenSimilar)
                    },
                    sectionTestTag = "details_similar",
                )
            }
        }
    }
}

private fun buildAudioLanguagesLabel(
    originalLanguage: String?,
    preferredAudio: AudioLanguagePreference,
): String {
    val langs = linkedSetOf<String>()
    if (preferredAudio != AudioLanguagePreference.AUTO) {
        langs.add(preferredAudio.label)
    }
    langs.add("Hindi")
    langs.add("English")
    mapIsoToDisplayLanguage(originalLanguage)?.let { langs.add(it) }
    return langs.take(3).joinToString(" + ")
}

private fun buildAudioLanguagesCommaList(
    originalLanguage: String?,
    preferredAudio: AudioLanguagePreference,
): String {
    val langs = linkedSetOf<String>()
    if (preferredAudio != AudioLanguagePreference.AUTO) {
        langs.add(preferredAudio.label)
    }
    langs.add("Hindi")
    langs.add("English")
    mapIsoToDisplayLanguage(originalLanguage)?.let { langs.add(it) }
    return langs.take(3).joinToString(", ")
}

private fun mapIsoToDisplayLanguage(code: String?): String? = when (code?.trim()?.lowercase(Locale.US)) {
    "hi", "hin", "hindi" -> "Hindi"
    "en", "eng", "english" -> "English"
    "ja", "jpn", "japanese" -> "Japanese"
    "ko", "kor", "korean" -> "Korean"
    "ta", "tam", "tamil" -> "Tamil"
    "te", "tel", "telugu" -> "Telugu"
    "ml", "mal", "malayalam" -> "Malayalam"
    "kn", "kan", "kannada" -> "Kannada"
    "es", "spa", "spanish" -> "Spanish"
    "fr", "fre", "french" -> "French"
    else -> null
}

@Composable
private fun FranchiseCollectionSection(
    collection: FranchiseCollection,
    currentMovieId: String,
    onSelectPart: (MediaItem) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("details_franchise_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                color = DetailsPillSurface,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, Color(0x33C084FC)),
            ) {
                Text(
                    text = stringResource(R.string.details_franchise_badge),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    ),
                    color = Color(0xFFD8B4FE),
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            Text(
                text = collection.name,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(collection.parts, key = { "franchise_${it.mediaKey}" }) { part ->
                val isCurrent = part.exactId == currentMovieId
                Column(
                    modifier = Modifier
                        .width(108.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !isCurrent, role = Role.Button) { onSelectPart(part) }
                        .testTag("franchise_part_${part.exactId}"),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = DetailsCardSurface,
                        border = BorderStroke(
                            width = if (isCurrent) 2.dp else 1.dp,
                            color = if (isCurrent) Color(0xFFC026D3) else Color(0x1EFFFFFF),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(158.dp),
                    ) {
                        AsyncImage(
                            model = part.posterUrl ?: part.backdropUrl,
                            contentDescription = part.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Text(
                        text = part.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isCurrent) Color(0xFFD8B4FE) else Color(0xFFE2E8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailsErrorView(
    error: FriendlyError,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("friendly_error_banner"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(error.messageRes),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED)),
                modifier = Modifier.testTag("error_retry_button"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_retry))
            }
            Button(
                onClick = onBack,
                colors = ButtonDefaults.buttonColors(containerColor = DetailsCardSurface),
                modifier = Modifier.testTag("details_error_back_button"),
            ) {
                Text(stringResource(R.string.details_back_cd))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailsLanguagePickerSheet(
    selectedAudio: AudioLanguagePreference,
    selectedSubtitle: SubtitleLanguagePreference,
    onSelectAudio: (AudioLanguagePreference) -> Unit,
    onSelectSubtitle: (SubtitleLanguagePreference) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141628),
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        modifier = Modifier.testTag("details_language_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.details_language_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.settings_audio_language_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = DetailsSecondaryText,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(AudioLanguagePreference.entries, key = { "audio_${it.name}" }) { lang ->
                        FilterChip(
                            selected = lang == selectedAudio,
                            onClick = { onSelectAudio(lang) },
                            label = { Text(lang.label) },
                            modifier = Modifier.testTag("details_audio_pref_${lang.name}"),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.settings_subtitle_language_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = DetailsSecondaryText,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(SubtitleLanguagePreference.entries, key = { "sub_${it.name}" }) { lang ->
                        FilterChip(
                            selected = lang == selectedSubtitle,
                            onClick = { onSelectSubtitle(lang) },
                            label = { Text(lang.label) },
                            modifier = Modifier.testTag("details_subtitle_pref_${lang.name}"),
                        )
                    }
                }
            }
        }
    }
}

private fun formatMovieRuntime(durationSeconds: Long): String {
    val totalMinutes = (durationSeconds / 60L).coerceAtLeast(1L)
    val hours = totalMinutes / 60L
    val mins = totalMinutes % 60L
    return when {
        hours > 0L && mins > 0L -> "${hours}h ${mins}m"
        hours > 0L -> "${hours}h"
        else -> "${mins}m"
    }
}

private fun openExternalTrailerUrl(context: Context, rawUrl: String) {
    val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
