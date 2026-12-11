package com.example.ui.livetv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.CatalogRepository
import com.example.data.repository.RepoResult
import com.example.domain.model.HomeSection
import com.example.domain.model.MediaItem
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.resolver.PlaybackResolver
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Calendar

enum class LiveCategoryTab(val label: String) {
    ALL("All"),
    NEWS("News"),
    ENTERTAINMENT("Entertainment"),
    SPORTS("Sports"),
    MOVIES("Movies"),
    MUSIC("Music"),
    LIVE_RADIO_LOFI("Live Radio & Lo-Fi"),
}

data class EpgChannelEntry(
    val id: String,
    val channelNumber: Int,
    val name: String,
    val category: LiveCategoryTab,
    val logoUrl: String?,
    val currentProgramTitle: String,
    val nextProgramTitle: String,
    val programProgress: Float,
    val isRadio: Boolean,
    val mediaItem: MediaItem? = null,
    val directStreamUrl: String? = null,
    val subtitle: String = "",
)

data class LiveTvEpgUiState(
    val selectedCategory: LiveCategoryTab = LiveCategoryTab.ALL,
    val allEntries: List<EpgChannelEntry> = emptyList(),
    val activeEntry: EpgChannelEntry? = null,
    val activeStreamUrl: String? = null,
    val isResolvingPreview: Boolean = false,
    val isLoading: Boolean = true,
    val isMuted: Boolean = false,
    val previewErrorMessage: String? = null,
) {
    val visibleEntries: List<EpgChannelEntry>
        get() = if (selectedCategory == LiveCategoryTab.ALL) {
            allEntries
        } else {
            allEntries.filter { it.category == selectedCategory }
        }
}

