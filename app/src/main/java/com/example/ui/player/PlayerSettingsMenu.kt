package com.example.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.example.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.VideoQualityOption
import com.example.domain.model.StreamQualityOption
import com.example.ui.theme.GlassSpecularBorderBrush
import com.example.ui.theme.MidnightCardGlass
import com.example.ui.theme.MidnightSheet
import com.example.ui.theme.OmniIcons
import java.util.Locale
import kotlin.math.roundToInt

enum class PlayerSettingsPage {
    MAIN,
    QUALITY,
    AUDIO_SUBTITLES,
    SPEED,
    SWITCH_SERVER,
}

data class QualityPresetOption(
    val id: String,
    val title: String,
    val dataRateHint: String,
    val fallbackTier: VideoQualityOption,
)

object PlayerSettingsCatalog {
    val qualityPresets: List<QualityPresetOption> = listOf(
        QualityPresetOption("auto", "Auto", "Adapts to your connection", VideoQualityOption.AUTO),
        QualityPresetOption("1080p", "Full HD 1080p", "~1.5 GB/hr", VideoQualityOption.P1080),
        QualityPresetOption("720p", "HD 720p", "~700 MB/hr", VideoQualityOption.P720),
        QualityPresetOption("480p", "SD 480p", "~350 MB/hr", VideoQualityOption.P480),
        QualityPresetOption("data_saver", "Data Saver", "~180 MB/hr", VideoQualityOption.P360),
    )

    val speedOptions: List<Float> = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    val bandFreqLabelsHz: List<String> = listOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")

    fun formatSpeedLabel(speed: Float): String =
        if (speed == 1.0f || speed == 2.0f) "${speed.toInt()}x" else "${speed}x"

    fun buildAudioSubtitleSummary(state: PlayerUiState): String {
        val audio = when {
            state.isAnime && state.animeAudioTrack == AnimeAudioTrack.HINDI -> "Hindi"
            state.isAnime && state.animeAudioTrack == AnimeAudioTrack.DUB -> "English"
            state.isAnime && state.animeAudioTrack == AnimeAudioTrack.SUB -> "Japanese"
            state.embeddedAudioTracks.any { it.selected } ->
                state.embeddedAudioTracks.first { it.selected }.label
            else -> "Default"
        }
        val subtitle = state.selectedSubtitleLabel?.takeIf { it.isNotBlank() } ?: "Off"
        return "$audio • $subtitle"
    }

    fun buildQualitySummary(state: PlayerUiState): String =
        if (state.selectedQuality == VideoQualityOption.AUTO && state.selectedQualityLabel != "Auto") {
            "Auto • ${state.selectedQualityLabel}"
        } else {
            state.selectedQualityLabel
        }
}

