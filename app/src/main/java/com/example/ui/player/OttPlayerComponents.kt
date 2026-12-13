package com.example.ui.player

import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import android.annotation.SuppressLint
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.example.R
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.VideoQualityOption
import com.example.core.DurationUtils
import com.example.data.download.formatBytes
import com.example.data.remote.provider.ServerHealthBadge
import com.example.data.remote.provider.ServerStatusItem
import com.example.data.remote.subtitles.SkipSegment
import com.example.data.remote.subtitles.SkipSegmentType
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.StreamQualityOption
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
enum class OttAspectRatioMode(
    val label: String,
    val resizeMode: Int,
    val forcedAspectRatio: Float? = null,
) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT, null),
    FILL("Fill/Crop", AspectRatioFrameLayout.RESIZE_MODE_ZOOM, null),
    RATIO_16_9("16:9", AspectRatioFrameLayout.RESIZE_MODE_FILL, 16f / 9f),
    RATIO_21_9("21:9", AspectRatioFrameLayout.RESIZE_MODE_FILL, 21f / 9f),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL, null);

    fun next(): OttAspectRatioMode = when (this) {
        FIT -> FILL
        FILL -> RATIO_16_9
        RATIO_16_9 -> RATIO_21_9
        RATIO_21_9 -> STRETCH
        STRETCH -> FIT
    }
}

data class EmbeddedAudioOption(
    val id: String,
    val label: String,
    val languageCode: String?,
    val groupIndex: Int,
    val trackIndex: Int,
    val selected: Boolean,
)

data class EmbeddedVideoQualityOption(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
    val bitrateKbps: Int?,
    val groupIndex: Int,
    val trackIndex: Int,
    val selected: Boolean,
)

sealed interface OttAudioChoice {
    val id: String
    val label: String
    val selected: Boolean

    data class Embedded(val option: EmbeddedAudioOption) : OttAudioChoice {
        override val id: String = "emb_${option.id}"
        override val label: String = option.label
        override val selected: Boolean = option.selected
    }

    data class ProviderVariant(
        val variant: StreamAudioVariant,
        override val selected: Boolean,
    ) : OttAudioChoice {
        override val id: String = "var_${variant.id}"
        override val label: String = variant.label
    }

    data class AnimeMode(
        val track: AnimeAudioTrack,
        override val label: String,
        override val selected: Boolean,
    ) : OttAudioChoice {
        override val id: String = "anime_${track.name}"
    }
}

data class OttEpisodeDrawerItem(
    val id: String,
    val numberLabel: String,
    val title: String,
    val isCurrent: Boolean,
    val isWatched: Boolean = false,
)

/**
 * Custom OTT scrub bar showing buffered progress, played progress, and a floating timestamp preview pill while dragging.
 */
