package com.example.ui.player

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.DurationUtils
import com.example.domain.model.ExternalSubtitleTrack
import com.example.ui.theme.OmniIcons
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Player "More Options" bottom sheet housing Pro Audio DSP (5-Band EQ + BassBoost + LoudnessEnhancer),
 * Video Aspect Ratio & Calibration, A-B Repeat Loop, Sleep Timer, Audio-Only Background mode,
 * PixelCopy Frame Screenshot, External Player Handoff, and Cast / LAN `.m3u8` Bridge.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerMoreOptionsSheet(
    state: PlayerUiState,
    onSelectAspectRatio: (OttAspectRatioMode) -> Unit,
    onSetDspEnabled: (Boolean) -> Unit,
    onSelectDspPreset: (AudioDspPreset) -> Unit,
    onSetDspBand: (Int, Int) -> Unit,
    onSetBassBoost: (Int) -> Unit,
    onSetVolumeBoost: (Int) -> Unit,
    onUpdateCalibration: (contrast: Float, saturation: Float, nightWarmth: Float) -> Unit,
    onResetCalibration: () -> Unit,
    onToggleAbRepeat: () -> Unit,
    onClearAbRepeat: () -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onToggleAudioOnly: () -> Unit,
    onCaptureScreenshot: () -> Unit,
    onLaunchExternalPlayer: () -> Unit,
    onOpenCastSettings: () -> Unit,
    onToggleLanCastBridge: () -> Unit,
    onNotify: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.example.ui.theme.MidnightSheet,
        modifier = Modifier.testTag("player_more_options_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.player_more_options_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            // Quick Power Tools Grid
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = state.isAudioOnlyBackground,
                    onClick = onToggleAudioOnly,
                    label = { Text(stringResource(R.string.player_audio_only_bg)) },
                    leadingIcon = { Icon(OmniIcons.Headphones, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("more_audio_only_chip"),
                )
                FilterChip(
                    selected = state.abRepeat.pointAMs != null,
                    onClick = onToggleAbRepeat,
                    label = {
                        val abLabel = when {
                            state.abRepeat.isActive -> {
                                "A-B: ${DurationUtils.formatDurationMs(state.abRepeat.pointAMs!!)}–${DurationUtils.formatDurationMs(state.abRepeat.pointBMs!!)}"
                            }
                            state.abRepeat.pointAMs != null -> {
                                "Set B (A=${DurationUtils.formatDurationMs(state.abRepeat.pointAMs)})"
                            }
                            else -> stringResource(R.string.player_ab_repeat)
                        }
                        Text(abLabel)
                    },
                    leadingIcon = { Icon(OmniIcons.Repeat, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("more_ab_repeat_chip"),
                )
                if (state.abRepeat.pointAMs != null) {
                    TextButton(onClick = onClearAbRepeat) { Text("Clear A-B") }
                }
                FilterChip(
                    selected = false,
                    onClick = {
                        onCaptureScreenshot()
                        onDismiss()
                    },
                    label = { Text(stringResource(R.string.player_screenshot)) },
                    leadingIcon = { Icon(OmniIcons.Camera, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("more_screenshot_chip"),
                )
                FilterChip(
                    selected = false,
                    onClick = {
                        onLaunchExternalPlayer()
                        onDismiss()
                    },
                    label = { Text(stringResource(R.string.player_external_handoff)) },
                    leadingIcon = { Icon(OmniIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("more_external_player_chip"),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Video Aspect Ratio
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.player_aspect_ratio_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OttAspectRatioMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.aspectRatioMode == mode,
                            onClick = { onSelectAspectRatio(mode) },
                            label = { Text(mode.label) },
                            modifier = Modifier.testTag("aspect_ratio_${mode.name.lowercase()}"),
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Hardware 5-Band Audio DSP & Equalizer
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(OmniIcons.Equalizer, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = stringResource(R.string.player_audio_dsp_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Switch(
                        checked = state.audioDsp.enabled,
                        onCheckedChange = onSetDspEnabled,
                        modifier = Modifier.testTag("dsp_enabled_switch"),
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AudioDspPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = state.audioDsp.preset == preset,
                            onClick = { onSelectDspPreset(preset) },
                            label = { Text(preset.displayName) },
                            modifier = Modifier.testTag("dsp_preset_${preset.name.lowercase()}"),
                        )
                    }
                }

                // 5-Band Sliders (60Hz, 230Hz, 910Hz, 3.6kHz, 14kHz)
                AudioDspController.BAND_LABELS.forEachIndexed { idx, label ->
                    val levelMb = state.audioDsp.bandLevelsMb.getOrElse(idx) { 0 }
                    val db = levelMb / 100f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.width(50.dp),
                        )
                        Slider(
                            value = levelMb.toFloat(),
                            onValueChange = { onSetDspBand(idx, it.roundToInt()) },
                            valueRange = AudioDspController.MIN_BAND_MB.toFloat()..AudioDspController.MAX_BAND_MB.toFloat(),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = String.format(Locale.US, "%+.1fdB", db),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.width(52.dp),
                        )
                    }
                }

                // BassBoost & LoudnessEnhancer Boost (100-200%)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.player_bass_boost),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.width(84.dp),
                    )
                    Slider(
                        value = state.audioDsp.bassBoostStrength.toFloat(),
                        onValueChange = { onSetBassBoost(it.roundToInt()) },
                        valueRange = 0f..AudioDspController.MAX_BASS_STRENGTH.toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${(state.audioDsp.bassBoostStrength / 10)}%",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.width(42.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Loudness",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.width(84.dp),
                    )
                    Slider(
                        value = state.audioDsp.volumeBoostPercent.toFloat(),
                        onValueChange = { onSetVolumeBoost(it.roundToInt()) },
                        valueRange = 100f..200f,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${state.audioDsp.volumeBoostPercent}%",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.width(42.dp),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Video Calibration (Contrast, Saturation, Eye-Care Night Warmth)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(OmniIcons.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = stringResource(R.string.player_video_calibration_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (state.videoCalibration.isModified) {
                        TextButton(onClick = onResetCalibration) { Text("Reset") }
                    }
                }

                CalibrationSliderRow(
                    label = stringResource(R.string.player_contrast),
                    value = state.videoCalibration.contrast,
                    range = 0.5f..1.5f,
                    valueLabel = "${(state.videoCalibration.contrast * 100).roundToInt()}%",
                    onChange = { onUpdateCalibration(it, state.videoCalibration.saturation, state.videoCalibration.nightWarmth) },
                )
                CalibrationSliderRow(
                    label = stringResource(R.string.player_saturation),
                    value = state.videoCalibration.saturation,
                    range = 0.0f..2.0f,
                    valueLabel = "${(state.videoCalibration.saturation * 100).roundToInt()}%",
                    onChange = { onUpdateCalibration(state.videoCalibration.contrast, it, state.videoCalibration.nightWarmth) },
                )
                CalibrationSliderRow(
                    label = stringResource(R.string.player_night_warmth),
                    value = state.videoCalibration.nightWarmth,
                    range = 0.0f..1.0f,
                    valueLabel = "${(state.videoCalibration.nightWarmth * 100).roundToInt()}%",
                    onChange = { onUpdateCalibration(state.videoCalibration.contrast, state.videoCalibration.saturation, it) },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Sleep Timer
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(OmniIcons.Timer, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = stringResource(R.string.player_sleep_timer),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    state.sleepTimerRemainingMs?.let { rem ->
                        Text(
                            text = "(${DurationUtils.formatDurationMs(rem)})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SleepTimerOption.entries.forEach { opt ->
                        FilterChip(
                            selected = state.sleepTimerOption == opt,
                            onClick = { onSelectSleepTimer(opt) },
                            label = { Text(opt.label) },
                            modifier = Modifier.testTag("sleep_timer_${opt.name.lowercase()}"),
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Cast & Ephemeral LAN .m3u8 Bridge
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(OmniIcons.Cast, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = stringResource(R.string.player_cast_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenCastSettings,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("cast_open_settings_button"),
                    ) {
                        Text(stringResource(R.string.player_cast_settings))
                    }
                    Button(
                        onClick = onToggleLanCastBridge,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("cast_lan_bridge_button"),
                    ) {
                        Text(
                            text = if (state.lanCastUrl != null) "Stop LAN Bridge" else stringResource(R.string.player_cast_lan_bridge),
                        )
                    }
                }
                if (!state.lanCastUrl.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = state.lanCastUrl,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    copyTextToClipboard(context, "LAN Cast URL", state.lanCastUrl)
                                    onNotify("Copied LAN stream URL")
                                },
                                modifier = Modifier.testTag("cast_copy_lan_url"),
                            ) {
                                Icon(OmniIcons.Copy, contentDescription = stringResource(R.string.action_copy_link))
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CalibrationSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(96.dp),
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = valueLabel,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(44.dp),
        )
    }
}

/**
 * Upgraded Audio & Subtitles bottom sheet supporting:
 * - Audio/Dubbing track switching (SUB/DUB, provider variants, embedded multi-audio)
 * - Live online subtitle search (OpenSubtitles REST v1 -> keyless Stremio v3 -> Archive.org)
 * - Zero-restart cue binding into Primary OR Secondary Bilingual Dual-Subtitle slot
 * - Fine +/- 100ms & coarse +/- 500ms subtitle sync offset
 * - Local .srt/.vtt file picker & visual appearance settings
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UpgradedAudioSubtitlesSheet(
    state: PlayerUiState,
    audioChoices: List<OttAudioChoice>,
    onSelectAudio: (OttAudioChoice) -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectEmbeddedSubtitle: (EmbeddedSubtitleOption) -> Unit,
    onSearchOnlineSubtitles: (query: String) -> Unit,
    onBindOnlineSubtitle: (track: ExternalSubtitleTrack, isSecondary: Boolean) -> Unit,
    onClearSecondarySubtitle: () -> Unit,
    onPickLocalSubtitle: () -> Unit,
    onAdjustSubtitleOffset: (Long) -> Unit,
    onResetSubtitleOffset: () -> Unit,
    onAdjustAudioSyncOffset: (Long) -> Unit = {},
    onResetAudioSyncOffset: () -> Unit = {},
    onSelectSubtitleSize: (SubtitleSizeOption) -> Unit,
    onSelectSubtitleColor: (SubtitleColorOption) -> Unit,
    onSelectSubtitleBgOpacity: (SubtitleBgOpacityOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember(state.baseTitle) { mutableStateOf(state.baseTitle.ifBlank { state.title }) }
    var bindToSecondarySlot by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.example.ui.theme.MidnightSheet,
        modifier = Modifier.testTag("upgraded_audio_subtitles_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.player_audio_subtitles_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            // Audio / Dubbing Section
            if (audioChoices.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.player_audio_section),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    audioChoices.forEach { choice ->
                        FilterChip(
                            selected = choice.selected,
                            onClick = { onSelectAudio(choice) },
                            label = { Text(choice.label) },
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            // Active Primary & Secondary Bilingual Subtitles Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.player_subtitles_section),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(onClick = onDisableSubtitles) {
                    Text(stringResource(R.string.player_subtitles_off))
                }
            }

            // Embedded / Bundled Subtitle Tracks
            if (state.embeddedSubtitles.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.embeddedSubtitles.forEach { sub ->
                        FilterChip(
                            selected = state.selectedSubtitleLabel == sub.label,
                            onClick = { onSelectEmbeddedSubtitle(sub) },
                            label = { Text(sub.label) },
                        )
                    }
                }
            }

            // Live Online Subtitle Search (OpenSubtitles v1 / v3 / Archive.org) + Bilingual Dual-Subtitle Slot Toggle
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.player_subtitles_search_online),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = !bindToSecondarySlot,
                            onClick = { bindToSecondarySlot = false },
                            label = { Text("Primary") },
                            modifier = Modifier.testTag("subtitle_slot_primary"),
                        )
                        FilterChip(
                            selected = bindToSecondarySlot,
                            onClick = { bindToSecondarySlot = true },
                            label = { Text(stringResource(R.string.player_subtitles_dual_label)) },
                            modifier = Modifier.testTag("subtitle_slot_secondary"),
                        )
                        if (state.secondarySubtitleLabel != null) {
                            TextButton(onClick = onClearSecondarySubtitle) { Text("Clear 2nd") }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(stringResource(R.string.player_subtitle_search_hint)) },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("subtitle_online_search_input"),
                        )
                        IconButton(
                            onClick = { onSearchOnlineSubtitles(searchQuery) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("subtitle_online_search_button"),
                        ) {
                            if (state.isSearchingOnlineSubtitles) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = stringResource(R.string.player_subtitles_search_online),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }

                    val onlineList = state.onlineSubtitleResults.ifEmpty { state.externalSubtitles }
                    if (onlineList.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            onlineList.take(10).forEach { track ->
                                val isSelected = if (bindToSecondarySlot) {
                                    state.secondarySubtitleLabel == track.label
                                } else {
                                    state.selectedSubtitleLabel == track.label
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onBindOnlineSubtitle(track, bindToSecondarySlot) }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = track.label,
                                        style = MaterialTheme.typography.bodyMedium,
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
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Fine +/- 100ms Subtitle Sync Offset
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.player_subtitle_sync_label),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = String.format(Locale.US, "%+d ms", state.subtitleOffsetMs),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("subtitle_offset_ms_value"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val syncPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                    OutlinedButton(
                        onClick = { onAdjustSubtitleOffset(-500L) },
                        contentPadding = syncPadding,
                        modifier = Modifier.weight(1f),
                    ) { Text("-500ms", maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) }
                    OutlinedButton(
                        onClick = { onAdjustSubtitleOffset(-100L) },
                        contentPadding = syncPadding,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("subtitle_offset_minus_100"),
                    ) { Text("-100ms", maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) }
                    OutlinedButton(
                        onClick = onResetSubtitleOffset,
                        contentPadding = syncPadding,
                        modifier = Modifier.weight(0.75f),
                    ) { Text("0", maxLines = 1, softWrap = false) }
                    OutlinedButton(
                        onClick = { onAdjustSubtitleOffset(100L) },
                        contentPadding = syncPadding,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("subtitle_offset_plus_100"),
                    ) { Text("+100ms", maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) }
                    OutlinedButton(
                        onClick = { onAdjustSubtitleOffset(500L) },
                        contentPadding = syncPadding,
                        modifier = Modifier.weight(1f),
                    ) { Text("+500ms", maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) }
                }
            }

            // Compact Bluetooth Audio Sync Offset (-500ms to +500ms in 50ms steps)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.player_audio_sync_label),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = AudioSyncOffsetHelper.formatOffsetLabel(state.audioSyncOffsetMs),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("audio_sync_offset_ms_value"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val syncPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                    OutlinedButton(
                        onClick = { onAdjustAudioSyncOffset(-100L) },
                        contentPadding = syncPadding,
                        modifier = Modifier.weight(1f),
                    ) { Text("-100", maxLines = 1, softWrap = false) }
                    OutlinedButton(
                        onClick = { onAdjustAudioSyncOffset(-AudioSyncOffsetHelper.STEP_MS) },
                        contentPadding = syncPadding,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("audio_sync_minus_50"),
                    ) { Text("-50", maxLines = 1, softWrap = false) }
                    OutlinedButton(
                        onClick = onResetAudioSyncOffset,
                        contentPadding = syncPadding,
                        modifier = Modifier
                            .weight(0.75f)
                            .testTag("audio_sync_reset"),
                    ) { Text("0", maxLines = 1, softWrap = false) }
                    OutlinedButton(
                        onClick = { onAdjustAudioSyncOffset(AudioSyncOffsetHelper.STEP_MS) },
                        contentPadding = syncPadding,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("audio_sync_plus_50"),
                    ) { Text("+50", maxLines = 1, softWrap = false) }
                    OutlinedButton(
                        onClick = { onAdjustAudioSyncOffset(100L) },
                        contentPadding = syncPadding,
                        modifier = Modifier.weight(1f),
                    ) { Text("+100", maxLines = 1, softWrap = false) }
                }
            }

            // Visual Styling & Local File Picker
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SubtitleSizeOption.entries.forEach { size ->
                    FilterChip(
                        selected = state.subtitleStyle.size == size,
                        onClick = { onSelectSubtitleSize(size) },
                        label = { Text(size.label) },
                    )
                }
                SubtitleColorOption.entries.forEach { color ->
                    FilterChip(
                        selected = state.subtitleStyle.color == color,
                        onClick = { onSelectSubtitleColor(color) },
                        label = { Text(color.label) },
                    )
                }
                SubtitleBgOpacityOption.entries.forEach { bg ->
                    FilterChip(
                        selected = state.subtitleStyle.backgroundOpacity == bg,
                        onClick = { onSelectSubtitleBgOpacity(bg) },
                        label = { Text(bg.label) },
                    )
                }
            }

            OutlinedButton(
                onClick = onPickLocalSubtitle,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("subtitle_pick_local_file"),
            ) {
                Text(stringResource(R.string.player_load_local_subtitle))
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}
