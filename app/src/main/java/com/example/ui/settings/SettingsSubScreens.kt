package com.example.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.AppUpdateInfo
import com.example.core.AppUpdateUiState
import com.example.core.DebridServiceType
import com.example.core.MobileDataSaverPolicy
import com.example.data.download.formatBytes
import com.example.data.remote.DohProviderOption
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.components.MidnightGlassSurface
import com.example.ui.components.MidnightGradientProgressBar
import com.example.ui.components.OmniStreamLogoMark
import com.example.ui.components.SettingsAppUpdateCard
import com.example.ui.player.SubtitleBgOpacityOption
import com.example.ui.player.SubtitleColorOption
import com.example.ui.player.SubtitleSizeOption
import com.example.ui.player.SubtitleStyleControls
import com.example.ui.theme.AmoledCanvas
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.HairlineDivider
import com.example.ui.theme.MidnightCanvas
import com.example.ui.theme.MidnightSheet
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackAndSubtitlesSubScreen(
    state: SettingsUiState,
    onSelectQuality: (String) -> Unit,
    onSelectAudio: (AudioLanguagePreference) -> Unit,
    onSelectSubtitle: (SubtitleLanguagePreference) -> Unit,
    onSelectSubtitleSize: (SubtitleSizeOption) -> Unit,
    onSelectSubtitleColor: (SubtitleColorOption) -> Unit,
    onSelectSubtitleBgOpacity: (SubtitleBgOpacityOption) -> Unit,
    onToggleAutoplayNext: (Boolean) -> Unit,
    onToggleSkipIntro: (Boolean) -> Unit,
    onToggleAutoSkipIntrosAndRecaps: (Boolean) -> Unit = {},
    onToggleMobileDataSaver: (Boolean) -> Unit = {},
    onSelectMobileDataSaverCap: (Int) -> Unit = {},
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_sub_playback"),
    ) {
        item(key = "playback_quality") {
            SettingsGlassCard(title = "Default Video Quality") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SettingsViewModel.VIDEO_QUALITY_OPTIONS.forEach { option ->
                        MidnightFilterChip(
                            label = option,
                            selected = state.defaultVideoQuality == option,
                            onClick = { onSelectQuality(option) },
                        )
                    }
                }
            }
        }

        item(key = "playback_mobile_data_saver") {
            SettingsGlassCard(title = "Mobile Data Saver") {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_mobile_data_saver),
                    subtitle = stringResource(R.string.settings_mobile_data_saver_desc),
                    checked = state.mobileDataSaverEnabled,
                    onCheckedChange = onToggleMobileDataSaver,
                    switchTestTag = "settings_mobile_data_saver_switch",
                )
                if (state.mobileDataSaverEnabled) {
                    HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                    Text(
                        text = stringResource(R.string.settings_mobile_data_saver_cap_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            MobileDataSaverPolicy.CAP_480P to "480p (Default)",
                            MobileDataSaverPolicy.CAP_720P to "720p HD",
                        ).forEach { (heightCap, label) ->
                            MidnightFilterChip(
                                label = label,
                                selected = state.mobileDataSaverMaxQuality == heightCap,
                                onClick = { onSelectMobileDataSaverCap(heightCap) },
                            )
                        }
                    }
                }
            }
        }

        item(key = "playback_toggles") {
            SettingsGlassCard(title = "Playback Behavior") {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_autoplay_next),
                    subtitle = stringResource(R.string.settings_autoplay_next_desc),
                    checked = state.autoplayNextEpisode,
                    onCheckedChange = onToggleAutoplayNext,
                    switchTestTag = "settings_autoplay_next_switch",
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                SettingsToggleRow(
                    title = stringResource(R.string.settings_skip_intro_pref),
                    subtitle = stringResource(R.string.settings_skip_intro_pref_desc),
                    checked = state.skipIntroEnabled,
                    onCheckedChange = onToggleSkipIntro,
                    switchTestTag = "settings_skip_intro_switch",
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                SettingsToggleRow(
                    title = stringResource(R.string.settings_auto_skip_intros_recaps),
                    subtitle = stringResource(R.string.settings_auto_skip_intros_recaps_desc),
                    checked = state.autoSkipIntrosAndRecaps,
                    onCheckedChange = onToggleAutoSkipIntrosAndRecaps,
                    switchTestTag = "settings_auto_skip_intros_recaps_switch",
                )
            }
        }

        item(key = "playback_audio_lang") {
            SettingsGlassCard(title = stringResource(R.string.settings_audio_language_label)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AudioLanguagePreference.entries.forEach { lang ->
                        MidnightFilterChip(
                            label = lang.label,
                            selected = state.preferredAudioLanguage == lang,
                            onClick = { onSelectAudio(lang) },
                        )
                    }
                }
            }
        }

        item(key = "playback_sub_lang") {
            SettingsGlassCard(title = stringResource(R.string.settings_subtitle_language_label)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SubtitleLanguagePreference.entries.forEach { sub ->
                        MidnightFilterChip(
                            label = sub.label,
                            selected = state.preferredSubtitleLanguage == sub,
                            onClick = { onSelectSubtitle(sub) },
                        )
                    }
                }
            }
        }

        item(key = "playback_sub_style") {
            SettingsGlassCard(title = "Subtitle Appearance") {
                SubtitleStyleControls(
                    style = state.subtitleStyle,
                    onSelectSize = onSelectSubtitleSize,
                    onSelectColor = onSelectSubtitleColor,
                    onSelectBgOpacity = onSelectSubtitleBgOpacity,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageRegionSubScreen(
    state: SettingsUiState,
    onSelectRegion: (String) -> Unit,
    onSelectAudio: (AudioLanguagePreference) -> Unit,
    onSelectSubtitle: (SubtitleLanguagePreference) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_sub_language_region"),
    ) {
        item(key = "region_picker") {
            SettingsGlassCard(title = "Catalog Region") {
                Text(
                    text = "Tailors regional releases, Hindi & South Indian hits, and airing schedules.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SettingsViewModel.SUPPORTED_WATCH_REGIONS.forEach { (code, label) ->
                        MidnightFilterChip(
                            label = label,
                            selected = state.watchRegion.equals(code, ignoreCase = true),
                            onClick = { onSelectRegion(code) },
                        )
                    }
                }
            }
        }

        item(key = "lang_audio") {
            SettingsGlassCard(title = "Preferred Audio / Dub Language") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AudioLanguagePreference.entries.forEach { lang ->
                        MidnightFilterChip(
                            label = lang.label,
                            selected = state.preferredAudioLanguage == lang,
                            onClick = { onSelectAudio(lang) },
                        )
                    }
                }
            }
        }

        item(key = "lang_subs") {
            SettingsGlassCard(title = "Default Subtitle Language") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SubtitleLanguagePreference.entries.forEach { sub ->
                        MidnightFilterChip(
                            label = sub.label,
                            selected = state.preferredSubtitleLanguage == sub,
                            onClick = { onSelectSubtitle(sub) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppearanceSubScreen(
    state: SettingsUiState,
    onToggleAmoled: (Boolean) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_sub_appearance"),
    ) {
        item(key = "theme_cards") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ThemePreviewCard(
                    title = "Midnight Glass",
                    subtitle = "#07070F • Frosted",
                    swatchColor = MidnightCanvas,
                    selected = !state.amoledPureBlack,
                    onClick = { onToggleAmoled(false) },
                    modifier = Modifier.weight(1f),
                )
                ThemePreviewCard(
                    title = "Pure AMOLED",
                    subtitle = "#000000 • OLED",
                    swatchColor = AmoledCanvas,
                    selected = state.amoledPureBlack,
                    onClick = { onToggleAmoled(true) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item(key = "amoled_switch_card") {
            SettingsGlassCard(title = "Display Surface") {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_amoled_black_title),
                    subtitle = stringResource(R.string.settings_amoled_black_desc),
                    checked = state.amoledPureBlack,
                    onCheckedChange = onToggleAmoled,
                    switchTestTag = "settings_amoled_switch",
                )
            }
        }
    }
}

@Composable
private fun ThemePreviewCard(
    title: String,
    subtitle: String,
    swatchColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(16.dp)
    MidnightGlassSurface(
        shape = shape,
        modifier = modifier
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, BrandPrimaryBrush, shape)
                } else {
                    Modifier
                },
            )
            .clickable(role = Role.RadioButton, onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(swatchColor)
                    .border(0.75.dp, HairlineDivider, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.TopEnd,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .padding(8.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(BrandPrimaryBrush),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Selected",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
            }
        }
    }
}

@Composable
internal fun DownloadsStorageSubScreen(
    state: SettingsUiState,
    onToggleWifiOnly: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onDeleteAllDownloads: () -> Unit,
) {
    var confirmClearCache by remember { mutableStateOf(false) }
    var confirmDeleteDownloads by remember { mutableStateOf(false) }
    val storageProgress = remember(state.downloadBytes, state.availableStorageBytes) {
        val totalCapacity = (state.downloadBytes + state.availableStorageBytes).coerceAtLeast(1L)
        if (state.downloadBytes <= 0L) 0f else (state.downloadBytes.toFloat() / totalCapacity.toFloat()).coerceIn(0.04f, 1f)
    }
    val hasDeletableDownloads = state.downloadCount > 0 || state.downloadBytes > 0L

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_sub_downloads"),
    ) {
        item(key = "dl_wifi") {
            SettingsGlassCard(title = "Download Network") {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_wifi_only_downloads),
                    subtitle = stringResource(R.string.settings_wifi_only_downloads_desc),
                    checked = state.wifiOnlyDownloads,
                    onCheckedChange = onToggleWifiOnly,
                    switchTestTag = "settings_wifi_only_switch",
                )
            }
        }

        item(key = "dl_storage") {
            SettingsGlassCard(title = "Offline Storage") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${state.downloadCount} saved titles",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary,
                    )
                    Text(
                        text = "Used: ${formatBytes(state.downloadBytes)}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = BrandVividViolet,
                        modifier = Modifier.testTag("settings_storage_used_text"),
                    )
                }
                if (state.availableStorageBytes > 0L) {
                    Text(
                        text = "Available phone storage: ${formatBytes(state.availableStorageBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        modifier = Modifier.testTag("settings_storage_available_text"),
                    )
                }
                MidnightGradientProgressBar(
                    progress = storageProgress,
                    height = 6.dp,
                )
                Text(
                    text = "${state.cachedItemCount} catalog entries cached locally for fast startup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { confirmClearCache = true },
                        border = BorderStroke(1.dp, HairlineDivider),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_clear_cache_button"),
                    ) {
                        Text("Clear Cache", color = TextPrimary)
                    }
                    OutlinedButton(
                        onClick = { confirmDeleteDownloads = true },
                        enabled = hasDeletableDownloads,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_delete_all_downloads_button"),
                    ) {
                        Text(
                            text = "Delete All",
                            color = if (hasDeletableDownloads) MaterialTheme.colorScheme.error else TextMuted,
                        )
                    }
                }
            }
        }
    }

    if (confirmClearCache) {
        AlertDialog(
            onDismissRequest = { confirmClearCache = false },
            containerColor = MidnightSheet,
            title = { Text("Clear Catalog Cache?", color = TextPrimary) },
            text = {
                Text(
                    text = "Clears temporary metadata cache. Your My List, Watch History, and Downloads will stay intact.",
                    color = TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearCache = false
                        onClearCache()
                    },
                ) { Text("Clear", color = BrandElectricBlue, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearCache = false }) {
                    Text(stringResource(R.string.action_cancel), color = TextSecondary)
                }
            },
        )
    }

    if (confirmDeleteDownloads) {
        AlertDialog(
            onDismissRequest = { confirmDeleteDownloads = false },
            containerColor = MidnightSheet,
            title = { Text(stringResource(R.string.settings_delete_all_downloads_confirm_title), color = TextPrimary) },
            text = { Text(stringResource(R.string.settings_delete_all_downloads_desc), color = TextSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteDownloads = false
                        onDeleteAllDownloads()
                    },
                ) { Text(stringResource(R.string.action_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteDownloads = false }) {
                    Text(stringResource(R.string.action_cancel), color = TextSecondary)
                }
            },
        )
    }
}

