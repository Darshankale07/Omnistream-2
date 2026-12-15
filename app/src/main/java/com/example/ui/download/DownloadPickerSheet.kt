package com.example.ui.download

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.download.DownloadPickerOptions
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.formatBytes
import com.example.domain.model.ExternalSubtitleTrack
import com.example.ui.theme.OmniIcons

sealed interface DownloadSheetUiState {
    data object Hidden : DownloadSheetUiState
    data class Resolving(val title: String) : DownloadSheetUiState
    data class Ready(val options: DownloadPickerOptions) : DownloadSheetUiState
    data class Error(val title: String, val message: String) : DownloadSheetUiState
}

private val SheetNavyBg = Color(0xFF0E0E1A)
private val SheetCardBg = Color(0xFF17182B)
private val AccentIndigo = Color(0xFF6C5CE7)
private val AccentViolet = Color(0xFF8B5CF6)
private val DownloadCtaBrush = Brush.horizontalGradient(listOf(AccentIndigo, AccentViolet))

/**
 * Dark midnight-navy (`#0E0E1A`) & purple-indigo (`#6C5CE7`/`#8B5CF6`) bottom sheet for picking:
 * - Video Quality (`1080p`, `720p`, `480p (Data Saver)`) with estimated size when available
 * - Audio Track (defaulting to **Hindi** whenever available — embedded or standalone audio)
 * - Offline Subtitle track (`.srt` / `.vtt` / `.ass`) saved into app-private storage
 * - First-tap Android 13+ `POST_NOTIFICATIONS` permission prompt
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadPickerBottomSheet(
    sheetState: DownloadSheetUiState,
    onDismiss: () -> Unit,
    onConfirmDownload: (DownloadRequestSpec) -> Unit,
) {
    if (sheetState is DownloadSheetUiState.Hidden) return

    val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    var pendingSpec by remember { mutableStateOf<DownloadRequestSpec?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        pendingSpec?.let { spec ->
            pendingSpec = null
            onConfirmDownload(spec)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modalState,
        containerColor = SheetNavyBg,
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = Modifier.testTag("download_picker_bottom_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (sheetState) {
                DownloadSheetUiState.Hidden -> Unit

                is DownloadSheetUiState.Resolving -> {
                    Text(
                        text = stringResource(R.string.download_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = sheetState.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFA0A3BD),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 22.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            color = AccentViolet,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.download_resolving_stream),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFA0A3BD),
                        )
                    }
                }

                is DownloadSheetUiState.Error -> {
                    Text(
                        text = stringResource(R.string.download_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    if (sheetState.title.isNotBlank()) {
                        Text(
                            text = sheetState.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFA0A3BD),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = sheetState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                is DownloadSheetUiState.Ready -> {
                    val options = sheetState.options
                    var selectedQuality by remember(options) {
                        mutableStateOf(
                            options.qualities.firstOrNull { it.label.contains("720", ignoreCase = true) }
                                ?: options.qualities.first(),
                        )
                    }
                    var selectedAudio by remember(options) {
                        mutableStateOf(
                            options.audioChoices.firstOrNull {
                                it.isHindi || it.label.contains("hindi", ignoreCase = true)
                            } ?: options.audioChoices.first(),
                        )
                    }
                    var selectedSubtitle by remember(options) {
                        mutableStateOf<ExternalSubtitleTrack?>(
                            options.subtitles.firstOrNull {
                                it.language.equals("en", ignoreCase = true) ||
                                    it.label.contains("english", ignoreCase = true)
                            } ?: options.subtitles.firstOrNull(),
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.download_sheet_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        val epBadge = when {
                            options.season != null && options.episode != null -> "S${options.season} E${options.episode} • "
                            options.episode != null -> "Ep ${options.episode} • "
                            else -> ""
                        }
                        Text(
                            text = "$epBadge${options.title}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFA0A3BD),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // 1. Video Quality Selection
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.download_quality_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(0xFFA0A3BD),
                        )
                        options.qualities.forEach { quality ->
                            val isSelected = selectedQuality.id == quality.id
                            Surface(
                                color = if (isSelected) AccentIndigo.copy(alpha = 0.22f) else SheetCardBg,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) AccentViolet else Color(0x26FFFFFF),
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(role = Role.RadioButton) { selectedQuality = quality }
                                    .testTag("download_quality_option_${quality.id}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = quality.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) Color.White else Color(0xFFE2E4F5),
                                        )
                                        if (quality.isDataSaver) {
                                            Surface(
                                                color = AccentViolet.copy(alpha = 0.22f),
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    text = "DATA SAVER",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Color(0xFFD8B4FE),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        quality.estimatedBytes?.takeIf { it > 0L }?.let { bytes ->
                                            Text(
                                                text = "~${formatBytes(bytes)}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color(0xFFA0A3BD),
                                            )
                                        }
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = "Selected quality",
                                                tint = AccentViolet,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 2. Audio Track Selection (defaults to Hindi whenever available)
                    if (options.audioChoices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.download_audio_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color(0xFFA0A3BD),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                options.audioChoices.forEach { audio ->
                                    val isSelected = selectedAudio.id == audio.id
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = { selectedAudio = audio },
                                        label = {
                                            Text(
                                                text = audio.label,
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = SheetCardBg,
                                            labelColor = Color(0xFFD1D5EE),
                                            selectedContainerColor = AccentIndigo.copy(alpha = 0.35f),
                                            selectedLabelColor = Color.White,
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = isSelected,
                                            borderColor = Color(0x26FFFFFF),
                                            selectedBorderColor = AccentViolet,
                                        ),
                                        modifier = Modifier.testTag("download_audio_option_${audio.id}"),
                                    )
                                }
                            }
                        }
                    }

                    // 3. Offline Subtitle Track Selection (.srt / .vtt / .ass)
                    if (options.subtitles.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.download_subtitle_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color(0xFFA0A3BD),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FilterChip(
                                    selected = selectedSubtitle == null,
                                    onClick = { selectedSubtitle = null },
                                    label = { Text(stringResource(R.string.download_subtitle_none)) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = SheetCardBg,
                                        labelColor = Color(0xFFD1D5EE),
                                        selectedContainerColor = AccentIndigo.copy(alpha = 0.35f),
                                        selectedLabelColor = Color.White,
                                    ),
                                    modifier = Modifier.testTag("download_subtitle_option_none"),
                                )
                                options.subtitles.take(8).forEachIndexed { idx, sub ->
                                    val isSubSelected = selectedSubtitle?.url == sub.url
                                    FilterChip(
                                        selected = isSubSelected,
                                        onClick = { selectedSubtitle = sub },
                                        label = { Text(sub.label.ifBlank { sub.language ?: "Subtitle ${idx + 1}" }) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = SheetCardBg,
                                            labelColor = Color(0xFFD1D5EE),
                                            selectedContainerColor = AccentIndigo.copy(alpha = 0.35f),
                                            selectedLabelColor = Color.White,
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = isSubSelected,
                                            borderColor = Color(0x26FFFFFF),
                                            selectedBorderColor = AccentViolet,
                                        ),
                                        modifier = Modifier.testTag("download_subtitle_option_$idx"),
                                    )
                                }
                            }
                        }
                    }

                    // Start Download CTA
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(DownloadCtaBrush)
                            .clickable(role = Role.Button) {
                                val useAudioStreamUrl = options.audioChoices.size > 1 &&
                                    selectedAudio.standaloneAudioUrl.isNullOrBlank() &&
                                    !selectedAudio.streamUrl.isNullOrBlank() &&
                                    selectedAudio.streamKeys.isEmpty()
                                val effectiveUrl = if (useAudioStreamUrl) {
                                    selectedAudio.streamUrl!!
                                } else {
                                    selectedQuality.streamUrl
                                }
                                val effectiveMime = if (useAudioStreamUrl && !selectedAudio.mimeType.isNullOrBlank()) {
                                    selectedAudio.mimeType!!
                                } else {
                                    selectedQuality.mimeType
                                }
                                val effectiveHeaders = selectedAudio.headers?.takeIf {
                                    it.toRequestProperties().isNotEmpty()
                                } ?: options.defaultHeaders
                                val combinedKeys = (selectedQuality.streamKeys + selectedAudio.streamKeys).distinct()
                                val chosenSubs = listOfNotNull(selectedSubtitle)

                                val spec = DownloadRequestSpec(
                                    mediaId = options.mediaId,
                                    mediaType = options.mediaType,
                                    mediaSource = options.mediaSource,
                                    title = options.title,
                                    seriesTitle = options.seriesTitle,
                                    season = options.season,
                                    episode = options.episode,
                                    episodeId = options.episodeId,
                                    posterUrl = options.posterUrl,
                                    streamUrl = effectiveUrl,
                                    mimeType = effectiveMime,
                                    qualityLabel = selectedQuality.label,
                                    audioLanguage = selectedAudio.label,
                                    estimatedBytes = selectedQuality.estimatedBytes ?: 0L,
                                    headers = effectiveHeaders,
                                    customHeaders = options.customHeaders,
                                    subtitles = chosenSubs,
                                    standaloneAudioUrl = selectedAudio.standaloneAudioUrl,
                                    streamKeys = combinedKeys,
                                )

                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    pendingSpec = spec
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    onConfirmDownload(spec)
                                }
                            }
                            .testTag("download_start_confirm_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = OmniIcons.Download,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.download_start_cta),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}