@Composable
fun OttScrubBar(
    positionMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    onSeekTo: (Long) -> Unit,
    skipSegments: List<SkipSegment> = emptyList(),
    modifier: Modifier = Modifier,
) {
    if (durationMs <= 0L) return
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }

    val displayPos = if (isScrubbing) scrubValue.toLong() else positionMs.coerceIn(0L, durationMs)
    val playedFraction = (displayPos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    val bufferedFraction = (bufferedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (isScrubbing) {
            Surface(
                color = Color(0xEC0E0E1A),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFF6C5CE7).copy(alpha = 0.7f)),
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .testTag("player_scrub_timestamp_preview"),
            ) {
                Text(
                    text = "${DurationUtils.formatDurationMs(displayPos)} / ${DurationUtils.formatDurationMs(durationMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            // Base track, buffered progress, chapter markers, and smooth indigo-to-red active fill
            androidx.compose.foundation.Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .testTag("player_scrub_markers_canvas"),
            ) {
                val trackHeight = size.height
                drawRect(
                    color = Color.White.copy(alpha = 0.22f),
                    size = size,
                )
                drawRect(
                    color = Color.White.copy(alpha = 0.48f),
                    size = androidx.compose.ui.geometry.Size(size.width * bufferedFraction, trackHeight),
                )
                skipSegments.forEach { seg ->
                    val startFrac = (seg.startMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val endFrac = (seg.endMs.toFloat() / durationMs.toFloat()).coerceIn(startFrac, 1f)
                    val segWidth = ((endFrac - startFrac) * size.width).coerceAtLeast(3f)
                    val markerColor = when (seg.type) {
                        SkipSegmentType.INTRO -> Color(0xFF38BDF8)
                        SkipSegmentType.RECAP -> Color(0xFFFBBF24)
                        SkipSegmentType.OUTRO -> Color(0xFFA78BFA)
                    }
                    drawRect(
                        color = markerColor,
                        topLeft = androidx.compose.ui.geometry.Offset(startFrac * size.width, 0f),
                        size = androidx.compose.ui.geometry.Size(segWidth, trackHeight),
                    )
                }
                if (playedFraction > 0f) {
                    drawRect(
                        brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                            colors = listOf(Color(0xFF6C5CE7), Color(0xFFE11D48)),
                        ),
                        size = androidx.compose.ui.geometry.Size(size.width * playedFraction, trackHeight),
                    )
                }
            }

            Slider(
                value = displayPos.toFloat().coerceIn(0f, durationMs.toFloat()),
                onValueChange = {
                    isScrubbing = true
                    scrubValue = it
                },
                onValueChangeFinished = {
                    isScrubbing = false
                    onSeekTo(scrubValue.toLong())
                },
                valueRange = 0f..durationMs.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFFE11D48),
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("player_scrub_slider"),
            )
        }
    }
}

/**
 * 3-second floating Undo toast displayed whenever AniSkip / IntroDB auto-skips an intro, recap, or outro.
 */