class LiveTvEpgViewModel(
    private val catalogRepository: CatalogRepository,
    private val playbackResolver: PlaybackResolver,
    private val radioBrowserRepository: RadioBrowserRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(LiveTvEpgUiState())
    val uiState: StateFlow<LiveTvEpgUiState> = _uiState.asStateFlow()

    private var resolveJob: Job? = null

    init {
        loadGuide()
    }

    fun loadGuide() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, previewErrorMessage = null) }
            val tvDeferred = async {
                when (val res = catalogRepository.refreshHomeSection(HomeSection.LIVE_TV)) {
                    is RepoResult.Success -> res.data
                    else -> emptyList()
                }
            }
            val radioDeferred = async {
                runCatching { radioBrowserRepository.fetchTopStations() }.getOrDefault(emptyList())
            }

            val tvItems = tvDeferred.await()
            val radioStations = radioDeferred.await()
            val slot = computeLiveEpgSlot()

            val tvEntries = tvItems.mapIndexed { idx, item ->
                val cat = classifyTvCategory(item)
                EpgChannelEntry(
                    id = "tv_${item.exactId}",
                    channelNumber = idx + 1,
                    name = item.title,
                    category = cat,
                    logoUrl = item.posterUrl,
                    currentProgramTitle = buildProgramTitle(cat, slot.blockIndex),
                    nextProgramTitle = buildProgramTitle(cat, slot.blockIndex + 1),
                    programProgress = slot.progress,
                    isRadio = false,
                    mediaItem = item,
                    subtitle = item.subtitle.ifBlank { cat.label },
                )
            }

            val radioEntries = radioStations.mapIndexed { idx, station ->
                EpgChannelEntry(
                    id = "radio_${station.stationUuid}",
                    channelNumber = tvEntries.size + idx + 1,
                    name = station.name,
                    category = LiveCategoryTab.LIVE_RADIO_LOFI,
                    logoUrl = station.faviconUrl,
                    currentProgramTitle = if (station.isLoFiOrChill) {
                        "Live Lo-Fi & Chill Beats"
                    } else {
                        "Live Broadcast • ${station.subtitleLabel}"
                    },
                    nextProgramTitle = "Continuous Live Radio",
                    programProgress = slot.progress,
                    isRadio = true,
                    directStreamUrl = station.streamUrl,
                    subtitle = station.subtitleLabel,
                )
            }

            val combined = tvEntries + radioEntries
            _uiState.update {
                it.copy(
                    allEntries = combined,
                    isLoading = false,
                )
            }
            if (_uiState.value.activeEntry == null && combined.isNotEmpty()) {
                selectChannel(combined.first())
            }
        }
    }

    fun selectCategory(category: LiveCategoryTab) {
        _uiState.update { it.copy(selectedCategory = category) }
        val visible = _uiState.value.visibleEntries
        val current = _uiState.value.activeEntry
        if (visible.isNotEmpty() && (current == null || visible.none { it.id == current.id })) {
            selectChannel(visible.first())
        }
    }

    fun selectChannel(entry: EpgChannelEntry) {
        resolveJob?.cancel()
        _uiState.update {
            it.copy(
                activeEntry = entry,
                activeStreamUrl = entry.directStreamUrl,
                isResolvingPreview = entry.directStreamUrl == null,
                previewErrorMessage = null,
            )
        }
        if (entry.directStreamUrl != null) return

        val media = entry.mediaItem ?: return
        resolveJob = viewModelScope.launch {
            when (val res = playbackResolver.resolve(source = media.source, exactId = media.exactId)) {
                is PlaybackResolutionResult.Success -> {
                    _uiState.update {
                        it.copy(
                            activeStreamUrl = res.playback.streamUrl,
                            isResolvingPreview = false,
                            previewErrorMessage = null,
                        )
                    }
                }

                is PlaybackResolutionResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            activeStreamUrl = null,
                            isResolvingPreview = false,
                            previewErrorMessage = "Channel stream is temporarily offline. Tap CH + to switch.",
                        )
                    }
                }
            }
        }
    }

    fun zapChannel(delta: Int) {
        val list = _uiState.value.visibleEntries
        if (list.isEmpty()) return
        val currentIdx = list.indexOfFirst { it.id == _uiState.value.activeEntry?.id }.coerceAtLeast(0)
        val nextIdx = (currentIdx + delta + list.size) % list.size
        selectChannel(list[nextIdx])
    }

    fun toggleMute() {
        _uiState.update { it.copy(isMuted = !it.isMuted) }
    }

    private fun classifyTvCategory(item: MediaItem): LiveCategoryTab {
        val text = "${item.title} ${item.subtitle}".lowercase()
        return when {
            text.contains("news") || text.contains("24") || text.contains("cnn") || text.contains("bbc") || text.contains("bloomberg") -> LiveCategoryTab.NEWS
            text.contains("sport") || text.contains("espn") || text.contains("cricket") || text.contains("football") -> LiveCategoryTab.SPORTS
            text.contains("movie") || text.contains("cinema") || text.contains("film") -> LiveCategoryTab.MOVIES
            text.contains("music") || text.contains("mtv") || text.contains("hits") || text.contains("radio") -> LiveCategoryTab.MUSIC
            else -> LiveCategoryTab.ENTERTAINMENT
        }
    }

    private data class EpgSlot(val blockIndex: Int, val progress: Float)

    private fun computeLiveEpgSlot(): EpgSlot {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val halfHour = if (minute >= 30) 1 else 0
        val progress = ((minute % 30) / 30f).coerceIn(0.05f, 0.98f)
        return EpgSlot(blockIndex = hour * 2 + halfHour, progress = progress)
    }

    private fun buildProgramTitle(cat: LiveCategoryTab, blockIndex: Int): String {
        val slots = when (cat) {
            LiveCategoryTab.NEWS -> listOf("World Headlines Live", "Global Markets Desk", "Evening Special Report", "Top Stories Update")
            LiveCategoryTab.SPORTS -> listOf("Live Matchday Desk", "Championship Highlights", "Post-Game Analysis", "Classic Finals Replay")
            LiveCategoryTab.MOVIES -> listOf("Feature Film Showcase", "Director's Cut Matinee", "Cinema Classics Hour", "Late Night Spotlight")
            LiveCategoryTab.MUSIC -> listOf("Non-Stop Chart Hits", "Acoustic Sessions Live", "Global Beats Mix", "Late Night Chill")
            else -> listOf("Prime Time Showcase", "Live Studio Special", "Featured Series Marathon", "Trending Tonight")
        }
        return slots[blockIndex.mod(slots.size)]
    }

    class Factory(
        private val catalogRepository: CatalogRepository,
        private val playbackResolver: PlaybackResolver,
        private val radioBrowserRepository: RadioBrowserRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LiveTvEpgViewModel(
                catalogRepository = catalogRepository,
                playbackResolver = playbackResolver,
                radioBrowserRepository = radioBrowserRepository,
            ) as T
    }
}
