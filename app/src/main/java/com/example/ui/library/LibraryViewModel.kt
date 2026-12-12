package com.example.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.data.download.OfflineDownloadItem
import com.example.data.download.OfflineDownloadRepository
import com.example.data.repository.AiringScheduleRepository
import com.example.data.repository.LibraryRepository
import com.example.domain.model.ContinueWatchingEntry
import com.example.domain.model.MediaCollectionCategory
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaCollectionStatus
import com.example.domain.model.MediaItem
import com.example.domain.model.TvUpcomingEpisode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale

import android.net.Uri
import com.example.data.local.LocalVideoItem
import com.example.data.local.LocalVideoScanner

enum class MySpaceSection(val label: String) {
    WATCHLIST("My List"),
    HISTORY("History"),
    DOWNLOADS("Downloads"),
    LOCAL_FILES("Local Files"),
}

enum class LibraryCategoryTab {
    ALL,
    MOVIES,
    SERIES,
    ANIME,
    HISTORY,
    DOWNLOADS,
    LOCAL_FILES,
}

sealed interface UnifiedLibraryEntry {
    val stableKey: String
    val sortTimestamp: Long
    val status: MediaCollectionStatus
    val category: LibraryCategoryTab

    data class Media(val entry: MediaCollectionEntry) : UnifiedLibraryEntry {
        override val stableKey: String = "lib_media_${entry.mediaKey}"
        override val sortTimestamp: Long = entry.updatedAt
        override val status: MediaCollectionStatus = entry.status
        override val category: LibraryCategoryTab =
            if (entry.category == MediaCollectionCategory.SERIES || entry.source.isSeries) {
                LibraryCategoryTab.SERIES
            } else {
                LibraryCategoryTab.MOVIES
            }
    }

    data class Anime(val entry: AnimeCollectionEntry) : UnifiedLibraryEntry {
        override val stableKey: String = "lib_anime_${entry.anilistId}"
        override val sortTimestamp: Long = entry.updatedAt
        override val status: MediaCollectionStatus = when (entry.status) {
            AnimeCollectionStatus.WATCHING -> MediaCollectionStatus.WATCHING
            AnimeCollectionStatus.COMPLETED -> MediaCollectionStatus.COMPLETED
            AnimeCollectionStatus.PLAN_TO_WATCH -> MediaCollectionStatus.PLAN_TO_WATCH
            AnimeCollectionStatus.DROPPED -> MediaCollectionStatus.DROPPED
        }
        override val category: LibraryCategoryTab = LibraryCategoryTab.ANIME
    }
}

data class LibraryUiState(
    val activeSection: MySpaceSection = MySpaceSection.WATCHLIST,
    val selectedTab: LibraryCategoryTab = LibraryCategoryTab.ALL,
    val selectedStatusFilter: MediaCollectionStatus? = null,
    val entries: List<UnifiedLibraryEntry> = emptyList(),
    val upcomingTvByTitle: Map<String, TvUpcomingEpisode> = emptyMap(),
    val continueWatching: List<ContinueWatchingEntry> = emptyList(),
    val watchlist: List<MediaItem> = emptyList(),
    val history: List<ContinueWatchingEntry> = emptyList(),
    val downloads: List<OfflineDownloadItem> = emptyList(),
    val totalDownloadBytes: Long = 0L,
    val localVideos: List<LocalVideoItem> = emptyList(),
    val isScanningLocal: Boolean = false,
)