@Composable
fun OttAutoSkipUndoToast(
    segmentLabel: String,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color(0xEE101726),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
        modifier = modifier.testTag("player_autoskip_undo_toast"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Skipped $segmentLabel",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
            TextButton(
                onClick = onUndo,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("player_autoskip_undo_button"),
            ) {
                Text(
                    text = "Undo",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * Unified Quality Selector dialog combining:
 * - Auto (Adaptive Bitrate)
 * - Real HLS/DASH video tracks exposed by ExoPlayer (`player.currentTracks`) or fallback resolution tiers
 * - Provider-level direct stream variants (`StreamQualityOption`)
 */
@Composable
fun OttQualityDialog(
    selectedQuality: VideoQualityOption,
    selectedQualityLabel: String,
    embeddedVideoTracks: List<EmbeddedVideoQualityOption>,
    providerQualities: List<StreamQualityOption>,
    activeProviderQualityUrl: String?,
    onSelectAuto: () -> Unit,
    onSelectEmbeddedTrack: (EmbeddedVideoQualityOption) -> Unit,
    onSelectFallbackTier: (VideoQualityOption) -> Unit,
    onSelectProviderQuality: (StreamQualityOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val isAutoSelected = selectedQualityLabel.equals("Auto", ignoreCase = true) &&
        embeddedVideoTracks.none { it.selected } &&
        activeProviderQualityUrl == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_quality_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Auto ABR row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            onSelectAuto()
                            onDismiss()
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                        .testTag("quality_option_auto"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.player_quality_auto),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isAutoSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    if (isAutoSelected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Selected",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // Live HLS/DASH tracks from ExoPlayer OR standard fallback tiers
                Text(
                    text = stringResource(R.string.player_quality_adaptive_section),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )

                if (embeddedVideoTracks.isNotEmpty()) {
                    embeddedVideoTracks.forEach { track ->
                        val isSelected = track.selected && !isAutoSelected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSelectEmbeddedTrack(track)
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("quality_embedded_${track.height}p"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = track.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                } else {
                    VideoQualityOption.entries
                        .filter { it != VideoQualityOption.AUTO }
                        .forEach { option ->
                            val selected = selectedQuality == option && activeProviderQualityUrl == null
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onSelectFallbackTier(option)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("quality_option_${option.name.lowercase()}"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                }

                // Provider-level direct stream quality variants (MovieBox / Stremio / Anivexa / Miruro)
                if (providerQualities.size > 1) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = stringResource(R.string.player_quality_provider_section),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    providerQualities.forEachIndexed { idx, variant ->
                        val isSelected = activeProviderQualityUrl != null &&
                            activeProviderQualityUrl == variant.streamUrl
                        val sizeSuffix = variant.sizeBytes?.takeIf { it > 0L }?.let { " • ${formatBytes(it)}" }.orEmpty()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSelectProviderQuality(variant)
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("quality_provider_$idx"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${variant.label}$sizeSuffix",
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/**
 * Unified Audio (Dub / Original / Embedded Multi-Audio) & Subtitles sheet with timing sync and full style controls.
 */
@Composable
fun OttAudioSubtitleDialog(
    audioChoices: List<OttAudioChoice>,
    embeddedSubtitles: List<EmbeddedSubtitleOption>,
    selectedSubtitleLabel: String?,
    subtitleStyle: SubtitleStylePreferences,
    subtitleOffsetMs: Long = 0L,
    isFetchingFallbackSubtitles: Boolean = false,
    onSelectAudio: (OttAudioChoice) -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectSubtitle: (EmbeddedSubtitleOption) -> Unit,
    onPickLocalSubtitle: () -> Unit,
    onAdjustSubtitleOffset: (Long) -> Unit = {},
    onResetSubtitleOffset: () -> Unit = {},
    onSelectSubtitleSize: (SubtitleSizeOption) -> Unit,
    onSelectSubtitleColor: (SubtitleColorOption) -> Unit,
    onSelectSubtitleBgOpacity: (SubtitleBgOpacityOption) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_audio_subtitles_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (audioChoices.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.player_audio_section),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    audioChoices.forEach { choice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSelectAudio(choice)
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("player_audio_choice_${choice.id}"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = choice.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (choice.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (choice.selected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }

                Text(
                    text = stringResource(R.string.player_subtitles_section),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )

                if (isFetchingFallbackSubtitles) {
                    Text(
                        text = stringResource(R.string.player_subtitles_searching_online),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }

                val isOff = selectedSubtitleLabel == null
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            onDisableSubtitles()
                            onDismiss()
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("player_sub_off"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.player_subtitles_off),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isOff) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    if (isOff) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Selected",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                embeddedSubtitles.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onSelectSubtitle(option)
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (option.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (option.selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onPickLocalSubtitle()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("player_pick_subtitle_file_button"),
                ) {
                    Text(stringResource(R.string.player_subtitles_pick_file))
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // Subtitle Timing Offset Controls (-5.0s to +5.0s in 0.5s increments)
                Text(
                    text = stringResource(R.string.player_subtitle_sync_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { onAdjustSubtitleOffset(-SubtitleTimestampShifter.STEP_MS) },
                        enabled = subtitleOffsetMs > SubtitleTimestampShifter.MIN_OFFSET_MS,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("player_sub_offset_minus"),
                    ) {
                        Text("-0.5s")
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("player_sub_offset_value"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = SubtitleTimestampShifter.formatOffsetLabel(subtitleOffsetMs),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (subtitleOffsetMs != 0L) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { onAdjustSubtitleOffset(SubtitleTimestampShifter.STEP_MS) },
                        enabled = subtitleOffsetMs < SubtitleTimestampShifter.MAX_OFFSET_MS,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("player_sub_offset_plus"),
                    ) {
                        Text("+0.5s")
                    }
                    TextButton(
                        onClick = onResetSubtitleOffset,
                        enabled = subtitleOffsetMs != 0L,
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("player_sub_offset_reset"),
                    ) {
                        Text(stringResource(R.string.player_subtitle_sync_reset))
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                SubtitleStyleControls(
                    style = subtitleStyle,
                    onSelectSize = onSelectSubtitleSize,
                    onSelectColor = onSelectSubtitleColor,
                    onSelectBgOpacity = onSelectSubtitleBgOpacity,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
}

/**
 * Clean, zero-manual Switch Server ModalBottomSheet showing only user-friendly server entries
 * (Server 1 • Auto, Server 2 • HD Mirror, Server 3 • Backup, Archive.org Direct, Live TV)
 * with simple Active / Available / Busy indicators and instant tap-to-switch loading feedback.
 */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OttSwitchServerBottomSheet(
    activeProviderId: String?,
    serverStatuses: List<ServerStatusItem>,
    availableServers: List<String>,
    connectingServerName: String?,
    onSelectServer: (serverId: String?, displayName: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val resolvedList = remember(serverStatuses, availableServers, activeProviderId) {
        if (serverStatuses.isNotEmpty()) {
            serverStatuses.map { item ->
                val isSelected = item.isActive ||
                    (!activeProviderId.isNullOrBlank() && item.id.equals(activeProviderId, ignoreCase = true))
                if (isSelected && item.health != ServerHealthBadge.ACTIVE) {
                    item.copy(health = ServerHealthBadge.ACTIVE, isActive = true)
                } else {
                    item
                }
            }
        } else {
            val fallbackIds = (availableServers + listOfNotNull(activeProviderId)).distinct()
            if (fallbackIds.isEmpty()) {
                listOf(
                    ServerStatusItem(
                        id = "server_auto_1",
                        displayName = "Server 1 • Auto",
                        health = ServerHealthBadge.AVAILABLE,
                    ),
                    ServerStatusItem(
                        id = "server_hd_2",
                        displayName = "Server 2 • HD Mirror",
                        health = ServerHealthBadge.AVAILABLE,
                    ),
                    ServerStatusItem(
                        id = "server_backup_3",
                        displayName = "Server 3 • Backup",
                        health = ServerHealthBadge.AVAILABLE,
                    ),
                )
            } else {
                fallbackIds.mapIndexed { idx, id ->
                    val label = when (idx) {
                        0 -> "Server 1 • Auto"
                        1 -> "Server 2 • HD Mirror"
                        2 -> "Server 3 • Backup"
                        else -> "Server ${idx + 1} • Backup"
                    }
                    val isSelected = id.equals(activeProviderId, ignoreCase = true)
                    ServerStatusItem(
                        id = id,
                        displayName = label,
                        health = if (isSelected) ServerHealthBadge.ACTIVE else ServerHealthBadge.AVAILABLE,
                        isActive = isSelected,
                    )
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.example.ui.theme.MidnightSheet,
        modifier = Modifier.testTag("player_switch_server_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.player_switch_server),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.player_switch_server_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Visible live connecting banner
            if (!connectingServerName.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("player_connecting_server_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.player_connecting_to_server, connectingServerName),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            // Clean server list with Active / Available / Busy status indicators
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                resolvedList.forEach { server ->
                    val isSelected = server.isActive || server.health == ServerHealthBadge.ACTIVE
                    val isThisConnecting = connectingServerName != null &&
                        connectingServerName.equals(server.displayName, ignoreCase = true)
                    val (badgeBg, badgeFg) = when (server.health) {
                        ServerHealthBadge.ACTIVE ->
                            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                        ServerHealthBadge.AVAILABLE ->
                            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
                        ServerHealthBadge.BUSY ->
                            Color(0x33FFB74D) to Color(0xFFFFB74D)
                    }

                    Surface(
                        onClick = { onSelectServer(server.id, server.displayName) },
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .testTag("player_server_option_${server.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = server.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )

                            Surface(
                                color = badgeBg,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.testTag("player_server_status_${server.id}"),
                            ) {
                                Text(
                                    text = server.health.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeFg,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }

                            if (isThisConnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Active server",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (resolvedList.size > 1) {
                OutlinedButton(
                    onClick = {
                        onSelectServer(null, "Next Available Mirror")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("player_switch_next_server_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.player_switch_server_auto_next))
                }
            }
        }
    }
}

internal fun isLikelySoftwareGpuEnvironment(): Boolean {
    val fingerprint = Build.FINGERPRINT.orEmpty().lowercase()
    val hardware = Build.HARDWARE.orEmpty().lowercase()
    val model = Build.MODEL.orEmpty().lowercase()
    val product = Build.PRODUCT.orEmpty().lowercase()
    return fingerprint.startsWith("generic") ||
        fingerprint.contains("emulator") ||
        hardware.contains("goldfish") ||
        hardware.contains("ranchu") ||
        hardware.contains("cutf") ||
        model.contains("emulator") ||
        model.contains("android sdk built for") ||
        product.contains("sdk_gphone") ||
        product.contains("emulator")
}

internal fun createHardenedTrailerWebViewClient(
    onRendererGone: (didCrash: Boolean) -> Unit,
    onMainFrameLoadFailed: () -> Unit,
): WebViewClient = object : WebViewClient() {
    override fun shouldOverrideUrlLoading(
        view: WebView?,
        request: WebResourceRequest?,
    ): Boolean {
        val target = request?.url?.toString()
        return !UrlSecurity.isAllowedTrailerWebViewUrl(target)
    }

    override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: WebResourceError?,
    ) {
        if (request?.isForMainFrame == true) {
            AppLogger.w(
                "OttTrailerPlayer",
                "Trailer main frame failed (${error?.errorCode}): ${error?.description}",
            )
            onMainFrameLoadFailed()
        }
    }

    override fun onRenderProcessGone(
        view: WebView?,
        detail: RenderProcessGoneDetail?,
    ): Boolean {
        val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            detail?.didCrash() == true
        } else {
            true
        }
        AppLogger.w(
            "OttTrailerPlayer",
            "WebView renderer process terminated (didCrash=$didCrash); recovering safely without crashing host app",
        )
        safelyDestroyWebView(view)
        onRendererGone(didCrash)
        // Returning true tells Android WebView we handled the crash so the host app process is NOT killed.
        return true
    }
}

private fun safelyDestroyWebView(view: WebView?) {
    if (view == null) return
    runCatching {
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.webChromeClient = null
        view.webViewClient = WebViewClient()
        view.onPause()
        view.removeAllViews()
        view.destroy()
    }
}

/**
 * Hardened in-app Official Trailer player powered by YouTube no-cookie embed over strict HTTPS,
 * displaying a subtle "Playing Official Trailer" pill, Back button, and Switch Server pill.
 *
 * Handles Chromium WebView GPU/renderer crashes gracefully via `onRenderProcessGone` (returning true
 * so the host app never terminates), automatic software-layer fallback on virtualized GPUs, and a
 * clean thumbnail preview recovery card if WebView rendering is unavailable.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OttOfficialTrailerPlayer(
    youtubeVideoId: String,
    title: String,
    onBack: () -> Unit,
    onOpenSwitchServer: () -> Unit,
    embedUrlOverride: String? = null,
    isTrailerMode: Boolean = true,
    applyTopSafePadding: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val safeYoutubeId = remember(youtubeVideoId) {
        UrlSecurity.sanitizeYoutubeVideoIdOrNull(youtubeVideoId)
    }
    val baseUrl = remember { PlaybackMediaRouter.embedOriginBaseUrl() }
    val embedHtml = remember(youtubeVideoId, embedUrlOverride, baseUrl) {
        if (!embedUrlOverride.isNullOrBlank()) {
            PlaybackMediaRouter.buildGenericEmbedHtml(embedUrlOverride)
        } else {
            PlaybackMediaRouter.buildYoutubeEmbedHtml(youtubeVideoId, originUrl = baseUrl)
        }
    }
    val contentKey = remember(youtubeVideoId, embedUrlOverride) {
        embedUrlOverride?.takeIf { it.isNotBlank() } ?: youtubeVideoId
    }
    val thumbnailUrl = remember(safeYoutubeId) {
        safeYoutubeId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var useSoftwareLayer by remember(contentKey) {
        mutableStateOf(isLikelySoftwareGpuEnvironment())
    }
    var rendererFallbackMode by remember(contentKey) { mutableStateOf(false) }
    var reloadNonce by remember(contentKey) { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner, webViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> runCatching { webViewRef?.onPause() }
                Lifecycle.Event.ON_RESUME -> runCatching { webViewRef?.onResume() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(contentKey, useSoftwareLayer, reloadNonce, rendererFallbackMode) {
        onDispose {
            safelyDestroyWebView(webViewRef)
            webViewRef = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("player_official_trailer_container"),
    ) {
        // Dedicated header bar placed ABOVE the WebView (never overlaid on top of YouTube's logo)
        val headerMod = if (applyTopSafePadding) {
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF0F1014))
                .safeDrawingPadding()
                .padding(horizontal = 10.dp, vertical = 6.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF0F1014))
                .padding(horizontal = 10.dp, vertical = 4.dp)
        }

        Row(
            modifier = headerMod.testTag("player_trailer_header_bar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                color = Color(0xFF181A20),
                shape = CircleShape,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("player_trailer_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.details_back_cd),
                        tint = Color.White,
                    )
                }
            }

            Surface(
                color = Color(0xFF181A20),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                modifier = Modifier.testTag("player_official_trailer_pill"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Text(
                        text = stringResource(R.string.player_playing_official_trailer),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Surface(
                onClick = onOpenSwitchServer,
                color = Color(0xFF181A20),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .testTag("player_trailer_switch_server_button"),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.player_switch_server),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (embedHtml != null && !rendererFallbackMode) {
                key(contentKey, useSoftwareLayer, reloadNonce) {
                    AndroidView(
                        factory = { ctx ->
                            val created = runCatching {
                                WebView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    setBackgroundColor(android.graphics.Color.BLACK)
                                    // Hardware accelerated on real devices; software fallback on virtual GPUs without render nodes
                                    setLayerType(
                                        if (useSoftwareLayer) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_HARDWARE,
                                        null,
                                    )
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        setRendererPriorityPolicy(
                                            WebView.RENDERER_PRIORITY_IMPORTANT,
                                            /* waivedWhenNotVisible = */ false,
                                        )
                                    }
                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        mediaPlaybackRequiresUserGesture = false
                                        allowFileAccess = false
                                        allowContentAccess = false
                                        setSupportMultipleWindows(false)
                                        javaScriptCanOpenWindowsAutomatically = false
                                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                        cacheMode = WebSettings.LOAD_DEFAULT
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onCreateWindow(
                                            view: WebView?,
                                            isDialog: Boolean,
                                            isUserGesture: Boolean,
                                            resultMsg: android.os.Message?,
                                        ): Boolean = false // Strictly block popups
                                    }
                                    webViewClient = createHardenedTrailerWebViewClient(
                                        onRendererGone = { _ ->
                                            webViewRef = null
                                            if (!useSoftwareLayer) {
                                                useSoftwareLayer = true
                                            } else {
                                                rendererFallbackMode = true
                                            }
                                        },
                                        onMainFrameLoadFailed = {
                                            rendererFallbackMode = true
                                        },
                                    )
                                    tag = contentKey
                                    loadDataWithBaseURL(baseUrl, embedHtml, "text/html", "UTF-8", null)
                                    webViewRef = this
                                }
                            }.getOrElse { err ->
                                AppLogger.w("OttTrailerPlayer", "WebView initialization failed", err)
                                rendererFallbackMode = true
                                View(ctx).apply {
                                    setBackgroundColor(android.graphics.Color.BLACK)
                                }
                            }
                            created
                        },
                        update = { view ->
                            if (view is WebView && view.tag != contentKey) {
                                view.tag = contentKey
                                view.loadDataWithBaseURL(baseUrl, embedHtml, "text/html", "UTF-8", null)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                // Graceful fallback preview when Chromium renderer cannot initialize on headless/virtual GPUs
                Card(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .widthIn(max = 460.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .testTag("player_trailer_fallback_card"),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE121722)),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (thumbnailUrl != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF0A0D14)),
                                contentAlignment = Alignment.Center,
                            ) {
                                AsyncImage(
                                    model = thumbnailUrl,
                                    contentDescription = title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Surface(
                                    color = Color(0xBB090B10),
                                    shape = CircleShape,
                                    modifier = Modifier.size(52.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = stringResource(R.string.player_trailer_reload),
                                            tint = Color.White,
                                            modifier = Modifier.size(28.dp),
                                        )
                                    }
                                }
                            }
                        }

                        Text(
                            text = title.ifBlank { stringResource(R.string.player_playing_official_trailer) },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.player_trailer_renderer_fallback_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFD0D8E8),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = {
                                    useSoftwareLayer = true
                                    rendererFallbackMode = false
                                    reloadNonce += 1
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("player_trailer_reload_button"),
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.player_trailer_reload))
                            }
                            OutlinedButton(
                                onClick = onOpenSwitchServer,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("player_trailer_fallback_switch_server_button"),
                            ) {
                                Text(stringResource(R.string.player_switch_server), color = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * In-player Episodes Drawer modal allowing quick episode or season jumping without leaving fullscreen.
 */
@Composable
fun OttEpisodesDrawerDialog(
    seasons: List<Int> = emptyList(),
    selectedSeason: Int? = null,
    episodes: List<OttEpisodeDrawerItem>,
    onSelectSeason: (Int) -> Unit = {},
    onSelectEpisode: (OttEpisodeDrawerItem) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_episodes_drawer_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (seasons.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(seasons, key = { "drawer_season_$it" }) { seasonNum ->
                            FilterChip(
                                selected = selectedSeason == seasonNum,
                                onClick = { onSelectSeason(seasonNum) },
                                label = { Text("S$seasonNum") },
                            )
                        }
                    }
                }
                if (episodes.isEmpty()) {
                    Text(
                        text = stringResource(R.string.details_no_episodes_season),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                        modifier = Modifier.testTag("player_episodes_drawer_list"),
                    ) {
                        items(episodes, key = { it.id }) { ep ->
                            Surface(
                                onClick = {
                                    onSelectEpisode(ep)
                                    onDismiss()
                                },
                                color = if (ep.isCurrent) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = if (ep.isCurrent) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    null
                                },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = ep.numberLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = ep.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (ep.isCurrent) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Playing",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    } else if (ep.isWatched) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = "Watched",
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/**
 * Automatic binge-watching "Next Episode in 10s" overlay shown during the final 15 seconds of an episode.
 */
@Composable
fun OttNextEpisodeCountdownCard(
    nextEpisodeTitle: String,
    onPlayNow: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var secondsLeft by remember(nextEpisodeTitle) { mutableIntStateOf(10) }

    LaunchedEffect(nextEpisodeTitle) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft -= 1
        }
        onPlayNow()
    }

    Card(
        modifier = modifier
            .width(268.dp)
            .testTag("player_next_episode_countdown_card"),
        colors = CardDefaults.cardColors(containerColor = Color(0xEE121722)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.player_next_episode_in, secondsLeft),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = nextEpisodeTitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LinearProgressIndicator(
                progress = { (10 - secondsLeft) / 10f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.White.copy(alpha = 0.2f),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .testTag("player_next_ep_cancel_button"),
                ) {
                    Text(stringResource(R.string.action_cancel), color = Color.White)
                }
                Button(
                    onClick = onPlayNow,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .testTag("player_next_ep_play_now_button"),
                ) {
                    Text(stringResource(R.string.player_play_now))
                }
            }
        }
    }
}

/**
 * Clean, user-friendly in-app Stream Unavailable card with Retry & Switch Server (never shows raw errors or external redirects).
 */
@Composable
fun OttStreamUnavailableCard(
    onRetry: () -> Unit,
    onSwitchServer: () -> Unit,
    onBack: () -> Unit,
    showSwitchServer: Boolean = true,
    isOffline: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .testTag("player_stream_unavailable_card"),
        colors = CardDefaults.cardColors(containerColor = Color(0xEE121722)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(
                    if (isOffline) R.string.player_offline_title else R.string.player_stream_unavailable_title,
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                text = stringResource(
                    if (isOffline) R.string.player_offline_body else R.string.player_stream_unavailable_body,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFD0D8E8),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("player_unavailable_retry_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_retry))
                }
                if (showSwitchServer) {
                    OutlinedButton(
                        onClick = onSwitchServer,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("player_unavailable_switch_server_button"),
                    ) {
                        Text(stringResource(R.string.player_switch_server), color = Color.White)
                    }
                }
            }
            TextButton(
                onClick = onBack,
                modifier = Modifier
                    .height(44.dp)
                    .testTag("player_error_back_button"),
            ) {
                Text("Go Back", color = Color(0xFFAAB8D0))
            }
        }
    }
}