/**
 * Clean, decluttered JioHotstar-style Player Settings Menu:
 * - Portrait: Compact modal bottom sheet (max ~55% screen height, frosted Midnight Glass).
 * - Landscape Fullscreen: Sleek right-side floating glass drawer (~340.dp wide).
 * - Default view exposes only essential streaming settings (Quality, Audio & Subtitles,
 *   Speed, Screen Fit, Switch Server) with retained power-user tools tucked inside
 *   a collapsed "Advanced" expandable section.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSettingsMenu(
    state: PlayerUiState,
    isLandscapeDrawer: Boolean,
    initialPage: PlayerSettingsPage = PlayerSettingsPage.MAIN,
    audioChoices: List<OttAudioChoice>,
    onSelectAutoQuality: () -> Unit,
    onSelectFallbackQuality: (VideoQualityOption) -> Unit,
    onSelectEmbeddedVideoTrack: (EmbeddedVideoQualityOption) -> Unit,
    onSelectProviderQuality: (StreamQualityOption) -> Unit,
    onSelectAudio: (OttAudioChoice) -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectEmbeddedSubtitle: (EmbeddedSubtitleOption) -> Unit,
    onOpenFullSubtitleStyleAndSync: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectAspectRatio: (OttAspectRatioMode) -> Unit,
    onSelectServer: (String?, String) -> Unit,
    onSetDspEnabled: (Boolean) -> Unit,
    onSelectDspPreset: (AudioDspPreset) -> Unit,
    onSetDspBand: (Int, Int) -> Unit,
    onSetBassBoost: (Int) -> Unit,
    onSetVolumeBoost: (Int) -> Unit,
    onUpdateCalibration: (contrast: Float, saturation: Float, nightWarmth: Float) -> Unit,
    onResetCalibration: () -> Unit,
    onToggleAbRepeat: () -> Unit,
    onClearAbRepeat: () -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit = {},
    onToggleAudioOnly: () -> Unit,
    onCaptureScreenshot: () -> Unit,
    onLaunchExternalPlayer: () -> Unit,
    onOpenCastSettings: () -> Unit,
    onToggleLanCastBridge: () -> Unit,
    onOpenWatchParty: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    var activePage by remember(initialPage) { mutableStateOf(initialPage) }

    val renderContent: @Composable () -> Unit = {
        PlayerSettingsContent(
            state = state,
            activePage = activePage,
            onNavigate = { activePage = it },
            audioChoices = audioChoices,
            onSelectAutoQuality = {
                onSelectAutoQuality()
                onDismiss()
            },
            onSelectFallbackQuality = { tier ->
                onSelectFallbackQuality(tier)
                onDismiss()
            },
            onSelectEmbeddedVideoTrack = { track ->
                onSelectEmbeddedVideoTrack(track)
                onDismiss()
            },
            onSelectProviderQuality = { quality ->
                onSelectProviderQuality(quality)
                onDismiss()
            },
            onSelectAudio = onSelectAudio,
            onDisableSubtitles = onDisableSubtitles,
            onSelectEmbeddedSubtitle = onSelectEmbeddedSubtitle,
            onOpenFullSubtitleStyleAndSync = {
                onDismiss()
                onOpenFullSubtitleStyleAndSync()
            },
            onSelectSpeed = {
                onSelectSpeed(it)
                onDismiss()
            },
            onSelectAspectRatio = onSelectAspectRatio,
            onSelectServer = { id, name ->
                onSelectServer(id, name)
                onDismiss()
            },
            onSetDspEnabled = onSetDspEnabled,
            onSelectDspPreset = onSelectDspPreset,
            onSetDspBand = onSetDspBand,
            onSetBassBoost = onSetBassBoost,
            onSetVolumeBoost = onSetVolumeBoost,
            onUpdateCalibration = onUpdateCalibration,
            onResetCalibration = onResetCalibration,
            onToggleAbRepeat = onToggleAbRepeat,
            onClearAbRepeat = onClearAbRepeat,
            onToggleAudioOnly = onToggleAudioOnly,
            onCaptureScreenshot = {
                onCaptureScreenshot()
                onDismiss()
            },
            onLaunchExternalPlayer = {
                onLaunchExternalPlayer()
                onDismiss()
            },
            onOpenCastSettings = onOpenCastSettings,
            onToggleLanCastBridge = onToggleLanCastBridge,
            onOpenWatchParty = {
                onDismiss()
                onOpenWatchParty()
            },
            onClose = onDismiss,
        )
    }

    if (isLandscapeDrawer) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("player_settings_landscape_overlay"),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x55000000))
                    .clickable(onClick = onDismiss),
            )
            Surface(
                color = MidnightCardGlass.copy(alpha = 0.94f),
                shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
                border = BorderStroke(1.dp, GlassSpecularBorderBrush),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(340.dp)
                    .fillMaxHeight()
                    .safeDrawingPadding()
                    .testTag("player_settings_menu"),
            ) {
                renderContent()
            }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = MidnightCardGlass,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier.testTag("player_settings_menu"),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val cappedHeight = (maxHeight * 0.58f).coerceIn(300.dp, 480.dp)
                Surface(
                    color = MidnightCardGlass,
                    border = BorderStroke(1.dp, GlassSpecularBorderBrush),
                    shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = cappedHeight)
                        .navigationBarsPadding(),
                ) {
                    renderContent()
                }
            }
        }
    }
}

@Composable
internal fun PlayerSettingsContent(
    state: PlayerUiState,
    activePage: PlayerSettingsPage,
    onNavigate: (PlayerSettingsPage) -> Unit,
    audioChoices: List<OttAudioChoice>,
    onSelectAutoQuality: () -> Unit,
    onSelectFallbackQuality: (VideoQualityOption) -> Unit,
    onSelectEmbeddedVideoTrack: (EmbeddedVideoQualityOption) -> Unit,
    onSelectProviderQuality: (StreamQualityOption) -> Unit,
    onSelectAudio: (OttAudioChoice) -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectEmbeddedSubtitle: (EmbeddedSubtitleOption) -> Unit,
    onOpenFullSubtitleStyleAndSync: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectAspectRatio: (OttAspectRatioMode) -> Unit,
    onSelectServer: (String?, String) -> Unit,
    onSetDspEnabled: (Boolean) -> Unit,
    onSelectDspPreset: (AudioDspPreset) -> Unit,
    onSetDspBand: (Int, Int) -> Unit,
    onSetBassBoost: (Int) -> Unit,
    onSetVolumeBoost: (Int) -> Unit,
    onUpdateCalibration: (contrast: Float, saturation: Float, nightWarmth: Float) -> Unit,
    onResetCalibration: () -> Unit,
    onToggleAbRepeat: () -> Unit,
    onClearAbRepeat: () -> Unit,
    onToggleAudioOnly: () -> Unit,
    onCaptureScreenshot: () -> Unit,
    onLaunchExternalPlayer: () -> Unit,
    onOpenCastSettings: () -> Unit,
    onToggleLanCastBridge: () -> Unit,
    onOpenWatchParty: () -> Unit,
    onClose: () -> Unit,
) {
    AnimatedContent(
        targetState = activePage,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "player_settings_level",
    ) { page ->
        when (page) {
            PlayerSettingsPage.MAIN -> PlayerSettingsMainLevel(
                state = state,
                onNavigate = onNavigate,
                onSelectAspectRatio = onSelectAspectRatio,
                onSetDspEnabled = onSetDspEnabled,
                onSelectDspPreset = onSelectDspPreset,
                onSetDspBand = onSetDspBand,
                onSetBassBoost = onSetBassBoost,
                onSetVolumeBoost = onSetVolumeBoost,
                onUpdateCalibration = onUpdateCalibration,
                onResetCalibration = onResetCalibration,
                onToggleAbRepeat = onToggleAbRepeat,
                onClearAbRepeat = onClearAbRepeat,
                onToggleAudioOnly = onToggleAudioOnly,
                onCaptureScreenshot = onCaptureScreenshot,
                onLaunchExternalPlayer = onLaunchExternalPlayer,
                onOpenCastSettings = onOpenCastSettings,
                onToggleLanCastBridge = onToggleLanCastBridge,
                onOpenWatchParty = onOpenWatchParty,
                onClose = onClose,
            )

            PlayerSettingsPage.QUALITY -> PlayerSettingsQualityPage(
                state = state,
                onBack = { onNavigate(PlayerSettingsPage.MAIN) },
                onSelectAuto = onSelectAutoQuality,
                onSelectFallbackTier = onSelectFallbackQuality,
                onSelectEmbeddedTrack = onSelectEmbeddedVideoTrack,
                onSelectProviderQuality = onSelectProviderQuality,
            )

            PlayerSettingsPage.AUDIO_SUBTITLES -> PlayerSettingsAudioSubtitlesPage(
                state = state,
                audioChoices = audioChoices,
                onBack = { onNavigate(PlayerSettingsPage.MAIN) },
                onSelectAudio = onSelectAudio,
                onDisableSubtitles = onDisableSubtitles,
                onSelectEmbeddedSubtitle = onSelectEmbeddedSubtitle,
                onOpenSubtitleStyleAndSync = onOpenFullSubtitleStyleAndSync,
            )

            PlayerSettingsPage.SPEED -> PlayerSettingsSpeedPage(
                currentSpeed = state.playbackSpeed,
                onBack = { onNavigate(PlayerSettingsPage.MAIN) },
                onSelectSpeed = onSelectSpeed,
            )

            PlayerSettingsPage.SWITCH_SERVER -> PlayerSettingsServerPage(
                state = state,
                onBack = { onNavigate(PlayerSettingsPage.MAIN) },
                onSelectServer = onSelectServer,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerSettingsMainLevel(
    state: PlayerUiState,
    onNavigate: (PlayerSettingsPage) -> Unit,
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
    onToggleAudioOnly: () -> Unit,
    onCaptureScreenshot: () -> Unit,
    onLaunchExternalPlayer: () -> Unit,
    onOpenCastSettings: () -> Unit,
    onToggleLanCastBridge: () -> Unit,
    onOpenWatchParty: () -> Unit,
    onClose: () -> Unit,
) {
    val mirrorCount = maxOf(state.serverStatuses.size, state.availableServers.size)
    val showServerRow = state.supportsServerSwitch && mirrorCount > 1
    var advancedExpanded by remember { mutableStateOf(false) }
    var tuningExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("player_settings_level1"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("player_settings_close_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (!state.isLive) {
            PlayerSettingsRow(
                icon = OmniIcons.HighQuality,
                title = "Video Quality",
                valueLabel = PlayerSettingsCatalog.buildQualitySummary(state),
                onClick = { onNavigate(PlayerSettingsPage.QUALITY) },
                testTag = "settings_row_quality",
            )
        }

        PlayerSettingsRow(
            icon = OmniIcons.Subtitles,
            title = "Audio & Subtitles",
            valueLabel = PlayerSettingsCatalog.buildAudioSubtitleSummary(state),
            onClick = { onNavigate(PlayerSettingsPage.AUDIO_SUBTITLES) },
            testTag = "settings_row_audio_subtitles",
        )

        if (!state.isLive) {
            PlayerSettingsRow(
                icon = OmniIcons.Speed,
                title = "Playback Speed",
                valueLabel = PlayerSettingsCatalog.formatSpeedLabel(state.playbackSpeed),
                onClick = { onNavigate(PlayerSettingsPage.SPEED) },
                testTag = "settings_row_speed",
            )
        }

        // Screen Fit compact 3-option pill row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .testTag("settings_row_screen_fit"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = OmniIcons.Fullscreen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Screen Fit",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val fitOptions = listOf(
                    OttAspectRatioMode.FIT to "Fit",
                    OttAspectRatioMode.STRETCH to "Fill",
                    OttAspectRatioMode.FILL to "Zoom",
                )
                fitOptions.forEach { (mode, shortLabel) ->
                    val selected = state.aspectRatioMode == mode
                    Surface(
                        onClick = { onSelectAspectRatio(mode) },
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                        } else {
                            MidnightSheet
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else Color(0x1FFFFFFF),
                        ),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("screen_fit_pill_${shortLabel.lowercase(Locale.US)}"),
                    ) {
                        Text(
                            text = shortLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = Color(0x18FFFFFF),
        )

        // Collapsed "Advanced" expandable section (hides EQ, Video Calibration & utility tools by default)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { advancedExpanded = !advancedExpanded }
                .padding(horizontal = 8.dp, vertical = 12.dp)
                .testTag("settings_advanced_toggle"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Advanced",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Icon(
                imageVector = if (advancedExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (advancedExpanded) "Collapse Advanced" else "Expand Advanced",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }

        AnimatedVisibility(visible = advancedExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .testTag("settings_advanced_content"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.isAudioOnlyBackground,
                        onClick = onToggleAudioOnly,
                        label = { Text("Audio-Only") },
                        leadingIcon = { Icon(OmniIcons.Headphones, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("more_tools_audio_only"),
                    )
                    FilterChip(
                        selected = state.abRepeat.pointAMs != null,
                        onClick = onToggleAbRepeat,
                        label = {
                            Text(
                                when {
                                    state.abRepeat.isActive -> "A-B Active"
                                    state.abRepeat.pointAMs != null -> "Set B"
                                    else -> "A-B Repeat"
                                },
                            )
                        },
                        leadingIcon = { Icon(OmniIcons.Repeat, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("more_tools_ab_repeat"),
                    )
                    if (state.abRepeat.pointAMs != null) {
                        TextButton(onClick = onClearAbRepeat) { Text("Clear A-B") }
                    }
                    FilterChip(
                        selected = false,
                        onClick = onCaptureScreenshot,
                        label = { Text("Screenshot") },
                        leadingIcon = { Icon(OmniIcons.Camera, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("more_tools_screenshot"),
                    )
                    FilterChip(
                        selected = false,
                        onClick = onLaunchExternalPlayer,
                        label = { Text("External Player") },
                        leadingIcon = { Icon(OmniIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("more_tools_external_player"),
                    )
                    FilterChip(
                        selected = state.lanCastUrl != null,
                        onClick = onOpenCastSettings,
                        label = { Text("Cast") },
                        leadingIcon = { Icon(OmniIcons.Cast, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("more_tools_cast"),
                    )
                    FilterChip(
                        selected = state.lanCastUrl != null,
                        onClick = onToggleLanCastBridge,
                        label = { Text(if (state.lanCastUrl != null) "Stop LAN Stream" else "LAN Cast Bridge") },
                        modifier = Modifier.testTag("more_tools_lan_bridge"),
                    )
                    FilterChip(
                        selected = state.watchParty.isActive,
                        onClick = onOpenWatchParty,
                        label = { Text(if (state.watchParty.isActive) "Watch Party Live" else "Watch Party") },
                        leadingIcon = { Icon(OmniIcons.Chat, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("more_tools_watch_party"),
                    )
                }

                // Nested collapsible Audio EQ & Picture Tuning
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { tuningExpanded = !tuningExpanded }
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                        .testTag("more_tools_eq_picture_toggle"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Audio EQ & Picture Tuning",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Icon(
                        imageVector = if (tuningExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = if (tuningExpanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AnimatedVisibility(visible = tuningExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("more_tools_eq_picture_content"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Audio Equalizer & Boost",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Switch(
                                checked = state.audioDsp.enabled,
                                onCheckedChange = onSetDspEnabled,
                            )
                        }

                        if (state.audioDsp.enabled) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                AudioDspPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = state.audioDsp.preset == preset,
                                        onClick = { onSelectDspPreset(preset) },
                                        label = { Text(preset.displayName) },
                                    )
                                }
                            }
                            state.audioDsp.bandLevelsMb.forEachIndexed { idx, levelMb ->
                                val freqLabel = PlayerSettingsCatalog.bandFreqLabelsHz.getOrNull(idx) ?: "Band ${idx + 1}"
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(freqLabel, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(56.dp))
                                    Slider(
                                        value = levelMb.toFloat(),
                                        onValueChange = { onSetDspBand(idx, it.roundToInt()) },
                                        valueRange = -1500f..1500f,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text("${levelMb / 100}dB", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(40.dp))
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("Bass", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(56.dp))
                                Slider(
                                    value = state.audioDsp.bassBoostStrength.toFloat(),
                                    onValueChange = { onSetBassBoost(it.roundToInt()) },
                                    valueRange = 0f..1000f,
                                    modifier = Modifier.weight(1f),
                                )
                                Text("${state.audioDsp.bassBoostStrength / 10}%", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(40.dp))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("Volume", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(56.dp))
                                Slider(
                                    value = state.audioDsp.volumeBoostPercent.toFloat(),
                                    onValueChange = { onSetVolumeBoost(it.roundToInt()) },
                                    valueRange = 100f..200f,
                                    modifier = Modifier.weight(1f),
                                )
                                Text("${state.audioDsp.volumeBoostPercent}%", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(40.dp))
                            }
                        }

                        HorizontalDivider(color = Color(0x18FFFFFF))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Picture Tuning",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            OutlinedButton(
                                onClick = onResetCalibration,
                                modifier = Modifier.testTag("picture_tuning_reset_button"),
                            ) {
                                Text("Reset")
                            }
                        }
                        TuningSliderRow(
                            label = "Contrast",
                            value = state.videoCalibration.contrast,
                            range = 0.5f..1.5f,
                            valueText = "${(state.videoCalibration.contrast * 100f).roundToInt()}%",
                            onValueChange = {
                                onUpdateCalibration(it, state.videoCalibration.saturation, state.videoCalibration.nightWarmth)
                            },
                        )
                        TuningSliderRow(
                            label = "Saturation",
                            value = state.videoCalibration.saturation,
                            range = 0.5f..1.5f,
                            valueText = "${(state.videoCalibration.saturation * 100f).roundToInt()}%",
                            onValueChange = {
                                onUpdateCalibration(state.videoCalibration.contrast, it, state.videoCalibration.nightWarmth)
                            },
                        )
                        TuningSliderRow(
                            label = "Night Warmth",
                            value = state.videoCalibration.nightWarmth,
                            range = 0f..1f,
                            valueText = "${(state.videoCalibration.nightWarmth * 100f).roundToInt()}%",
                            onValueChange = {
                                onUpdateCalibration(state.videoCalibration.contrast, state.videoCalibration.saturation, it)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerSettingsRow(
    icon: ImageVector,
    title: String,
    valueLabel: String,
    onClick: () -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (valueLabel.isNotBlank()) {
                Surface(
                    color = MidnightSheet,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = valueLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SubScreenHeader(
    title: String,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .size(40.dp)
                .testTag("player_settings_back_button"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PlayerSettingsQualityPage(
    state: PlayerUiState,
    onBack: () -> Unit,
    onSelectAuto: () -> Unit,
    onSelectFallbackTier: (VideoQualityOption) -> Unit,
    onSelectEmbeddedTrack: (EmbeddedVideoQualityOption) -> Unit,
    onSelectProviderQuality: (StreamQualityOption) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("player_settings_quality_page"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SubScreenHeader(title = "Video Quality", onBack = onBack)

        if (state.providerQualities.size > 1) {
            state.providerQualities.forEach { q ->
                val selected = q.streamUrl == state.activeProviderQualityUrl
                QualityRadioRow(
                    title = q.label,
                    hint = estimateDataRateHint(q.label),
                    selected = selected,
                    onClick = { onSelectProviderQuality(q) },
                )
            }
        } else if (state.embeddedVideoTracks.isNotEmpty()) {
            val isAuto = state.selectedQuality == VideoQualityOption.AUTO &&
                state.embeddedVideoTracks.none { it.selected }
            QualityRadioRow(
                title = "Auto",
                hint = "Adapts to your connection",
                selected = isAuto,
                onClick = onSelectAuto,
            )
            state.embeddedVideoTracks.forEach { track ->
                QualityRadioRow(
                    title = track.label,
                    hint = estimateDataRateHint(track.label),
                    selected = track.selected,
                    onClick = { onSelectEmbeddedTrack(track) },
                )
            }
        } else {
            PlayerSettingsCatalog.qualityPresets.forEach { preset ->
                val selected = state.selectedQuality == preset.fallbackTier
                QualityRadioRow(
                    title = preset.title,
                    hint = preset.dataRateHint,
                    selected = selected,
                    onClick = {
                        if (preset.fallbackTier == VideoQualityOption.AUTO) {
                            onSelectAuto()
                        } else {
                            onSelectFallbackTier(preset.fallbackTier)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun QualityRadioRow(
    title: String,
    hint: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (hint.isNotBlank()) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun estimateDataRateHint(label: String): String {
    val lower = label.lowercase(Locale.US)
    return when {
        "2160" in lower || "4k" in lower -> "~4.5 GB/hr"
        "1080" in lower -> "~1.5 GB/hr"
        "720" in lower -> "~700 MB/hr"
        "480" in lower -> "~350 MB/hr"
        "360" in lower || "saver" in lower -> "~180 MB/hr"
        else -> ""
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerSettingsAudioSubtitlesPage(
    state: PlayerUiState,
    audioChoices: List<OttAudioChoice>,
    onBack: () -> Unit,
    onSelectAudio: (OttAudioChoice) -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectEmbeddedSubtitle: (EmbeddedSubtitleOption) -> Unit,
    onOpenSubtitleStyleAndSync: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("player_settings_audio_subtitles_page"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SubScreenHeader(title = "Audio & Subtitles", onBack = onBack)

        // Audio Language Chips (Hindi, English, Japanese + embedded/provider tracks)
        Text(
            text = "Audio",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        if (audioChoices.isEmpty()) {
            Text(
                text = "Default audio track",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                audioChoices.forEach { choice ->
                    val label = when (choice) {
                        is OttAudioChoice.AnimeMode -> choice.label
                        is OttAudioChoice.ProviderVariant -> choice.variant.label
                        is OttAudioChoice.Embedded -> choice.option.label
                    }
                    val selected = when (choice) {
                        is OttAudioChoice.AnimeMode -> choice.selected
                        is OttAudioChoice.ProviderVariant -> choice.selected
                        is OttAudioChoice.Embedded -> choice.option.selected
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectAudio(choice) },
                        label = { Text(label) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                        modifier = Modifier.testTag("audio_chip_${choice.id}"),
                    )
                }
            }
        }

        HorizontalDivider(color = Color(0x18FFFFFF))

        // Subtitle Language Chips
        Text(
            text = "Subtitles",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val isOff = state.selectedSubtitleLabel == null
            FilterChip(
                selected = isOff,
                onClick = onDisableSubtitles,
                label = { Text("Off") },
                leadingIcon = if (isOff) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else {
                    null
                },
                modifier = Modifier.testTag("subtitle_chip_off"),
            )
            state.embeddedSubtitles.forEach { sub ->
                FilterChip(
                    selected = sub.selected,
                    onClick = { onSelectEmbeddedSubtitle(sub) },
                    label = { Text(sub.label) },
                    leadingIcon = if (sub.selected) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else {
                        null
                    },
                    modifier = Modifier.testTag("subtitle_chip_${sub.id}"),
                )
            }
        }

        HorizontalDivider(color = Color(0x18FFFFFF))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenSubtitleStyleAndSync)
                .padding(horizontal = 8.dp, vertical = 10.dp)
                .testTag("settings_subtitle_style_and_sync_link"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Subtitle Style, Online Search & Sync",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun PlayerSettingsSpeedPage(
    currentSpeed: Float,
    onBack: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("player_settings_speed_page"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SubScreenHeader(title = "Playback Speed", onBack = onBack)
        PlayerSettingsCatalog.speedOptions.forEach { speed ->
            CompactChoiceRow(
                label = PlayerSettingsCatalog.formatSpeedLabel(speed) + if (speed == 1.0f) " (Normal)" else "",
                selected = currentSpeed == speed,
                onClick = { onSelectSpeed(speed) },
            )
        }
    }
}

@Composable
private fun PlayerSettingsServerPage(
    state: PlayerUiState,
    onBack: () -> Unit,
    onSelectServer: (String?, String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("player_settings_server_page"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SubScreenHeader(title = "Switch Server", onBack = onBack)
        if (state.serverStatuses.isNotEmpty()) {
            state.serverStatuses.forEach { server ->
                CompactChoiceRow(
                    label = server.displayName,
                    selected = server.id == state.providerId,
                    onClick = { onSelectServer(server.id, server.displayName) },
                )
            }
        } else if (state.availableServers.isEmpty()) {
            Text(
                text = stringResource(R.string.player_no_servers_available),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .testTag("player_settings_no_servers_empty"),
            )
        } else {
            state.availableServers.forEachIndexed { idx, serverId ->
                val cleanName = "Server ${idx + 1}"
                CompactChoiceRow(
                    label = cleanName,
                    selected = serverId == state.providerId,
                    onClick = { onSelectServer(serverId, cleanName) },
                )
            }
        }
    }
}

@Composable
private fun CompactChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "Selected",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun TuningSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit,
) {
    val tagKey = label.lowercase(Locale.US).replace(' ', '_')
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(88.dp),
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .width(42.dp)
                .testTag("picture_tuning_${tagKey}_value"),
        )
    }
}
