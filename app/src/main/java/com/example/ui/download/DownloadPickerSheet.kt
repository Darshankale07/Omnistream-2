package com.example.ui.download

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.Color
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.MidnightSheet
import com.example.ui.theme.OmniIcons

sealed interface DownloadSheetUiState {
    data object Hidden : DownloadSheetUiState
    data class Resolving(val title: String) : DownloadSheetUiState
    data class Ready(val options: DownloadPickerOptions) : DownloadSheetUiState
    data class Error(val title: String, val message: String) : DownloadSheetUiState
}

/**
 * MovieBox-style Material 3 bottom sheet for picking offline video quality
 * (1080p, 720p, 480p, 360p Data Saver, with estimated size if available)
 * and audio language (dub/sub), plus graceful Android 13+ notification permission request.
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
        // Start the download regardless of notification permission grant so offline save is never blocked
        pendingSpec?.let { spec ->
            pendingSpec = null
            onConfirmDownload(spec)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modalState,
        containerColor = MidnightSheet,
        modifier = Modifier.testTag("download_picker_bottom_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = sheetState.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.download_resolving_stream),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is DownloadSheetUiState.Error -> {
                    Text(
                        text = stringResource(R.string.download_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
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
                        mutableStateOf(options.audioChoices.first())
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.download_sheet_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val epBadge = when {
                            options.season != null && options.episode != null -> "S${options.season} E${options.episode} • "
                            options.episode != null -> "Ep ${options.episode} • "
                            else -> ""
                        }
                        Text(
                            text = "$epBadge${options.title}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // Quality Selection
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.download_quality_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        options.qualities.forEach { quality ->
                            val isSelected = selectedQuality.id == quality.id
                            Surface(
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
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
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                        )
                                        if (quality.isDataSaver) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    text = "SAVER",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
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
                                                text = formatBytes(bytes),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = "Selected quality",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Audio Language Selection
                    if (options.audioChoices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.download_audio_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                options.audioChoices.forEach { audio ->
                                    FilterChip(
                                        selected = selectedAudio.id == audio.id,
                                        onClick = { selectedAudio = audio },
                                        label = { Text(audio.label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ),
                                        modifier = Modifier.testTag("download_audio_option_${audio.id}"),
                                    )
                                }
                            }
                        }
                    }

                    if (options.subtitles.isNotEmpty()) {
                        Text(
                            text = "Includes ${options.subtitles.size} offline subtitle track${if (options.subtitles.size > 1) "s" else ""} (.vtt/.srt)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(BrandPrimaryBrush)
                            .clickable(role = Role.Button) {
                                val effectiveUrl = if (options.audioChoices.size > 1 && !selectedAudio.streamUrl.isNullOrBlank()) {
                                    selectedAudio.streamUrl!!
                                } else {
                                    selectedQuality.streamUrl
                                }
                                val effectiveMime = if (options.audioChoices.size > 1 && !selectedAudio.mimeType.isNullOrBlank()) {
                                    selectedAudio.mimeType!!
                                } else {
                                    selectedQuality.mimeType
                                }
                                val effectiveHeaders = selectedAudio.headers?.takeIf {
                                    it.toRequestProperties().isNotEmpty()
                                } ?: options.defaultHeaders

                                val spec = DownloadRequestSpec(
                                    mediaId = options.mediaId,
                                    mediaType = options.mediaType,
                                    mediaSource = options.mediaSource,
                                    title = options.title,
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
                                    subtitles = options.subtitles,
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
