package com.example.anime.ui.detail

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeSeasonLink
import com.example.core.UrlSecurity
import com.example.data.download.DownloadStatus
import com.example.domain.model.PlaybackProgressCtaHelper
import com.example.ui.details.DetailsAvailabilitySynopsisCastBlock
import com.example.ui.details.DetailsCanvasDark
import com.example.ui.details.DetailsCardSurface
import com.example.ui.details.DetailsHeroBackdropHeader
import com.example.ui.details.DetailsPillSurface
import com.example.ui.details.DetailsPurplePinkGradient
import com.example.ui.details.DetailsSecondaryText
import com.example.ui.details.DetailsStreamlinedActionBlock
import com.example.ui.details.GradientSeasonSelectorRow
import com.example.ui.details.MoreLikeThisCarousel
import com.example.ui.details.MoreLikeThisPoster
import com.example.ui.details.RateTitleModalSheet
import com.example.ui.details.RichEpisodeCard
import com.example.ui.details.SeasonPillItem
import com.example.ui.details.launchShareTitleIntent
import com.example.ui.download.DownloadPickerBottomSheet
import com.example.ui.download.DownloadSheetUiState
import java.util.Locale

private const val ANIME_EPISODES_PAGE_SIZE = 100

internal fun computeAnimeEpisodeRangePageSize(totalEpisodes: Int): Int =
    if (totalEpisodes > ANIME_EPISODES_PAGE_SIZE) ANIME_EPISODES_PAGE_SIZE else totalEpisodes.coerceAtLeast(1)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnimeDetailScreen(
    viewModel: AnimeDetailViewModel,
    onBack: () -> Unit,
    onPlayEpisode: (anilistId: Int, episode: AnimeEpisode, audioTrack: AnimeAudioTrack, animeTitle: String) -> Unit = { _, _, _, _ -> },
    onSelectSeason: (targetAnilistId: Int) -> Unit = {},
    onOpenRecommendedAnime: (targetAnilistId: Int) -> Unit = onSelectSeason,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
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
            when {
                state.isLoadingDetails -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Color(0xFFC084FC))
                    }
                }

                state.item == null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        val msg = when (state.detailError) {
                            AnimeErrorReason.RATE_LIMITED ->
                                stringResource(R.string.anime_rate_limit_cached, state.rateLimitNoticeSeconds ?: 60)
                            AnimeErrorReason.NOT_FOUND -> stringResource(R.string.search_no_results)
                            else -> stringResource(R.string.error_network_friendly)
                        }
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = { viewModel.loadDetails(forceRefresh = true) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED)),
                                modifier = Modifier.testTag("anime_detail_retry_button"),
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_retry))
                            }
                            Button(
                                onClick = onBack,
                                colors = ButtonDefaults.buttonColors(containerColor = DetailsCardSurface),
                                modifier = Modifier.testTag("anime_detail_error_back_button"),
                            ) {
                                Text(stringResource(R.string.details_back_cd))
                            }
                        }
                    }
                }

                else -> {
                    val item = state.item ?: return@Box
                    val trailerUrl = remember(item.trailerYoutubeId, item.trailerSite) {
                        UrlSecurity.buildAnimeTrailerUrlOrNull(item.trailerYoutubeId, item.trailerSite)
                    }
                    val allChips = remember(item.genres, item.tags) {
                        (item.genres + item.tags).distinct().take(10)
                    }

                    val primaryCta = remember(state.episodeProgress, item.episodeCount, state.episodes) {
                        PlaybackProgressCtaHelper.computeAnimeCta(
                            episodeProgress = state.episodeProgress,
                            totalEpisodes = item.episodeCount ?: item.airedEpisodeCount,
                            availableEpisodeNumbers = state.episodes.map { it.number },
                        )
                    }
                    val targetEpisodeNumber = primaryCta.targetEpisode ?: 1
                    val primaryEpisodeToPlay = remember(state.episodes, targetEpisodeNumber, item) {
                        state.episodes.firstOrNull { it.number == targetEpisodeNumber }
                            ?: state.episodes.firstOrNull()
                            ?: AnimeEpisode(
                                episodeId = "hianime-$targetEpisodeNumber",
                                number = targetEpisodeNumber,
                                title = "Episode $targetEpisodeNumber",
                                thumbnailUrl = item.bannerImageUrl ?: item.coverImageUrl,
                            )
                    }

                    val downloadsByEpisode = remember(state.downloads) {
                        state.downloads
                            .filter { it.episode != null }
                            .associateBy { it.episode ?: 1 }
                    }
                    val primaryDownloadItem = downloadsByEpisode[primaryEpisodeToPlay.number]
                    val isPreparingDownload = state.downloadSheetState is DownloadSheetUiState.Resolving
                    val isPrimaryDownloading = isPreparingDownload ||
                        primaryDownloadItem?.status == DownloadStatus.DOWNLOADING ||
                        primaryDownloadItem?.status == DownloadStatus.QUEUED
                    val isPrimaryDownloaded = primaryDownloadItem?.status == DownloadStatus.COMPLETED
                    val downloadButtonLabel = when {
                        isPreparingDownload -> stringResource(R.string.download_resolving_stream)
                        isPrimaryDownloaded -> stringResource(R.string.download_downloaded)
                        isPrimaryDownloading -> {
                            val pct = ((primaryDownloadItem?.progressFraction ?: 0f) * 100f).toInt()
                            if (pct > 0) "Downloading $pct%" else stringResource(R.string.download_downloading)
                        }
                        else -> "Download Ep ${primaryEpisodeToPlay.number}"
                    }

                    val ratingText = remember(item.averageScore) {
                        item.averageScore?.takeIf { it > 0 }?.let {
                            String.format(Locale.US, "%.1f", it / 10.0)
                        }
                    }

                    val seasonsCount = item.relatedSeasons.size.coerceAtLeast(1)
                    val runtimeOrSeasonsText = remember(item, seasonsCount) {
                        when {
                            seasonsCount > 1 -> "$seasonsCount Seasons"
                            (item.episodeCount ?: item.airedEpisodeCount ?: 0) > 1 ->
                                "${item.episodeCount ?: item.airedEpisodeCount} Eps"
                            item.durationMinutes != null -> "${item.durationMinutes} min"
                            else -> item.format?.replace('_', ' ')
                        }
                    }

                    val hasAnyHindi = remember(item.hasHindiDub, state.episodes) {
                        item.hasHindiDub || state.episodes.any { it.hasHindiDub }
                    }

                    val audioQualityBadges = remember(hasAnyHindi) {
                        buildList {
                            add(if (hasAnyHindi) "Hindi + English + Japanese" else "English + Japanese")
                            add("SUB / DUB")
                            add("1080p")
                        }
                    }

                    val availabilitySummary = remember(seasonsCount, hasAnyHindi, item.episodeCount) {
                        val seasonPart = if (seasonsCount > 1) "Seasons 1–$seasonsCount" else "Season 1"
                        val langs = if (hasAnyHindi) "Hindi, English, Japanese" else "Japanese, English"
                        "$seasonPart • $langs • 720p | 1080p"
                    }

                    val studioLine = remember(item.studio, item.format) {
                        item.studio?.takeIf { it.isNotBlank() }?.let { "Studio: $it" }
                    }

                    val seasonPills = remember(item.relatedSeasons, item.anilistId) {
                        if (item.relatedSeasons.size > 1) {
                            item.relatedSeasons.map { season ->
                                SeasonPillItem(
                                    id = "anime_season_${season.anilistId}",
                                    label = season.seasonLabel,
                                    selected = season.anilistId == item.anilistId,
                                    testTag = "anime_season_tab_${season.anilistId}",
                                )
                            }
                        } else {
                            listOf(
                                SeasonPillItem(
                                    id = "anime_season_${item.anilistId}",
                                    label = "Season 1",
                                    selected = true,
                                    testTag = "anime_season_tab_${item.anilistId}",
                                ),
                            )
                        }
                    }
                    val activeSeasonLabel = remember(item.relatedSeasons, item.anilistId) {
                        item.relatedSeasons.firstOrNull { it.anilistId == item.anilistId }?.seasonLabel ?: "Season 1"
                    }

                    val episodePages = remember(state.episodes) {
                        if (state.episodes.isEmpty()) {
                            emptyList()
                        } else {
                            val pageSize = computeAnimeEpisodeRangePageSize(state.episodes.size)
                            state.episodes.chunked(pageSize)
                        }
                    }
                    var selectedPageIndex by remember(state.episodes.size, state.selectedAudioTrack) {
                        mutableIntStateOf(0)
                    }
                    val safePageIndex = selectedPageIndex.coerceIn(0, (episodePages.size - 1).coerceAtLeast(0))
                    val visibleEpisodes = episodePages.getOrNull(safePageIndex).orEmpty()

                    val recommendationPosters = remember(item.recommendations) {
                        item.recommendations.map { rec ->
                            MoreLikeThisPoster(
                                id = rec.anilistId.toString(),
                                title = rec.title,
                                posterUrl = rec.coverImageUrl ?: rec.bannerImageUrl,
                                ratingText = rec.averageScore?.takeIf { it > 0 }?.let {
                                    String.format(Locale.US, "%.1f", it / 10.0)
                                },
                                subtitleText = rec.seasonYear?.toString(),
                            )
                        }
                    }

                    val shareHandler: () -> Unit = {
                        launchShareTitleIntent(
                            context = context,
                            title = item.title,
                            year = item.seasonYear?.toString(),
                            deepLinkUrl = "https://anilist.co/anime/${item.anilistId}",
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp)
                            .navigationBarsPadding()
                            .testTag("anime_detail_list"),
                        contentPadding = PaddingValues(bottom = 44.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // 1 & 2. Hero Backdrop + Floating Controls + Poster + Title Logo + 3-row Metadata
                        item(key = "anime_hero") {
                            DetailsHeroBackdropHeader(
                                title = item.title,
                                backdropUrl = item.bannerImageUrl ?: item.coverImageUrl,
                                posterUrl = item.coverImageUrl ?: item.bannerImageUrl,
                                logoUrl = item.logoUrl,
                                year = item.seasonYear?.toString(),
                                ratingText = ratingText,
                                runtimeOrSeasonsText = runtimeOrSeasonsText,
                                ageRating = item.ageRating,
                                genres = (listOf("Anime") + item.genres).distinct(),
                                audioQualityBadges = audioQualityBadges,
                                isInWatchlist = state.isInWatchlist,
                                backButtonTestTag = "anime_detail_back_button",
                                onBack = onBack,
                                onToggleWatchlist = { viewModel.toggleWatchlist() },
                                onShare = shareHandler,
                            )
                        }

                        // Rate-limit notice banner if AniList returned cached fallback
                        if (state.rateLimitNoticeSeconds != null) {
                            item(key = "anime_rate_limit") {
                                Surface(
                                    color = DetailsCardSurface,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, Color(0x33FBBF24)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp),
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.anime_rate_limit_cached,
                                            state.rateLimitNoticeSeconds ?: 60,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFFDE68A),
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                            }
                        }

                        // 3. Streamlined Action Block (Full-width gradient CTA, Download, 4-icon bar)
                        item(key = "anime_actions") {
                            DetailsStreamlinedActionBlock(
                                playLabel = primaryCta.label,
                                playProgressFraction = primaryCta.progressFraction,
                                onPlayClick = {
                                    onPlayEpisode(
                                        item.anilistId,
                                        primaryEpisodeToPlay,
                                        state.selectedAudioTrack,
                                        item.title,
                                    )
                                },
                                downloadLabel = downloadButtonLabel,
                                isDownloadInProgress = isPrimaryDownloading,
                                isDownloaded = isPrimaryDownloaded,
                                onDownloadClick = { viewModel.requestEpisodeDownload(primaryEpisodeToPlay) },
                                isInWatchlist = state.isInWatchlist,
                                watchlistButtonTestTag = "anime_watchlist_toggle_button",
                                onToggleWatchlist = { viewModel.toggleWatchlist() },
                                showTrailer = trailerUrl != null,
                                trailerButtonTestTag = "anime_watch_trailer_button",
                                onWatchTrailer = {
                                    if (trailerUrl != null) {
                                        openAllowedHttpsUrl(context, trailerUrl)
                                    }
                                },
                                onShare = shareHandler,
                                selectedReaction = state.selectedReaction,
                                onOpenRateSheet = { showRateSheet = true },
                            )
                        }

                        // 4. Availability Summary, 3-line Expandable Synopsis & Studio Line
                        item(key = "anime_synopsis_studio") {
                            DetailsAvailabilitySynopsisCastBlock(
                                availabilitySummary = availabilitySummary,
                                synopsis = item.synopsis,
                                castOrStudioLine = studioLine,
                            )
                        }

                        // 5. Season Selector Pills + Episodes Header + SUB/DUB/Hindi Toggle + Range Tabs
                        item(key = "anime_episodes_section") {
                            AnimeSeasonsAndEpisodesHeader(
                                seasonPills = seasonPills,
                                activeSeasonLabel = activeSeasonLabel,
                                totalEpisodeCount = state.episodes.size,
                                episodePages = episodePages,
                                selectedPageIndex = safePageIndex,
                                selectedAudioTrack = state.selectedAudioTrack,
                                isLoadingEpisodes = state.isLoadingEpisodes,
                                onSelectSeason = { pill ->
                                    val targetId = pill.id.removePrefix("anime_season_").toIntOrNull()
                                    if (targetId != null && targetId != item.anilistId) {
                                        onSelectSeason(targetId)
                                    }
                                },
                                onSelectAudioTrack = { viewModel.selectAudioTrack(it) },
                                onSelectPage = { selectedPageIndex = it },
                            )
                        }

                        // Rich 16:9 Episode Cards
                        if (visibleEpisodes.isNotEmpty()) {
                            items(
                                items = visibleEpisodes,
                                key = { ep -> "ep_${state.selectedAudioTrack.name}_${ep.number}_${ep.episodeId}" },
                            ) { episode ->
                                val progress = state.episodeProgress[episode.number]
                                val dlItem = downloadsByEpisode[episode.number]
                                val isWatched = progress?.watched == true
                                val hasPartialProgress = !isWatched &&
                                    progress != null &&
                                    progress.positionMs >= PlaybackProgressCtaHelper.MIN_RESUME_POSITION_MS
                                val progressFrac = if (hasPartialProgress && progress != null) {
                                    if (progress.durationMs > 0L) {
                                        PlaybackProgressCtaHelper.progressFraction(
                                            progress.positionMs,
                                            progress.durationMs,
                                        )
                                    } else {
                                        0.18f
                                    }
                                } else {
                                    0f
                                }
                                val durationMin = item.durationMinutes ?: 24
                                val durationBadge = "${durationMin}m • 1080p"
                                val bottomMeta = buildList {
                                    add("1080p")
                                    if (episode.hasHindiDub || item.hasHindiDub) add("Hindi Dub")
                                    if (episode.hasDub) add("English")
                                    add("Japanese")
                                    if (episode.isFiller) add("Filler")
                                    if (hasPartialProgress && progress != null && progress.durationMs > 0L) {
                                        val minsLeft = PlaybackProgressCtaHelper.remainingMinutes(
                                            progress.positionMs,
                                            progress.durationMs,
                                        )
                                        add("${minsLeft}m left")
                                    }
                                }.joinToString(" • ")

                                val epDesc = remember(episode, item.synopsis) {
                                    if (episode.isFiller) {
                                        "Filler episode • Watch in ${state.selectedAudioTrack.displayLabel}."
                                    } else {
                                        item.synopsis.takeIf { it.isNotBlank() }
                                            ?: "Stream Episode ${episode.number} in HD (${state.selectedAudioTrack.displayLabel})."
                                    }
                                }

                                Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                                    RichEpisodeCard(
                                        episodeNumber = episode.number,
                                        title = episode.title,
                                        description = epDesc,
                                        thumbnailUrl = episode.thumbnailUrl ?: item.bannerImageUrl ?: item.coverImageUrl,
                                        durationBadge = durationBadge,
                                        bottomMetaLine = bottomMeta,
                                        isWatched = isWatched,
                                        progressFraction = progressFrac,
                                        isDownloading = dlItem?.status == DownloadStatus.DOWNLOADING ||
                                            dlItem?.status == DownloadStatus.QUEUED,
                                        isDownloaded = dlItem?.status == DownloadStatus.COMPLETED,
                                        cardTestTag = "anime_episode_item_${episode.number}",
                                        downloadButtonTestTag = "anime_episode_download_${episode.number}",
                                        onPlayClick = {
                                            onPlayEpisode(
                                                item.anilistId,
                                                episode,
                                                state.selectedAudioTrack,
                                                item.title,
                                            )
                                        },
                                        onDownloadClick = { viewModel.requestEpisodeDownload(episode) },
                                    )
                                }
                            }
                        } else if (!state.isLoadingEpisodes) {
                            item(key = "anime_episodes_empty") {
                                Text(
                                    text = stringResource(R.string.details_no_episodes_season),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = DetailsSecondaryText,
                                    modifier = Modifier.padding(horizontal = 18.dp),
                                )
                            }
                        }

                        // 6. "More Like This" Recommendations Carousel
                        if (recommendationPosters.isNotEmpty()) {
                            item(key = "anime_more_like_this") {
                                MoreLikeThisCarousel(
                                    posters = recommendationPosters,
                                    onSelectPoster = { clicked ->
                                        clicked.id.toIntOrNull()?.let(onOpenRecommendedAnime)
                                    },
                                    sectionTestTag = "anime_similar",
                                )
                            }
                        }

                        // Compact subtle Genres & Spoiler-free Tags strip (keeps key "anime_tags" intact)
                        if (allChips.isNotEmpty()) {
                            item(key = "anime_tags") {
                                FlowRow(
                                    modifier = Modifier.padding(horizontal = 18.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    allChips.forEach { tag ->
                                        Surface(
                                            color = DetailsPillSurface,
                                            shape = RoundedCornerShape(999.dp),
                                            border = BorderStroke(1.dp, Color(0x1EFFFFFF)),
                                        ) {
                                            Text(
                                                text = tag,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = DetailsSecondaryText,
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

    val activeTitle = state.item?.title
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
}

@Composable
private fun AnimeSeasonsAndEpisodesHeader(
    seasonPills: List<SeasonPillItem>,
    activeSeasonLabel: String,
    totalEpisodeCount: Int,
    episodePages: List<List<AnimeEpisode>>,
    selectedPageIndex: Int,
    selectedAudioTrack: AnimeAudioTrack,
    isLoadingEpisodes: Boolean,
    onSelectSeason: (SeasonPillItem) -> Unit,
    onSelectAudioTrack: (AnimeAudioTrack) -> Unit,
    onSelectPage: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("anime_episodes_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Horizontal scrollable gradient Season selector pills
        GradientSeasonSelectorRow(
            seasons = seasonPills,
            onSelect = onSelectSeason,
            modifier = Modifier.testTag("anime_season_selector_section"),
        )

        // Episodes Season X header on left + compact SUB / DUB / Hindi toggle on right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (totalEpisodeCount > 0) {
                    "Episodes $activeSeasonLabel ($totalEpisodeCount)"
                } else {
                    "Episodes $activeSeasonLabel"
                },
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Spacer(modifier = Modifier.width(8.dp))

            // Compact SUB / DUB / Hindi segmented toggle
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(DetailsPillSurface)
                    .border(1.dp, Color(0x26FFFFFF), RoundedCornerShape(999.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AnimeCompactAudioPill(
                    label = stringResource(R.string.anime_audio_sub),
                    selected = selectedAudioTrack == AnimeAudioTrack.SUB,
                    onClick = { onSelectAudioTrack(AnimeAudioTrack.SUB) },
                    modifier = Modifier.testTag("anime_audio_sub"),
                )
                AnimeCompactAudioPill(
                    label = stringResource(R.string.anime_audio_dub),
                    selected = selectedAudioTrack == AnimeAudioTrack.DUB,
                    onClick = { onSelectAudioTrack(AnimeAudioTrack.DUB) },
                    modifier = Modifier.testTag("anime_audio_dub"),
                )
                AnimeCompactAudioPill(
                    label = "Hindi",
                    selected = selectedAudioTrack == AnimeAudioTrack.HINDI,
                    onClick = { onSelectAudioTrack(AnimeAudioTrack.HINDI) },
                    modifier = Modifier.testTag("anime_audio_hindi"),
                )
            }
        }

        if (isLoadingEpisodes) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = Color(0xFFC026D3),
                trackColor = DetailsPillSurface,
            )
        }

        // Fast range tabs for 100+ episode series (1-100, 101-200, etc.)
        if (episodePages.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(episodePages) { index, page ->
                    val firstNum = page.firstOrNull()?.number ?: 1
                    val lastNum = page.lastOrNull()?.number ?: firstNum
                    FilterChip(
                        selected = index == selectedPageIndex,
                        onClick = { onSelectPage(index) },
                        label = { Text("$firstNum–$lastNum") },
                        modifier = Modifier.testTag("anime_episode_range_$index"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnimeCompactAudioPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 36.dp)
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(DetailsPurplePinkGradient)
                } else {
                    Modifier.background(Color.Transparent)
                },
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (selected) Color.White else DetailsSecondaryText,
            maxLines = 1,
        )
    }
}

private fun openAllowedHttpsUrl(context: Context, rawUrl: String): Boolean {
    val safeUrl = UrlSecurity.sanitizeAnimeStreamingUrlOrNull(rawUrl) ?: return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