class LibraryViewModel(
    private val libraryRepository: LibraryRepository,
    private val animeRepository: AnimeRepository? = null,
    private val airingScheduleRepository: AiringScheduleRepository? = null,
    private val offlineDownloadRepository: OfflineDownloadRepository? = null,
    private val localVideoScanner: LocalVideoScanner? = null,
) : ViewModel() {

    private val activeSectionFlow = MutableStateFlow(MySpaceSection.WATCHLIST)
    private val selectedTabFlow = MutableStateFlow(LibraryCategoryTab.ALL)
    private val selectedStatusFlow = MutableStateFlow<MediaCollectionStatus?>(null)
    private val upcomingTvMapFlow = MutableStateFlow<Map<String, TvUpcomingEpisode>>(emptyMap())
    private val localVideosFlow = MutableStateFlow<List<LocalVideoItem>>(emptyList())
    private val isScanningLocalFlow = MutableStateFlow(false)

    init {
        airingScheduleRepository?.let { repo ->
            viewModelScope.launch {
                val schedule = repo.getUpcomingTvSchedule()
                if (schedule.isNotEmpty()) {
                    upcomingTvMapFlow.value = schedule.associateBy { normalizeTitleKey(it.showTitle) }
                }
            }
        }
        refreshAccessibleLocalVideos()
    }

    private val mediaFlows = combine(
        libraryRepository.mediaCollection,
        libraryRepository.continueWatching,
        libraryRepository.watchlist,
        libraryRepository.history,
    ) { collection, continueList, watchlist, history ->
        MediaFlowsSnapshot(collection, continueList, watchlist, history)
    }

    private val animeCollectionFlow = animeRepository?.observeCollection() ?: flowOf(emptyList())

    private val downloadsFlow = combine(
        offlineDownloadRepository?.observeAllDownloads() ?: flowOf(emptyList()),
        offlineDownloadRepository?.observeTotalBytes() ?: flowOf(0L),
    ) { items, totalBytes ->
        DownloadsSnapshot(items, totalBytes)
    }

    private val baseCollectionFlow = combine(
        selectedTabFlow,
        selectedStatusFlow,
        mediaFlows,
        animeCollectionFlow,
        upcomingTvMapFlow,
    ) { tab, statusFilter, snapshot, animeList, upcomingTvMap ->
        BaseLibrarySnapshot(tab, statusFilter, snapshot, animeList, upcomingTvMap)
    }

    private val localFilesSnapshotFlow = combine(
        activeSectionFlow,
        localVideosFlow,
        isScanningLocalFlow,
    ) { section, videos, scanning ->
        LocalFilesSnapshot(section, videos, scanning)
    }

    val uiState: StateFlow<LibraryUiState> = combine(
        baseCollectionFlow,
        downloadsFlow,
        localFilesSnapshotFlow,
    ) { base, dlSnapshot, localSnap ->
        val tab = base.tab
        val statusFilter = base.statusFilter
        val snapshot = base.snapshot
        val animeList = base.animeList
        val upcomingTvMap = base.upcomingTvMap
        val merged = buildList<UnifiedLibraryEntry> {
            val seenMediaKeys = mutableSetOf<String>()

            snapshot.collection.forEach { entry ->
                seenMediaKeys += entry.mediaKey
                add(UnifiedLibraryEntry.Media(entry))
            }

            // Include any in-progress history items (e.g. Archive.org films) not yet in media_collection
            snapshot.continueList.forEach { cw ->
                if (seenMediaKeys.add(cw.item.mediaKey)) {
                    add(
                        UnifiedLibraryEntry.Media(
                            MediaCollectionEntry(
                                mediaKey = cw.item.mediaKey,
                                exactId = cw.item.exactId,
                                source = cw.item.source,
                                category = MediaCollectionCategory.fromSource(cw.item.source),
                                title = cw.item.title,
                                subtitle = cw.item.subtitle,
                                posterUrl = cw.item.posterUrl,
                                backdropUrl = cw.item.backdropUrl,
                                year = cw.item.year,
                                rating = cw.item.rating,
                                status = MediaCollectionStatus.WATCHING,
                                lastWatchedSeason = cw.seasonNumber ?: 1,
                                lastWatchedEpisode = cw.episodeNumber ?: 1,
                                lastPositionMs = cw.positionMs,
                                lastDurationMs = cw.durationMs,
                                updatedAt = cw.lastWatchedAt,
                            ),
                        ),
                    )
                }
            }

            // Include legacy watchlist entries if not yet mirrored in media_collection
            snapshot.watchlist.forEach { item ->
                if (seenMediaKeys.add(item.mediaKey)) {
                    add(
                        UnifiedLibraryEntry.Media(
                            MediaCollectionEntry(
                                mediaKey = item.mediaKey,
                                exactId = item.exactId,
                                source = item.source,
                                category = MediaCollectionCategory.fromSource(item.source),
                                title = item.title,
                                subtitle = item.subtitle,
                                posterUrl = item.posterUrl,
                                backdropUrl = item.backdropUrl,
                                year = item.year,
                                rating = item.rating,
                                status = MediaCollectionStatus.PLAN_TO_WATCH,
                                updatedAt = 0L,
                            ),
                        ),
                    )
                }
            }

            animeList.forEach { animeEntry ->
                add(UnifiedLibraryEntry.Anime(animeEntry))
            }
        }
            .filter { entry ->
                (tab == LibraryCategoryTab.ALL || entry.category == tab) &&
                    (statusFilter == null || entry.status == statusFilter)
            }
            .sortedByDescending { it.sortTimestamp }

        LibraryUiState(
            activeSection = localSnap.section,
            selectedTab = tab,
            selectedStatusFilter = statusFilter,
            entries = merged,
            upcomingTvByTitle = upcomingTvMap,
            continueWatching = snapshot.continueList,
            watchlist = snapshot.watchlist,
            history = snapshot.history,
            downloads = dlSnapshot.items,
            totalDownloadBytes = dlSnapshot.totalBytes,
            localVideos = localSnap.videos,
            isScanningLocal = localSnap.scanning,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState(),
    )

    fun selectMySpaceSection(section: MySpaceSection) {
        activeSectionFlow.value = section
        selectedTabFlow.value = when (section) {
            MySpaceSection.DOWNLOADS -> LibraryCategoryTab.DOWNLOADS
            MySpaceSection.HISTORY -> LibraryCategoryTab.HISTORY
            MySpaceSection.WATCHLIST -> if (selectedTabFlow.value in setOf(LibraryCategoryTab.DOWNLOADS, LibraryCategoryTab.LOCAL_FILES, LibraryCategoryTab.HISTORY)) {
                LibraryCategoryTab.ALL
            } else {
                selectedTabFlow.value
            }
            MySpaceSection.LOCAL_FILES -> LibraryCategoryTab.LOCAL_FILES
        }
        if (section == MySpaceSection.LOCAL_FILES && localVideosFlow.value.isEmpty()) {
            refreshAccessibleLocalVideos()
        }
    }

    fun selectTab(tab: LibraryCategoryTab) {
        selectedTabFlow.value = tab
        activeSectionFlow.value = when (tab) {
            LibraryCategoryTab.DOWNLOADS -> MySpaceSection.DOWNLOADS
            LibraryCategoryTab.LOCAL_FILES -> MySpaceSection.LOCAL_FILES
            LibraryCategoryTab.HISTORY -> MySpaceSection.HISTORY
            else -> MySpaceSection.WATCHLIST
        }
    }

    fun selectStatusFilter(status: MediaCollectionStatus?) {
        selectedStatusFlow.value = if (selectedStatusFlow.value == status) null else status
    }

    fun refreshAccessibleLocalVideos() {
        val scanner = localVideoScanner ?: return
        viewModelScope.launch {
            isScanningLocalFlow.value = true
            try {
                val found = scanner.scanAccessibleMediaStoreVideos()
                if (found.isNotEmpty()) {
                    mergeAndHydrateLocalVideos(found)
                }
            } finally {
                isScanningLocalFlow.value = false
            }
        }
    }

    fun importPickedVideos(uris: List<Uri>) {
        val scanner = localVideoScanner ?: return
        if (uris.isEmpty()) return
        viewModelScope.launch {
            isScanningLocalFlow.value = true
            try {
                val items = scanner.inspectPickedUris(uris)
                mergeAndHydrateLocalVideos(items)
            } finally {
                isScanningLocalFlow.value = false
            }
        }
    }

    fun importFolderTree(treeUri: Uri) {
        val scanner = localVideoScanner ?: return
        viewModelScope.launch {
            isScanningLocalFlow.value = true
            try {
                val items = scanner.scanDocumentTree(treeUri)
                mergeAndHydrateLocalVideos(items)
            } finally {
                isScanningLocalFlow.value = false
            }
        }
    }

    fun attachSubtitleToLocalVideo(videoUriString: String, subtitleUri: Uri) {
        val subName = subtitleUri.lastPathSegment?.substringAfterLast('/') ?: "Local Subtitles"
        localVideosFlow.value = localVideosFlow.value.map { item ->
            if (item.uriString == videoUriString) {
                item.copy(matchedSubtitleUri = subtitleUri.toString(), matchedSubtitleName = subName)
            } else {
                item
            }
        }
    }

    private suspend fun mergeAndHydrateLocalVideos(incoming: List<LocalVideoItem>) {
        val scanner = localVideoScanner ?: return
        val merged = (incoming + localVideosFlow.value).distinctBy { it.uriString }
        localVideosFlow.value = merged
        val hydrated = merged.mapIndexed { idx, item ->
            if (idx < 12 && item.posterUrl.isNullOrBlank()) {
                scanner.hydratePosterForItem(item)
            } else {
                item
            }
        }
        localVideosFlow.value = hydrated
    }

    fun removeMediaEntry(entry: MediaCollectionEntry) {
        viewModelScope.launch {
            libraryRepository.removeFromCollection(entry.mediaKey)
            libraryRepository.removeHistoryItem(entry.mediaKey)
        }
    }

    fun removeAnimeEntry(anilistId: Int) {
        val repo = animeRepository ?: return
        viewModelScope.launch {
            repo.removeFromCollection(anilistId)
        }
    }

    fun removeFromWatchlist(item: MediaItem) {
        viewModelScope.launch {
            libraryRepository.toggleWatchlist(item)
        }
    }

    fun removeFromHistory(mediaKey: String) {
        viewModelScope.launch {
            libraryRepository.removeHistoryItem(mediaKey)
        }
    }

    fun clearWatchHistory() {
        viewModelScope.launch {
            libraryRepository.clearHistory()
        }
    }

    fun pauseDownload(downloadId: String) {
        val repo = offlineDownloadRepository ?: return
        viewModelScope.launch { repo.pauseDownload(downloadId) }
    }

    fun resumeDownload(downloadId: String) {
        val repo = offlineDownloadRepository ?: return
        viewModelScope.launch { repo.resumeDownload(downloadId) }
    }

    fun cancelDownload(downloadId: String) {
        val repo = offlineDownloadRepository ?: return
        viewModelScope.launch { repo.cancelDownload(downloadId) }
    }

    fun deleteDownload(downloadId: String) {
        val repo = offlineDownloadRepository ?: return
        viewModelScope.launch { repo.deleteDownload(downloadId) }
    }

    fun enqueueDirectUrlDownload(rawUrl: String, title: String, onResult: (Boolean) -> Unit = {}) {
        val repo = offlineDownloadRepository ?: run {
            onResult(false)
            return
        }
        viewModelScope.launch {
            val saved = repo.enqueueDirectUrlDownload(rawUrl = rawUrl, title = title)
            if (saved != null) {
                selectMySpaceSection(MySpaceSection.DOWNLOADS)
                onResult(true)
            } else {
                onResult(false)
            }
        }
    }

    private data class MediaFlowsSnapshot(
        val collection: List<MediaCollectionEntry>,
        val continueList: List<ContinueWatchingEntry>,
        val watchlist: List<MediaItem>,
        val history: List<ContinueWatchingEntry>,
    )

    private data class BaseLibrarySnapshot(
        val tab: LibraryCategoryTab,
        val statusFilter: MediaCollectionStatus?,
        val snapshot: MediaFlowsSnapshot,
        val animeList: List<AnimeCollectionEntry>,
        val upcomingTvMap: Map<String, TvUpcomingEpisode>,
    )

    private data class DownloadsSnapshot(
        val items: List<OfflineDownloadItem>,
        val totalBytes: Long,
    )

    private data class LocalFilesSnapshot(
        val section: MySpaceSection,
        val videos: List<LocalVideoItem>,
        val scanning: Boolean,
    )

    companion object {
        fun normalizeTitleKey(raw: String): String =
            raw.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
    }

    class Factory(
        private val libraryRepository: LibraryRepository,
        private val animeRepository: AnimeRepository? = null,
        private val airingScheduleRepository: AiringScheduleRepository? = null,
        private val offlineDownloadRepository: OfflineDownloadRepository? = null,
        private val localVideoScanner: LocalVideoScanner? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LibraryViewModel(
                libraryRepository = libraryRepository,
                animeRepository = animeRepository,
                airingScheduleRepository = airingScheduleRepository,
                offlineDownloadRepository = offlineDownloadRepository,
                localVideoScanner = localVideoScanner,
            ) as T
    }
}
