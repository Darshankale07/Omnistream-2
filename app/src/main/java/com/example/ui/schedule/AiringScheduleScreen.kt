package com.example.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.core.ScheduleTimeFormatter
import com.example.data.repository.AiringScheduleRepository
import com.example.data.repository.LibraryRepository
import com.example.domain.model.AnimeAiringScheduleEntry
import com.example.domain.model.TvUpcomingEpisode
import com.example.ui.components.MidnightGlassSurface
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.ShimmerBox
import com.example.ui.components.pressScaleClickable
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.GlassSpecularBorderBrush
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class AiringScheduleScreenState(
    val selectedDayIndex: Int = ScheduleTimeFormatter.istDayOfWeekIndex(System.currentTimeMillis()),
    val animeEntries: List<AnimeAiringScheduleEntry> = emptyList(),
    val trackedTvCountdowns: List<TvUpcomingEpisode> = emptyList(),
    val allUpcomingTv: List<TvUpcomingEpisode> = emptyList(),
    val isLoading: Boolean = true,
)

class AiringScheduleViewModel(
    private val airingScheduleRepository: AiringScheduleRepository,
    private val libraryRepository: LibraryRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AiringScheduleScreenState())
    val uiState: StateFlow<AiringScheduleScreenState> = _uiState.asStateFlow()

    init {
        refresh(forceRefresh = false)
    }

    fun selectDay(dayIndex: Int) {
        _uiState.update { it.copy(selectedDayIndex = dayIndex.coerceIn(0, 6)) }
    }

    fun refresh(forceRefresh: Boolean = true) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val anime = runCatching {
                    airingScheduleRepository.getAnime7DaySchedule(forceRefresh = forceRefresh)
                }.getOrDefault(emptyList())
                val tvSchedule = runCatching {
                    airingScheduleRepository.getUpcomingTvSchedule(forceRefresh = forceRefresh)
                }.getOrDefault(emptyList())
                val trackedTitles = runCatching {
                    libraryRepository.mediaCollection.first()
                        .filter { it.source.isSeries }
                        .map { normalizeKey(it.title) }
                        .toSet()
                }.getOrDefault(emptySet())
                val trackedCountdowns = tvSchedule.filter { ep ->
                    normalizeKey(ep.showTitle) in trackedTitles
                }
                _uiState.update {
                    it.copy(
                        animeEntries = anime,
                        trackedTvCountdowns = trackedCountdowns,
                        allUpcomingTv = tvSchedule.take(12),
                        isLoading = false,
                    )
                }
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun normalizeKey(raw: String): String =
        raw.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

    class Factory(
        private val airingScheduleRepository: AiringScheduleRepository,
        private val libraryRepository: LibraryRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AiringScheduleViewModel(airingScheduleRepository, libraryRepository) as T
    }
}

@Composable
fun AiringScheduleScreen(
    viewModel: AiringScheduleViewModel,
    onBack: () -> Unit,
    onOpenAnimeDetail: (Int) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val todayIndex = remember { ScheduleTimeFormatter.istDayOfWeekIndex(System.currentTimeMillis()) }
    val animeByDay = remember(state.animeEntries) {
        state.animeEntries.groupBy { entry ->
            ScheduleTimeFormatter.istDayOfWeekIndex(entry.airingAtEpochSeconds * 1000L)
        }
    }
    val dayEntries = remember(animeByDay, state.selectedDayIndex) {
        animeByDay[state.selectedDayIndex].orEmpty().sortedBy { it.airingAtEpochSeconds }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .testTag("airing_schedule_screen"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("airing_schedule_back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.details_back_cd),
                    tint = TextPrimary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.airing_schedule_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                )
                Text(
                    text = "7-Day Rolling Calendar • IST (Asia/Kolkata)",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
            IconButton(
                onClick = { viewModel.refresh(forceRefresh = true) },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("airing_schedule_refresh"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Refresh airing schedule",
                    tint = BrandElectricBlue,
                )
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("airing_schedule_day_pills"),
        ) {
            items(ScheduleTimeFormatter.DAY_LABELS.size, key = { "ist_day_$it" }) { idx ->
                val selected = state.selectedDayIndex == idx
                val isToday = idx == todayIndex
                val label = if (isToday) "${ScheduleTimeFormatter.DAY_LABELS[idx]} • Today" else ScheduleTimeFormatter.DAY_LABELS[idx]
                val shape = RoundedCornerShape(999.dp)
                Box(
                    modifier = Modifier
                        .clip(shape)
                        .then(
                            if (selected) {
                                Modifier.background(BrandPrimaryBrush)
                            } else {
                                Modifier
                                    .background(Color(0xD9121423))
                                    .border(1.dp, GlassSpecularBorderBrush, shape)
                            },
                        )
                        .pressScaleClickable(role = Role.Tab) { viewModel.selectDay(idx) }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                        .testTag("airing_day_tab_$idx"),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) Color.White else TextSecondary,
                    )
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            val tvList = state.trackedTvCountdowns.ifEmpty { state.allUpcomingTv }
            if (tvList.isNotEmpty()) {
                item(key = "tv_countdowns_header") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = OmniIcons.TvSeries,
                            contentDescription = null,
                            tint = BrandElectricBlue,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (state.trackedTvCountdowns.isNotEmpty()) {
                                stringResource(R.string.airing_schedule_tv_section)
                            } else {
                                "Upcoming TV Episodes"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                        )
                    }
                }
                item(key = "tv_countdowns_row") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(tvList, key = { "tv_up_${it.showTitle}_${it.seasonNumber}_${it.episodeNumber}" }) { tv ->
                            MidnightGlassSurface(
                                modifier = Modifier.width(230.dp),
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        text = tv.showTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "S${tv.seasonNumber} E${tv.episodeNumber} • ${tv.episodeTitle}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Surface(
                                        color = BrandElectricBlue.copy(alpha = 0.18f),
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Text(
                                            text = ScheduleTimeFormatter.formatCountdown(
                                                targetEpochSeconds = tv.airEpochSeconds,
                                                fallbackAirDate = tv.airDate,
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFBFDBFE),
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "anime_schedule_header") {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = OmniIcons.AnimeSpark,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.airing_schedule_anime_section),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                    )
                }
            }

            if (state.isLoading && dayEntries.isEmpty()) {
                items(5, key = { "sched_skel_$it" }) {
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(84.dp),
                        cornerRadius = 16.dp,
                    )
                }
            } else if (dayEntries.isEmpty()) {
                item(key = "anime_schedule_empty") {
                    MidnightGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.anime_schedule_empty_day),
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            } else {
                items(dayEntries, key = { "ist_anime_${it.anilistId}_${it.episodeNumber}" }) { entry ->
                    MidnightGlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressScaleClickable { onOpenAnimeDetail(entry.anilistId) }
                            .testTag("airing_entry_${entry.anilistId}"),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            PixelSizedImage(
                                url = entry.coverImageUrl,
                                contentDescription = entry.title,
                                width = 54.dp,
                                height = 74.dp,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = entry.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Episode ${entry.episodeNumber} • ${ScheduleTimeFormatter.formatIstAirTime(entry.airingAtEpochSeconds)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = BrandElectricBlue,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = ScheduleTimeFormatter.formatCountdown(
                                        targetEpochSeconds = entry.airingAtEpochSeconds,
                                        fallbackAirDate = null,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "schedule_bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}
