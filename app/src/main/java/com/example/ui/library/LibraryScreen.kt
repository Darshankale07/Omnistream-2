package com.example.ui.library

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.core.DurationUtils
import com.example.core.ScheduleTimeFormatter
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadStatus
import com.example.data.download.OfflineDownloadItem
import com.example.data.download.formatBytes
import com.example.data.local.LocalVideoItem
import com.example.domain.model.ContinueWatchingEntry
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaCollectionStatus
import com.example.domain.model.MediaItem
import com.example.domain.model.TvUpcomingEpisode
import com.example.ui.components.MidnightGlassSurface
import com.example.ui.components.MidnightGradientProgressBar
import com.example.ui.components.PixelSizedImage
import com.example.ui.components.SourcePill
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.CinemaCtaBg
import com.example.ui.theme.CinemaCtaText
import com.example.ui.theme.MidnightSheet
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenDetails: (MediaItem) -> Unit,
    onResumePlayback: (MediaItem) -> Unit,
    onResumeSeries: (MediaCollectionEntry) -> Unit = { onOpenDetails(it.toMediaItem()) },
    onOpenAnimeDetail: (Int) -> Unit = {},
    onResumeAnime: (AnimeCollectionEntry) -> Unit = { onOpenAnimeDetail(it.anilistId) },
    onPlayDownload: (OfflineDownloadItem) -> Unit = {},
    onPlayLocalVideo: (LocalVideoItem) -> Unit = {},
    onPlayDirectUrl: (url: String, title: String) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit = {},
    initialSection: MySpaceSection? = null,
    onBack: (() -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingSubVideoUri by remember { mutableStateOf<String?>(null) }
    var showDirectLinkDialog by remember { mutableStateOf(false) }

    LaunchedEffect(initialSection) {
        if (initialSection != null) {
            viewModel.selectMySpaceSection(initialSection)
        }
    }

    // Zero-permission Android Photo Picker for videos (Google Play compliant)
    val pickVideosLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 25),
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            viewModel.importPickedVideos(uris)
        }
    }

    // Zero-permission system file picker (SAF OpenDocument) for any local video file
    val openSingleFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            viewModel.importPickedVideos(listOf(uri))
        }
    }

    // SAF folder picker to scan a user-selected directory (videos + sibling .srt/.vtt)
    val openFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            viewModel.importFolderTree(treeUri)
        }
    }

    // SAF single subtitle picker for attaching local .srt/.vtt to a local video
    val attachSubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val target = pendingSubVideoUri
        if (uri != null && !target.isNullOrBlank()) {
            viewModel.attachSubtitleToLocalVideo(target, uri)
        }
        pendingSubVideoUri = null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(top = 8.dp),
    ) {
        // Library header with optional Back navigation + Settings shortcut
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (onBack != null) 8.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (onBack != null) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("library_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.details_back_cd),
                            tint = TextPrimary,
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.more_library_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                )
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("my_space_settings_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.nav_settings),
                    tint = TextPrimary,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Midnight Glass 4-section segmented bar: My List | History | Downloads | Local Files
        MidnightGlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("my_space_primary_tabs"),
            shape = RoundedCornerShape(999.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MySpaceSection.entries.forEach { section ->
                    val selected = state.activeSection == section
                    val pillShape = RoundedCornerShape(999.dp)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(pillShape)
                            .then(
                                if (selected) Modifier.background(BrandPrimaryBrush)
                                else Modifier,
                            )
                            .clickable(role = Role.Tab) { viewModel.selectMySpaceSection(section) }
                            .testTag("my_space_tab_${section.name.lowercase()}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = section.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color.White else TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        when (state.activeSection) {
            MySpaceSection.HISTORY -> {
                WatchHistoryTabContent(
                    history = state.history,
                    onResume = onResumePlayback,
                    onOpenDetails = onOpenDetails,
                    onRemoveItem = viewModel::removeFromHistory,
                    onClearAll = viewModel::clearWatchHistory,
                )
            }

            MySpaceSection.DOWNLOADS -> {
                DownloadsTabContent(
                    downloads = state.downloads,
                    totalBytes = state.totalDownloadBytes,
                    availableStorageBytes = state.availableStorageBytes,
                    onPlay = onPlayDownload,
                    onPause = viewModel::pauseDownload,
                    onResume = { downloadId ->
                        viewModel.resumeDownload(downloadId) { errorMessage ->
                            Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onCancel = viewModel::cancelDownload,
                    onDelete = viewModel::deleteDownload,
                    onOpenDirectLink = { showDirectLinkDialog = true },
                )
            }

            MySpaceSection.LOCAL_FILES -> {
                LocalFilesTabContent(
                    videos = state.localVideos,
                    isScanning = state.isScanningLocal,
                    onPickVideos = {
                        pickVideosLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                        )
                    },
                    onOpenSingleFile = { openSingleFileLauncher.launch(arrayOf("video/*")) },
                    onPickFolder = { openFolderLauncher.launch(null) },
                    onOpenDirectLink = { showDirectLinkDialog = true },
                    onPlayVideo = onPlayLocalVideo,
                    onAttachSubtitle = { video ->
                        pendingSubVideoUri = video.uriString
                        attachSubLauncher.launch(arrayOf("*/*"))
                    },
                )
            }

            MySpaceSection.WATCHLIST -> {
                // Clean Watchlist category + status filter pills
                val watchlistTabs = listOf(
                    LibraryCategoryTab.ALL to R.string.library_tab_all,
                    LibraryCategoryTab.MOVIES to R.string.library_tab_movies,
                    LibraryCategoryTab.SERIES to R.string.library_tab_series,
                    LibraryCategoryTab.ANIME to R.string.library_tab_anime,
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("library_status_filters"),
                ) {
                    items(watchlistTabs, key = { "wl_cat_${it.first.name}" }) { (tab, labelRes) ->
                        FilterChip(
                            selected = state.selectedTab == tab,
                            onClick = { viewModel.selectTab(tab) },
                            label = { Text(stringResource(labelRes)) },
                            border = null,
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.testTag("library_tab_${tab.name.lowercase()}"),
                        )
                    }
                    items(
                        items = MediaCollectionStatus.entries,
                        key = { "status_${it.name}" },
                    ) { status ->
                        FilterChip(
                            selected = state.selectedStatusFilter == status,
                            onClick = { viewModel.selectStatusFilter(status) },
                            label = { Text(status.displayLabel) },
                            border = null,
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                selectedContainerColor = MaterialTheme.colorScheme.secondary,
                                selectedLabelColor = MaterialTheme.colorScheme.onSecondary,
                            ),
                            modifier = Modifier.testTag("library_status_${status.name.lowercase()}"),
                        )
                    }
                }

                if (state.entries.isEmpty()) {
                    LibraryEmptyState(
                        message = when (state.selectedTab) {
                            LibraryCategoryTab.MOVIES -> stringResource(R.string.library_empty_movies)
                            LibraryCategoryTab.SERIES -> stringResource(R.string.library_empty_series)
                            LibraryCategoryTab.ANIME -> stringResource(R.string.anime_collection_empty)
                            else -> stringResource(R.string.library_empty_all)
                        },
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("library_unified_list"),
                    ) {
                        items(
                            items = state.entries,
                            key = { it.stableKey },
                        ) { unified ->
                            when (unified) {
                                is UnifiedLibraryEntry.Media -> MediaCollectionCard(
                                    entry = unified.entry,
                                    upcomingEpisode = if (unified.entry.source.isSeries) {
                                        state.upcomingTvByTitle[LibraryViewModel.normalizeTitleKey(unified.entry.title)]
                                    } else {
                                        null
                                    },
                                    onOpen = { onOpenDetails(unified.entry.toMediaItem()) },
                                    onResume = {
                                        if (unified.entry.source.isSeries) {
                                            onResumeSeries(unified.entry)
                                        } else if (unified.entry.source.isPlayableInApp || unified.entry.source.supportsStreamAdapter) {
                                            onResumePlayback(unified.entry.toMediaItem())
                                        } else {
                                            onOpenDetails(unified.entry.toMediaItem())
                                        }
                                    },
                                    onRemove = { viewModel.removeMediaEntry(unified.entry) },
                                )

                                is UnifiedLibraryEntry.Anime -> AnimeCollectionLibraryCard(
                                    entry = unified.entry,
                                    onOpen = { onOpenAnimeDetail(unified.entry.anilistId) },
                                    onResume = { onResumeAnime(unified.entry) },
                                    onRemove = { viewModel.removeAnimeEntry(unified.entry.anilistId) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (showDirectLinkDialog) {
        OpenDirectLinkDialog(
            onPlay = { safeUrl, title ->
                showDirectLinkDialog = false
                onPlayDirectUrl(safeUrl, title)
            },
            onDownload = { safeUrl, title ->
                showDirectLinkDialog = false
                viewModel.enqueueDirectUrlDownload(safeUrl, title)
            },
            onDismiss = { showDirectLinkDialog = false },
        )
    }
}

@Composable
private fun OpenDirectLinkDialog(
    onPlay: (url: String, title: String) -> Unit,
    onDownload: (url: String, title: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var urlInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val invalidHttpsError = stringResource(R.string.direct_link_https_error)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("open_direct_link_dialog"),
        title = { Text(stringResource(R.string.direct_link_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.direct_link_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = {
                        urlInput = it
                        errorMessage = null
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.direct_link_url_label)) },
                    placeholder = { Text(stringResource(R.string.direct_link_url_hint)) },
                    isError = errorMessage != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("direct_link_url_input"),
                )
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.direct_link_title_label)) },
                    placeholder = { Text(stringResource(R.string.direct_link_title_hint)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("direct_link_title_input"),
                )
                if (errorMessage != null) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("direct_link_error_text"),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val safe = com.example.core.UrlSecurity.sanitizeHttpsUrlOrNull(urlInput)
                        if (safe == null) {
                            errorMessage = invalidHttpsError
                        } else {
                            onDownload(safe, titleInput)
                        }
                    },
                    modifier = Modifier.testTag("direct_link_download_button"),
                ) {
                    Text(stringResource(R.string.direct_link_download))
                }
                Button(
                    onClick = {
                        val safe = com.example.core.UrlSecurity.sanitizeHttpsUrlOrNull(urlInput)
                        if (safe == null) {
                            errorMessage = invalidHttpsError
                        } else {
                            onPlay(safe, titleInput)
                        }
                    },
                    modifier = Modifier.testTag("direct_link_play_button"),
                ) {
                    Text(stringResource(R.string.direct_link_play))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun LocalFilesTabContent(
    videos: List<LocalVideoItem>,
    isScanning: Boolean,
    onPickVideos: () -> Unit,
    onOpenSingleFile: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenDirectLink: () -> Unit,
    onPlayVideo: (LocalVideoItem) -> Unit,
    onAttachSubtitle: (LocalVideoItem) -> Unit,
) {
    val grouped = remember(videos) { videos.groupBy { it.folderName } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("my_space_local_files"),
    ) {
        // Zero-permission Pick Videos + System File Picker
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onPickVideos,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CinemaCtaBg,
                    contentColor = CinemaCtaText,
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("local_pick_videos_button"),
            ) {
                Icon(imageVector = Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.local_files_pick_videos), fontWeight = FontWeight.Bold, maxLines = 1)
            }
            OutlinedButton(
                onClick = onOpenSingleFile,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("local_open_file_button"),
            ) {
                Icon(imageVector = OmniIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.local_files_open_file), maxLines = 1)
            }
        }

        // Scan Folder + Open Direct HTTPS Video Link
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onPickFolder,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("local_pick_folder_button"),
            ) {
                Icon(imageVector = OmniIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.local_files_scan_folder), maxLines = 1)
            }
            OutlinedButton(
                onClick = onOpenDirectLink,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("local_open_link_button"),
            ) {
                Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.local_files_open_link), maxLines = 1)
            }
        }

        if (isScanning) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.local_files_scanning),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (videos.isEmpty() && !isScanning) {
            LibraryEmptyState(message = stringResource(R.string.local_files_empty))
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                grouped.forEach { (folder, folderVideos) ->
                    item(key = "folder_hdr_$folder") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            Icon(
                                imageVector = OmniIcons.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "$folder (${folderVideos.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    items(folderVideos, key = { it.uriString }) { video ->
                        LocalVideoCard(
                            video = video,
                            onPlay = { onPlayVideo(video) },
                            onAttachSubtitle = { onAttachSubtitle(video) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalVideoCard(
    video: LocalVideoItem,
    onPlay: () -> Unit,
    onAttachSubtitle: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onPlay)
            .testTag("local_video_card_${video.rawFileName}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PixelSizedImage(
                url = video.posterUrl,
                contentDescription = null,
                width = 62.dp,
                height = 92.dp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = video.cleanTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    video.year,
                    video.sizeBytes.takeIf { it > 0L }?.let { formatBytes(it) },
                    video.durationMs.takeIf { it > 0L }?.let { DurationUtils.formatDurationMs(it) },
                ).joinToString(" • ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onAttachSubtitle),
                    ) {
                        Text(
                            text = if (video.matchedSubtitleName != null) {
                                "CC: ${video.matchedSubtitleName}"
                            } else {
                                "+ Add Subtitles"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            IconButton(
                onClick = onPlay,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Play ${video.cleanTitle}",
                    tint = Color.White,
                )
            }
        }
    }
}

private sealed interface DownloadLibraryDisplayNode {
    val stableKey: String

    data class MovieNode(val item: OfflineDownloadItem) : DownloadLibraryDisplayNode {
        override val stableKey: String = "dl_${item.downloadId}"
    }

    data class ShowGroupNode(
        val groupKey: String,
        val showTitle: String,
        val mediaType: DownloadMediaType,
        val posterModel: String?,
        val episodes: List<OfflineDownloadItem>,
        val totalGroupBytes: Long,
    ) : DownloadLibraryDisplayNode {
        override val stableKey: String = "dl_group_$groupKey"
    }
}

private val DownloadSurfaceCardBg = Color(0xFF151629)
private val DownloadSurfaceCardBorder = Color(0x2E8B5CF6)
private val DownloadAccentPrimary = Color(0xFF6C5CE7)
private val DownloadAccentSecondary = Color(0xFF8B5CF6)

@Composable
private fun DownloadsTabContent(
    downloads: List<OfflineDownloadItem>,
    totalBytes: Long,
    availableStorageBytes: Long,
    onPlay: (OfflineDownloadItem) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOpenDirectLink: () -> Unit,
) {
    if (downloads.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DownloadsStorageBanner(
                usedBytes = totalBytes,
                availableStorageBytes = availableStorageBytes,
                itemCount = 0,
                onOpenDirectLink = onOpenDirectLink,
                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
            )
            LibraryEmptyState(message = stringResource(R.string.library_empty_downloads))
        }
        return
    }

    val groupedNodes = remember(downloads) {
        buildDownloadDisplayNodes(downloads)
    }
    val collapsedGroups = remember { mutableStateMapOf<String, Boolean>() }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("library_downloads_list"),
    ) {
        item(key = "downloads_storage_summary") {
            DownloadsStorageBanner(
                usedBytes = totalBytes,
                availableStorageBytes = availableStorageBytes,
                itemCount = downloads.size,
                onOpenDirectLink = onOpenDirectLink,
            )
        }

        groupedNodes.forEach { node ->
            when (node) {
                is DownloadLibraryDisplayNode.MovieNode -> {
                    item(key = node.stableKey) {
                        OfflineDownloadCard(
                            item = node.item,
                            onPlay = { onPlay(node.item) },
                            onPause = { onPause(node.item.downloadId) },
                            onResume = { onResume(node.item.downloadId) },
                            onCancel = { onCancel(node.item.downloadId) },
                            onDelete = { onDelete(node.item.downloadId) },
                        )
                    }
                }

                is DownloadLibraryDisplayNode.ShowGroupNode -> {
                    val isExpanded = collapsedGroups[node.groupKey] != true
                    item(key = node.stableKey) {
                        ShowDownloadGroupHeaderCard(
                            group = node,
                            isExpanded = isExpanded,
                            onToggleExpand = {
                                collapsedGroups[node.groupKey] = isExpanded
                            },
                        )
                    }
                    if (isExpanded) {
                        items(
                            items = node.episodes,
                            key = { "dl_${it.downloadId}" },
                        ) { ep ->
                            OfflineDownloadCard(
                                item = ep,
                                isNestedEpisode = true,
                                onPlay = { onPlay(ep) },
                                onPause = { onPause(ep.downloadId) },
                                onResume = { onResume(ep.downloadId) },
                                onCancel = { onCancel(ep.downloadId) },
                                onDelete = { onDelete(ep.downloadId) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildDownloadDisplayNodes(downloads: List<OfflineDownloadItem>): List<DownloadLibraryDisplayNode> {
    val result = mutableListOf<DownloadLibraryDisplayNode>()
    val episodicByShow = linkedMapOf<String, MutableList<OfflineDownloadItem>>()
    val standaloneMovies = mutableListOf<OfflineDownloadItem>()

    downloads.forEach { item ->
        if (item.mediaType == DownloadMediaType.SERIES || item.mediaType == DownloadMediaType.ANIME) {
            val groupKey = "${item.mediaType.name}_${item.mediaId}_${item.effectiveSeriesTitle.lowercase()}"
            episodicByShow.getOrPut(groupKey) { mutableListOf() }.add(item)
        } else {
            standaloneMovies += item
        }
    }

    episodicByShow.forEach { (groupKey, itemsInShow) ->
        val sortedEps = itemsInShow.sortedWith(
            compareBy<OfflineDownloadItem> { it.season ?: Int.MAX_VALUE }
                .thenBy { it.episode ?: Int.MAX_VALUE }
                .thenByDescending { it.createdAt },
        )
        val lead = sortedEps.first()
        val groupBytes = sortedEps.sumOf { it.effectiveBytesDownloaded.coerceAtLeast(it.effectiveTotalBytes) }
        result += DownloadLibraryDisplayNode.ShowGroupNode(
            groupKey = groupKey,
            showTitle = lead.effectiveSeriesTitle,
            mediaType = lead.mediaType,
            posterModel = sortedEps.firstNotNullOfOrNull { it.effectivePosterModel },
            episodes = sortedEps,
            totalGroupBytes = groupBytes,
        )
    }

    standaloneMovies.forEach { movie ->
        result += DownloadLibraryDisplayNode.MovieNode(movie)
    }
    return result
}

@Composable
private fun DownloadsStorageBanner(
    usedBytes: Long,
    availableStorageBytes: Long,
    itemCount: Int,
    onOpenDirectLink: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val storageRatio = remember(usedBytes, availableStorageBytes) {
        val total = (usedBytes + availableStorageBytes).coerceAtLeast(1L)
        if (usedBytes <= 0L) 0f else (usedBytes.toFloat() / total.toFloat()).coerceIn(0.04f, 1f)
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = DownloadSurfaceCardBg,
        border = BorderStroke(1.dp, DownloadSurfaceCardBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("downloads_storage_banner"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = OmniIcons.DownloadDone,
                        contentDescription = null,
                        tint = DownloadAccentSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.library_downloads_storage_summary,
                            formatBytes(usedBytes),
                            itemCount,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("library_downloads_storage_summary"),
                    )
                }
                TextButton(
                    onClick = onOpenDirectLink,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("downloads_open_link_button"),
                ) {
                    Text(
                        text = stringResource(R.string.local_files_open_link),
                        color = DownloadAccentSecondary,
                    )
                }
            }
            if (availableStorageBytes > 0L) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Storage Used: ${formatBytes(usedBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFB4B6D0),
                    )
                    Text(
                        text = "Available: ${formatBytes(availableStorageBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = DownloadAccentSecondary,
                        modifier = Modifier.testTag("downloads_available_storage_text"),
                    )
                }
            }
            MidnightGradientProgressBar(
                progress = storageRatio,
                height = 5.dp,
            )
        }
    }
}

@Composable
private fun ShowDownloadGroupHeaderCard(
    group: DownloadLibraryDisplayNode.ShowGroupNode,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val epCount = group.episodes.size
    val episodeLabel = if (epCount == 1) "1 episode" else "$epCount episodes"
    val completedCount = group.episodes.count { it.status == DownloadStatus.COMPLETED }
    val summaryLine = buildString {
        append(episodeLabel)
        if (group.totalGroupBytes > 0L) {
            append(" • ")
            append(formatBytes(group.totalGroupBytes))
        }
        if (completedCount < epCount) {
            append(" • $completedCount/$epCount ready")
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = DownloadSurfaceCardBg,
        border = BorderStroke(1.dp, DownloadSurfaceCardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onToggleExpand)
            .testTag("download_show_group_${group.groupKey}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PixelSizedImage(
                url = group.posterModel,
                contentDescription = null,
                width = 48.dp,
                height = 68.dp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                SourcePill(
                    text = if (group.mediaType == DownloadMediaType.ANIME) "ANIME" else "SERIES",
                    containerColor = DownloadAccentPrimary.copy(alpha = 0.25f),
                    contentColor = Color(0xFFD8D0FF),
                )
                Text(
                    text = group.showTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = summaryLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFB4B6D0),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = if (isExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (isExpanded) "Collapse episodes" else "Expand episodes",
                tint = DownloadAccentSecondary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun OfflineDownloadCard(
    item: OfflineDownloadItem,
    isNestedEpisode: Boolean = false,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val isCompleted = item.status == DownloadStatus.COMPLETED
    val typeBadge = when (item.mediaType) {
        DownloadMediaType.MOVIE -> "MOVIE"
        DownloadMediaType.SERIES -> "SERIES"
        DownloadMediaType.ANIME -> "ANIME"
    }
    val downloadedBytes = item.effectiveBytesDownloaded
    val totalBytes = item.effectiveTotalBytes
    val statusDetail = when (item.status) {
        DownloadStatus.COMPLETED -> buildString {
            append(formatBytes(downloadedBytes.coerceAtLeast(totalBytes)))
            if (item.localSubtitles.isNotEmpty()) {
                append(" • ${item.localSubtitles.size} CC")
            }
            if (!item.localAudioPath.isNullOrBlank()) {
                append(" • Dual Audio")
            }
        }
        DownloadStatus.DOWNLOADING -> if (totalBytes > 0L) {
            "Downloading • ${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}"
        } else {
            "Downloading • ${formatBytes(downloadedBytes)}"
        }
        DownloadStatus.QUEUED -> "Queued • Waiting for connection"
        DownloadStatus.PAUSED -> if (totalBytes > 0L) {
            "Paused • ${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}"
        } else {
            "Paused • ${formatBytes(downloadedBytes)}"
        }
        DownloadStatus.FAILED -> "Failed • Tap retry"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (isNestedEpisode) 10.dp else 0.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = isCompleted, role = Role.Button, onClick = onPlay)
            .semantics { contentDescription = "${item.title}, ${item.status.name}" }
            .testTag("library_download_card_${item.downloadId}"),
        colors = CardDefaults.cardColors(
            containerColor = if (isNestedEpisode) Color(0xFF121324) else DownloadSurfaceCardBg,
        ),
        border = BorderStroke(1.dp, Color(0x1EFFFFFF)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelSizedImage(
                url = item.effectivePosterModel,
                contentDescription = null,
                width = if (isNestedEpisode) 58.dp else 68.dp,
                height = if (isNestedEpisode) 84.dp else 98.dp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourcePill(
                        text = item.episodeBadge ?: typeBadge,
                        containerColor = DownloadAccentPrimary.copy(alpha = 0.28f),
                        contentColor = Color(0xFFDFD8FF),
                    )
                    if (isCompleted) {
                        SourcePill(
                            text = stringResource(R.string.download_offline_badge),
                            containerColor = Color(0x284ADE80),
                            contentColor = Color(0xFF86EFAC),
                        )
                    } else {
                        SourcePill(
                            text = item.qualityLabel,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${item.qualityLabel} • ${item.audioLanguage}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFA7AAC8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusDetail,
                    style = MaterialTheme.typography.labelMedium,
                    color = when (item.status) {
                        DownloadStatus.COMPLETED -> Color(0xFF86EFAC)
                        DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                        else -> DownloadAccentSecondary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!isCompleted && item.status != DownloadStatus.FAILED) {
                    if (totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { item.progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = DownloadAccentSecondary,
                            trackColor = Color(0xFF232542),
                        )
                    } else if (item.status == DownloadStatus.DOWNLOADING) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = DownloadAccentSecondary,
                            trackColor = Color(0xFF232542),
                        )
                    }
                }
            }

            when (item.status) {
                DownloadStatus.COMPLETED -> {
                    IconButton(
                        onClick = onPlay,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("download_play_${item.downloadId}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.download_play_offline_cd),
                            tint = DownloadAccentSecondary,
                        )
                    }
                }

                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                    IconButton(
                        onClick = onPause,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("download_pause_${item.downloadId}"),
                    ) {
                        Icon(
                            imageVector = OmniIcons.Pause,
                            contentDescription = stringResource(R.string.download_pause_cd),
                            tint = DownloadAccentSecondary,
                        )
                    }
                }

                DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                    IconButton(
                        onClick = onResume,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("download_resume_${item.downloadId}"),
                    ) {
                        Icon(
                            imageVector = if (item.status == DownloadStatus.FAILED) Icons.Filled.Refresh else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.download_resume_cd),
                            tint = DownloadAccentSecondary,
                        )
                    }
                }
            }

            val isActiveOrPaused = item.status == DownloadStatus.QUEUED ||
                item.status == DownloadStatus.DOWNLOADING ||
                item.status == DownloadStatus.PAUSED
            IconButton(
                onClick = if (isActiveOrPaused) onCancel else onDelete,
                modifier = Modifier
                    .size(48.dp)
                    .testTag(
                        if (isActiveOrPaused) {
                            "download_cancel_${item.downloadId}"
                        } else {
                            "download_delete_${item.downloadId}"
                        },
                    ),
            ) {
                Icon(
                    imageVector = if (isActiveOrPaused) Icons.Filled.Close else Icons.Filled.Delete,
                    contentDescription = stringResource(
                        if (isActiveOrPaused) R.string.download_cancel_cd else R.string.download_delete_cd,
                    ),
                    tint = Color(0xFFA7AAC8),
                )
            }
        }
    }
}

@Composable
private fun MediaCollectionCard(
    entry: MediaCollectionEntry,
    upcomingEpisode: TvUpcomingEpisode? = null,
    onOpen: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
) {
    val isSeries = entry.source.isSeries
    val categoryLabel = if (isSeries) "SERIES" else "MOVIE"
    val progressSubtitle = when {
        isSeries && entry.lastPositionMs > 0L ->
            "S${entry.lastWatchedSeason} • E${entry.lastWatchedEpisode} • ${DurationUtils.formatDurationMs(entry.lastPositionMs)}"

        isSeries && entry.status == MediaCollectionStatus.WATCHING ->
            "Season ${entry.lastWatchedSeason} • Episode ${entry.lastWatchedEpisode}"

        entry.lastPositionMs > 0L ->
            stringResource(R.string.library_resume_at, DurationUtils.formatDurationMs(entry.lastPositionMs))

        else -> entry.subtitle.ifBlank { entry.year.orEmpty() }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = "${entry.title}, ${entry.status.displayLabel}" }
            .testTag("library_media_card_${entry.mediaKey}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelSizedImage(
                url = entry.posterUrl,
                contentDescription = null,
                width = 72.dp,
                height = 104.dp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourcePill(
                        text = categoryLabel,
                        containerColor = if (isSeries) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        contentColor = if (isSeries) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                    )
                    SourcePill(
                        text = entry.status.displayLabel,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (progressSubtitle.isNotBlank()) {
                    Text(
                        text = progressSubtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (entry.lastPositionMs > 0L || entry.status == MediaCollectionStatus.WATCHING) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (upcomingEpisode != null) {
                    val countdown = ScheduleTimeFormatter.formatCountdown(
                        targetEpochSeconds = upcomingEpisode.airEpochSeconds,
                        fallbackAirDate = upcomingEpisode.airDate,
                    )
                    Text(
                        text = "Next S${upcomingEpisode.seasonNumber} E${upcomingEpisode.episodeNumber} • $countdown",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entry.progressFraction > 0f) {
                    LinearProgressIndicator(
                        progress = { entry.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
            }
            if (entry.lastPositionMs > 0L || entry.status == MediaCollectionStatus.WATCHING) {
                IconButton(
                    onClick = onResume,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Resume ${entry.title}",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Remove ${entry.title} from library",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AnimeCollectionLibraryCard(
    entry: AnimeCollectionEntry,
    onOpen: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
) {
    val epSubtitle = buildString {
        if (entry.lastWatchedEpisodeNumber > 0) {
            append("Ep ${entry.lastWatchedEpisodeNumber}")
            if (entry.totalEpisodes != null && entry.totalEpisodes > 0) {
                append(" / ${entry.totalEpisodes}")
            }
            if (entry.lastPositionMs > 0L) {
                append(" • ${DurationUtils.formatDurationMs(entry.lastPositionMs)}")
            }
        } else if (entry.totalEpisodes != null && entry.totalEpisodes > 0) {
            append("${entry.totalEpisodes} episodes")
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = "${entry.title}, ${entry.status.label}" }
            .testTag("library_anime_card_${entry.anilistId}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelSizedImage(
                url = entry.coverImageUrl,
                contentDescription = null,
                width = 72.dp,
                height = 104.dp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourcePill(
                        text = "ANIME",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    SourcePill(
                        text = entry.status.label,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (epSubtitle.isNotBlank()) {
                    Text(
                        text = epSubtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!entry.lastWatchedEpisodeId.isNullOrBlank()) {
                IconButton(
                    onClick = onResume,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Resume ${entry.title}",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Remove ${entry.title} from library",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun WatchHistoryTabContent(
    history: List<ContinueWatchingEntry>,
    onResume: (MediaItem) -> Unit,
    onOpenDetails: (MediaItem) -> Unit,
    onRemoveItem: (String) -> Unit,
    onClearAll: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }

    if (history.isEmpty()) {
        LibraryEmptyState(message = "Nothing watched yet. Start playing any movie, series, or anime to build your history.")
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("library_history_list"),
    ) {
        item(key = "history_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${history.size} recently watched",
                    style = MaterialTheme.typography.labelLarge,
                    color = TextSecondary,
                )
                TextButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier.testTag("library_history_clear_button"),
                ) {
                    Text("Clear All", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        items(items = history, key = { "hist_${it.item.mediaKey}" }) { entry ->
            MidnightGlassSurface(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onOpenDetails(entry.item) }
                    .testTag("library_history_card_${entry.item.mediaKey}"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PixelSizedImage(
                        url = entry.item.posterUrl,
                        contentDescription = null,
                        width = 64.dp,
                        height = 92.dp,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = entry.item.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = buildString {
                            if (entry.seasonNumber != null && entry.episodeNumber != null) {
                                append("S${entry.seasonNumber} E${entry.episodeNumber} • ")
                            }
                            if (entry.positionMs > 0L) {
                                append(DurationUtils.formatDurationMs(entry.positionMs))
                            }
                        }
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelMedium,
                                color = TextSecondary,
                            )
                        }
                        if (entry.progressFraction > 0f) {
                            MidnightGradientProgressBar(
                                progress = entry.progressFraction,
                                height = 3.5.dp,
                            )
                        }
                    }
                    IconButton(
                        onClick = { onResume(entry.item) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Resume ${entry.item.title}",
                            tint = Color.White,
                        )
                    }
                    IconButton(
                        onClick = { onRemoveItem(entry.item.mediaKey) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Remove ${entry.item.title} from history",
                            tint = TextSecondary,
                        )
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = MidnightSheet,
            title = { Text("Clear Watch History?", color = TextPrimary) },
            text = { Text("This clears all watched progress stored locally on your device.", color = TextSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        onClearAll()
                    },
                ) { Text("Clear", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.action_cancel), color = TextSecondary)
                }
            },
        )
    }
}

@Composable
private fun LibraryEmptyState(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = OmniIcons.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(44.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