@Composable
internal fun ContentPrivacySubScreen(
    state: SettingsUiState,
    onSavePin: (String) -> Unit,
    onDisableWithPin: (String) -> Unit,
    onResetRecommendations: () -> Unit,
    onClearHistory: () -> Unit,
    onExportBackupUri: (android.net.Uri) -> Unit = {},
    onImportBackupUri: (android.net.Uri) -> Unit = {},
) {
    var pinInput by remember { mutableStateOf("") }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var confirmResetRecommendations by remember { mutableStateOf(false) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) onExportBackupUri(uri)
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportBackupUri(uri)
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_sub_privacy"),
    ) {
        item(key = "backup_restore_json") {
            SettingsGlassCard(title = stringResource(R.string.settings_backup_restore_title)) {
                Text(
                    text = stringResource(R.string.settings_backup_restore_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Button(
                    onClick = { exportBackupLauncher.launch("omnistream-backup.json") },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF6C5CE7),
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_export_backup_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_export_backup_btn),
                        fontWeight = FontWeight.Bold,
                    )
                }
                OutlinedButton(
                    onClick = { importBackupLauncher.launch(arrayOf("application/json", "text/plain")) },
                    border = BorderStroke(1.dp, Color(0xFF8B5CF6).copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_import_backup_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_import_backup_btn),
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        item(key = "parental_pin") {
            SettingsGlassCard(
                title = if (state.parentalLockEnabled) "Parental PIN Lock Active" else "Safe Content & Parental PIN",
            ) {
                Text(
                    text = "Protect settings and family viewing with a locally hashed 4-to-8 digit PIN. No account or cloud sync required.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Text(
                    text = stringResource(R.string.settings_family_mode_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pinInput = it },
                    label = {
                        Text(
                            if (state.parentalLockEnabled) "Enter current PIN to disable" else "New 4–8 digit PIN",
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.parentalLockEnabled) {
                    OutlinedButton(
                        onClick = {
                            onDisableWithPin(pinInput)
                            pinInput = ""
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text("Turn Off Parental Lock")
                    }
                } else {
                    Button(
                        onClick = {
                            onSavePin(pinInput)
                            pinInput = ""
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BrandElectricBlue,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text("Enable PIN Lock", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item(key = "reset_recommendations") {
            SettingsGlassCard(title = stringResource(R.string.settings_reset_recommendations)) {
                Text(
                    text = stringResource(R.string.settings_reset_recommendations_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                OutlinedButton(
                    onClick = { confirmResetRecommendations = true },
                    border = BorderStroke(1.dp, BrandElectricBlue.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_row_reset_recommendations"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_reset_recommendations),
                        color = BrandElectricBlue,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        item(key = "clear_history") {
            SettingsGlassCard(title = "Watch History & Local Data") {
                Text(
                    text = "${state.historyCount} items stored locally on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                OutlinedButton(
                    onClick = { confirmClearHistory = true },
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_clear_history_button"),
                ) {
                    Text("Clear Watch History", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (confirmResetRecommendations) {
        AlertDialog(
            onDismissRequest = { confirmResetRecommendations = false },
            containerColor = MidnightSheet,
            title = {
                Text(
                    text = stringResource(R.string.settings_reset_recommendations_confirm_title),
                    color = TextPrimary,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.settings_reset_recommendations_confirm_body),
                    color = TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmResetRecommendations = false
                        onResetRecommendations()
                    },
                    modifier = Modifier.testTag("confirm_reset_recommendations_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_reset_recommendations),
                        color = BrandElectricBlue,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetRecommendations = false }) {
                    Text(stringResource(R.string.action_cancel), color = TextSecondary)
                }
            },
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            containerColor = MidnightSheet,
            title = { Text("Clear Watch History?", color = TextPrimary) },
            text = {
                Text(
                    text = "Removes all Continue Watching progress and local recommendation signals from this device.",
                    color = TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearHistory = false
                        onClearHistory()
                    },
                ) { Text("Clear", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text(stringResource(R.string.action_cancel), color = TextSecondary)
                }
            },
        )
    }
}

@Composable
internal fun AboutOmniStreamSubScreen(
    updateState: AppUpdateUiState = AppUpdateUiState.Idle,
    onCheckForUpdates: () -> Unit = {},
    onUpdateNow: (AppUpdateInfo) -> Unit = {},
    onInstallApk: (java.io.File) -> Unit = {},
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_sub_about"),
    ) {
        item(key = "about_hero") {
            MidnightGlassSurface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OmniStreamLogoMark(size = 56.dp)
                    Text(
                        text = "Omnistream",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                    )
                    Text(
                        text = "Version ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelLarge,
                        color = BrandElectricBlue,
                    )
                    Text(
                        text = "A local-first, privacy-respecting streaming hub with unified playback, offline downloads, and IST airing schedules.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
            }
        }

        item(key = "about_check_updates") {
            SettingsAppUpdateCard(
                updateState = updateState,
                onCheckForUpdates = onCheckForUpdates,
                onUpdateNow = onUpdateNow,
                onInstallApk = onInstallApk,
            )
        }

        item(key = "about_privacy") {
            SettingsGlassCard(title = "Privacy & Security") {
                Text(
                    text = "• Zero account tracking — your My List, Watch History, and Downloads stay on your device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Text(
                    text = "• Strict HTTPS-only network transport for catalog, streams, and addons.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Text(
                    text = "• Optional developer keys and tokens are hardware-encrypted with AndroidKeyStore AES-256-GCM.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdvancedDeveloperSubScreen(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    onToast: (String) -> Unit,
) {
    var stremioInput by remember { mutableStateOf("") }
    var m3uInput by remember { mutableStateOf("") }
    var tmdbKeyInput by remember { mutableStateOf("") }
    var fanartKeyInput by remember { mutableStateOf("") }
    var openSubKeyInput by remember { mutableStateOf("") }
    var debridServiceSelected by remember { mutableStateOf(DebridServiceType.REAL_DEBRID) }
    var debridTokenInput by remember { mutableStateOf("") }
    var traktClientId by remember { mutableStateOf("") }
    var traktClientSecret by remember { mutableStateOf("") }

    var tmdbProxyInput by remember { mutableStateOf(state.advancedProviders.tmdbProxyOverrideUrl) }
    var moviesTvInput by remember { mutableStateOf(state.advancedProviders.moviesAndTvOverrideUrl) }
    var anivexaInput by remember { mutableStateOf(state.advancedProviders.anivexaOverrideUrl) }
    var miruroInput by remember { mutableStateOf(state.advancedProviders.miruroOverrideUrl) }

    LaunchedEffect(state.advancedProviders) {
        if (tmdbProxyInput.isEmpty()) tmdbProxyInput = state.advancedProviders.tmdbProxyOverrideUrl
        if (moviesTvInput.isEmpty()) moviesTvInput = state.advancedProviders.moviesAndTvOverrideUrl
        if (anivexaInput.isEmpty()) anivexaInput = state.advancedProviders.anivexaOverrideUrl
        if (miruroInput.isEmpty()) miruroInput = state.advancedProviders.miruroOverrideUrl
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) viewModel.exportBackupToUri(uri, onToast)
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.importBackupFromUri(uri, onToast)
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_advanced_screen"),
    ) {
        item(key = "adv_remote_providers_health") {
            AdvancedRemoteProvidersAndHealthCard(
                state = state,
                onRefreshProviders = {
                    viewModel.refreshRemoteProviderConfig { msg -> onToast(msg) }
                },
                onRunHealthPing = {
                    viewModel.runProviderHealthCheck(forceRefreshConfig = false) { msg -> onToast(msg) }
                },
                onRunStreamResolutionTest = {
                    viewModel.runStreamResolutionTest { msg -> onToast(msg) }
                },
                onSaveCustomUrl = { rawUrl ->
                    viewModel.saveProvidersConfigUrl(rawUrl) { _, msg -> onToast(msg) }
                },
                onResetToDefaultUrl = {
                    viewModel.resetProvidersConfigUrl {
                        onToast("Reset to default GitHub providers.json")
                    }
                },
                onDiagnosticLogCopied = { msg -> onToast(msg) },
            )
        }

        item(key = "adv_js_plugins_management") {
            JsPluginsManagementCard(
                repos = state.providerHealth.jsPluginRepos,
                plugins = state.providerHealth.jsPlugins,
                isAddingRepo = state.providerHealth.isAddingJsPluginRepo,
                onAddCustomRepoUrl = { rawUrl ->
                    viewModel.addCustomJsPluginRepo(rawUrl) { _, msg -> onToast(msg) }
                },
                onRemoveCustomRepoUrl = { repoUrl ->
                    viewModel.removeCustomJsPluginRepo(repoUrl) {
                        onToast("Removed custom JS plugin repository")
                    }
                },
                onTogglePluginEnabled = { qualifiedId, enabled ->
                    viewModel.toggleJsPluginEnabled(qualifiedId, enabled)
                },
            )
        }

        item(key = "adv_addons_m3u") {
            SettingsGlassCard(title = "Stremio Addons & M3U8 Playlists") {
                OutlinedTextField(
                    value = stremioInput,
                    onValueChange = { stremioInput = it },
                    label = { Text("Stremio manifest.json (HTTPS)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        viewModel.addStremioAddon(stremioInput) { added, label ->
                            if (added) {
                                stremioInput = ""
                                onToast("Addon added: ${label ?: "OK"}")
                            } else {
                                onToast("Enter a valid https:// manifest.json URL")
                            }
                        }
                    },
                    enabled = !state.advancedProviders.isValidatingStremioAddon,
                    colors = ButtonDefaults.buttonColors(containerColor = BrandElectricBlue, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (state.advancedProviders.isValidatingStremioAddon) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Text("Add Stremio Addon", fontWeight = FontWeight.Bold)
                    }
                }
                state.advancedProviders.userStremioAddonUrls.forEach { url ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { viewModel.removeStremioAddon(url) { onToast("Addon removed") } }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove addon", tint = TextSecondary)
                        }
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)

                OutlinedTextField(
                    value = m3uInput,
                    onValueChange = { m3uInput = it },
                    label = { Text("Custom M3U / M3U8 Playlist URL (HTTPS)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = {
                        viewModel.addCustomM3uPlaylist(m3uInput) { ok ->
                            if (ok) {
                                m3uInput = ""
                                onToast("M3U8 playlist imported")
                            } else {
                                onToast("Enter a valid https:// playlist URL")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Import M3U8 Playlist")
                }
                state.customM3uPlaylistUrls.forEach { url ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { viewModel.removeCustomM3uPlaylist(url) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove playlist", tint = TextSecondary)
                        }
                    }
                }
            }
        }

        item(key = "adv_encrypted_keys") {
            SettingsGlassCard(title = "Encrypted API Keys (AES-256-GCM)") {
                EncryptedKeyRow(
                    label = "TMDB API Key",
                    configured = state.hasTmdbKey,
                    value = tmdbKeyInput,
                    onValueChange = { tmdbKeyInput = it },
                    onSave = {
                        viewModel.saveTmdbKey(tmdbKeyInput) {
                            tmdbKeyInput = ""
                            onToast("TMDB key saved")
                        }
                    },
                    onClear = { viewModel.removeTmdbKey { onToast("TMDB key removed") } },
                )
                EncryptedKeyRow(
                    label = "Fanart.tv API Key",
                    configured = state.hasFanartKey,
                    value = fanartKeyInput,
                    onValueChange = { fanartKeyInput = it },
                    onSave = {
                        viewModel.saveFanartKey(fanartKeyInput) {
                            fanartKeyInput = ""
                            onToast("Fanart.tv key saved")
                        }
                    },
                    onClear = { viewModel.removeFanartKey { onToast("Fanart.tv key removed") } },
                )
                EncryptedKeyRow(
                    label = "OpenSubtitles API Key",
                    configured = state.hasOpenSubtitlesKey,
                    value = openSubKeyInput,
                    onValueChange = { openSubKeyInput = it },
                    onSave = {
                        viewModel.saveOpenSubtitlesKey(openSubKeyInput) {
                            openSubKeyInput = ""
                            onToast("OpenSubtitles key saved")
                        }
                    },
                    onClear = { viewModel.removeOpenSubtitlesKey { onToast("OpenSubtitles key removed") } },
                )

                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)

                Text("Debrid Token Vault", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DebridServiceType.entries.forEach { svc ->
                        val badge = if (svc in state.configuredDebridServices) " ✓" else ""
                        MidnightFilterChip(
                            label = "${svc.displayName}$badge",
                            selected = debridServiceSelected == svc,
                            onClick = { debridServiceSelected = svc },
                        )
                    }
                }
                OutlinedTextField(
                    value = debridTokenInput,
                    onValueChange = { debridTokenInput = it },
                    label = { Text("${debridServiceSelected.displayName} Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            viewModel.saveDebridToken(debridServiceSelected, debridTokenInput) {
                                debridTokenInput = ""
                                onToast("${debridServiceSelected.displayName} token saved")
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BrandElectricBlue, contentColor = Color.White),
                        modifier = Modifier.weight(1f),
                    ) { Text("Save Token", fontWeight = FontWeight.Bold) }
                    if (debridServiceSelected in state.configuredDebridServices) {
                        OutlinedButton(
                            onClick = {
                                viewModel.clearDebridToken(debridServiceSelected) {
                                    onToast("${debridServiceSelected.displayName} token removed")
                                }
                            },
                        ) { Text("Remove") }
                    }
                }
            }
        }

        item(key = "adv_doh_eq") {
            SettingsGlassCard(title = "DNS-over-HTTPS (DoH) & Audio EQ") {
                Text("Private DNS", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DohProviderOption.entries.forEach { opt ->
                        MidnightFilterChip(
                            label = opt.label,
                            selected = state.dohProvider == opt,
                            onClick = {
                                viewModel.selectDohProvider(opt) {
                                    onToast("DNS updated to ${opt.label}")
                                }
                            },
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                Text("Hardware Equalizer Default", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsViewModel.EQ_PRESET_OPTIONS.forEach { (key, label) ->
                        MidnightFilterChip(
                            label = label,
                            selected = state.defaultEqPreset == key,
                            onClick = {
                                viewModel.setDefaultEqPreset(key)
                                onToast("Default EQ preset: $label")
                            },
                        )
                    }
                }
            }
        }

        item(key = "adv_trakt") {
            SettingsGlassCard(title = "Trakt.tv OAuth2 Device Sync") {
                if (state.isTraktConnected) {
                    Text("Connected to Trakt (tokens encrypted).", style = MaterialTheme.typography.bodySmall, color = BrandElectricBlue)
                    OutlinedButton(
                        onClick = { viewModel.disconnectTrakt { onToast("Trakt disconnected") } },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Disconnect Trakt") }
                } else {
                    OutlinedTextField(
                        value = traktClientId,
                        onValueChange = { traktClientId = it },
                        label = { Text("Trakt Client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = traktClientSecret,
                        onValueChange = { traktClientSecret = it },
                        label = { Text("Trakt Client Secret") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    state.traktDeviceSession?.let { session ->
                        Surface(
                            color = MidnightSheet,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Activation Code: ${session.userCode}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = TextPrimary)
                                Text("Visit ${session.verificationUrl} and enter this code, then tap Complete Sign-In.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.startTraktDeviceAuth(traktClientId, onToast) },
                            modifier = Modifier.weight(1f),
                        ) { Text("Get Device Code") }
                        if (state.traktDeviceSession != null) {
                            Button(
                                onClick = { viewModel.pollTraktAuthorization(traktClientId, traktClientSecret, onToast) },
                                colors = ButtonDefaults.buttonColors(containerColor = BrandElectricBlue, contentColor = Color.White),
                                modifier = Modifier.weight(1f),
                            ) { Text("Complete Sign-In", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }

        item(key = "adv_backup") {
            SettingsGlassCard(title = "Backup & Restore (JSON)") {
                Text(
                    text = "Exports your watchlist and display preferences via Storage Access Framework. API keys, Debrid tokens, and PINs are never exported.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { exportBackupLauncher.launch("omnistream-backup.json") },
                        colors = ButtonDefaults.buttonColors(containerColor = BrandElectricBlue, contentColor = Color.White),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_backup_export"),
                    ) { Text("Export JSON", fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_backup_import"),
                    ) { Text("Restore JSON") }
                }
            }
        }

        item(key = "adv_overrides") {
            SettingsGlassCard(title = "Custom HTTPS Server Overrides & Diagnostics") {
                OutlinedTextField(value = tmdbProxyInput, onValueChange = { tmdbProxyInput = it }, label = { Text("TMDB Proxy URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = moviesTvInput, onValueChange = { moviesTvInput = it }, label = { Text("Movies & TV Stream URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = anivexaInput, onValueChange = { anivexaInput = it }, label = { Text("Anivexa Override URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = miruroInput, onValueChange = { miruroInput = it }, label = { Text("Miruro Override URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            viewModel.saveProviderOverrides(
                                tmdbProxyRaw = tmdbProxyInput,
                                moviesAndTvRaw = moviesTvInput,
                                anivexaRaw = anivexaInput,
                                miruroRaw = miruroInput,
                            ) { valid ->
                                onToast(if (valid) "Overrides saved" else "Only valid https:// URLs are allowed")
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BrandElectricBlue, contentColor = Color.White),
                        modifier = Modifier.weight(1f),
                    ) { Text("Save Overrides", fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = {
                            viewModel.resetAllProviderOverrides {
                                tmdbProxyInput = ""
                                moviesTvInput = ""
                                anivexaInput = ""
                                miruroInput = ""
                                onToast("Reset to automatic defaults")
                            }
                        },
                    ) { Text("Reset") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.testAnivexaConnection(anivexaInput) },
                        modifier = Modifier.weight(1f),
                    ) {
                        val result = state.anivexaTest.result
                        val label = when (result?.statusReason) {
                            ProviderHealthStatus.CONNECTED -> "Anivexa OK (${result.latencyMs}ms)"
                            null -> if (state.anivexaTest.isTesting) "Testing…" else "Test Anivexa"
                            else -> "Anivexa Offline"
                        }
                        Text(label, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { viewModel.testMiruroConnection(miruroInput) },
                        modifier = Modifier.weight(1f),
                    ) {
                        val result = state.miruroTest.result
                        val label = when (result?.statusReason) {
                            ProviderHealthStatus.CONNECTED -> "Miruro OK (${result.latencyMs}ms)"
                            null -> if (state.miruroTest.isTesting) "Testing…" else "Test Miruro"
                            else -> "Miruro Offline"
                        }
                        Text(label, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsGlassCard(
    title: String,
    content: @Composable () -> Unit,
) {
    MidnightGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = BrandVividViolet,
            ),
            modifier = Modifier.testTag(switchTestTag),
        )
    }
}

@Composable
private fun MidnightFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        },
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = HairlineDivider,
            selectedBorderColor = BrandElectricBlue,
        ),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MidnightSheet.copy(alpha = 0.72f),
            labelColor = TextSecondary,
            selectedContainerColor = BrandElectricBlue.copy(alpha = 0.24f),
            selectedLabelColor = TextPrimary,
        ),
    )
}

@Composable
private fun EncryptedKeyRow(
    label: String,
    configured: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Text(
                text = if (configured) "Encrypted ✓" else "Optional",
                style = MaterialTheme.typography.labelSmall,
                color = if (configured) BrandElectricBlue else TextMuted,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = { Text("Paste key") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSave, enabled = value.isNotBlank()) { Text("Save") }
            if (configured) {
                TextButton(onClick = onClear) { Text("Clear") }
            }
        }
    }
}
