package com.example.ui.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.core.DebridServiceType
import com.example.data.download.formatBytes
import com.example.data.remote.DohProviderOption
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.theme.CinemaCtaBg
import com.example.ui.theme.CinemaCtaText
import com.example.ui.theme.HairlineDivider
import com.example.ui.theme.OmniIcons
import kotlinx.coroutines.launch

private enum class SettingsSubView {
    MAIN,
    VIDEO_QUALITY,
    AUDIO_SUBTITLES,
    DOWNLOADS,
    PARENTAL_LOCK,
    APP_PREFERENCES,
    ADVANCED_TECH,
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var activeView by rememberSaveable { mutableStateOf(SettingsSubView.MAIN) }

    BackHandler(enabled = activeView != SettingsSubView.MAIN) {
        activeView = SettingsSubView.MAIN
    }

    val showToast: (String) -> Unit = { msg ->
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        if (activeView != SettingsSubView.MAIN) {
                            activeView = SettingsSubView.MAIN
                        } else {
                            onBack()
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("settings_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.details_back_cd),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = when (activeView) {
                        SettingsSubView.MAIN -> stringResource(R.string.nav_settings)
                        SettingsSubView.VIDEO_QUALITY -> stringResource(R.string.settings_row_video_quality)
                        SettingsSubView.AUDIO_SUBTITLES -> stringResource(R.string.settings_row_audio_subtitles)
                        SettingsSubView.DOWNLOADS -> stringResource(R.string.settings_row_downloads)
                        SettingsSubView.PARENTAL_LOCK -> stringResource(R.string.settings_row_parental)
                        SettingsSubView.APP_PREFERENCES -> stringResource(R.string.settings_row_app_prefs)
                        SettingsSubView.ADVANCED_TECH -> stringResource(R.string.settings_row_advanced_tech)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)

            when (activeView) {
                SettingsSubView.MAIN -> MainSettingsLevel1(
                    state = state,
                    onSelectView = { activeView = it },
                )

                SettingsSubView.VIDEO_QUALITY -> VideoQualitySubScreen(
                    selected = state.defaultVideoQuality,
                    onSelect = {
                        viewModel.setDefaultVideoQuality(it)
                        showToast("Default video quality set to $it")
                    },
                )

                SettingsSubView.AUDIO_SUBTITLES -> AudioSubtitlesSubScreen(
                    state = state,
                    onSelectAudio = viewModel::selectPreferredAudioLanguage,
                    onSelectSubtitle = viewModel::selectPreferredSubtitleLanguage,
                    onSelectRegion = viewModel::selectWatchRegion,
                )

                SettingsSubView.DOWNLOADS -> DownloadsSubScreen(
                    state = state,
                    onToggleWifiOnly = viewModel::setWifiOnlyDownloads,
                    onDeleteAll = {
                        viewModel.deleteAllDownloads {
                            showToast("All offline downloads deleted")
                        }
                    },
                )

                SettingsSubView.PARENTAL_LOCK -> ParentalLockSubScreen(
                    state = state,
                    onSavePin = { pin ->
                        viewModel.saveParentalPin(pin) { ok ->
                            showToast(if (ok) "Parental PIN lock enabled" else "Enter 4 to 8 digits")
                        }
                    },
                    onDisableWithPin = { pin ->
                        viewModel.disableParentalLockWithPin(pin) { ok ->
                            showToast(if (ok) "Parental lock disabled" else "Incorrect PIN")
                        }
                    },
                )

                SettingsSubView.APP_PREFERENCES -> AppPreferencesSubScreen(
                    state = state,
                    onToggleAmoled = viewModel::setAmoledPureBlack,
                    onClearCache = { viewModel.clearCache { showToast("Cache cleared") } },
                    onClearHistory = { viewModel.clearHistory { showToast("Watch history cleared") } },
                )

                SettingsSubView.ADVANCED_TECH -> AdvancedTechnicalSubScreen(
                    state = state,
                    viewModel = viewModel,
                    onToast = showToast,
                )
            }
        }
    }
}

@Composable
private fun MainSettingsLevel1(
    state: SettingsUiState,
    onSelectView: (SettingsSubView) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_list"),
    ) {
        item(key = "row_video_quality") {
            SettingsConsumerRow(
                icon = OmniIcons.Movie,
                title = stringResource(R.string.settings_row_video_quality),
                subtitle = state.defaultVideoQuality,
                testTag = "settings_row_video_quality",
                onClick = { onSelectView(SettingsSubView.VIDEO_QUALITY) },
            )
        }
        item(key = "row_audio_subs") {
            SettingsConsumerRow(
                icon = OmniIcons.Subtitles,
                title = stringResource(R.string.settings_row_audio_subtitles),
                subtitle = "${state.preferredAudioLanguage.label} • ${state.preferredSubtitleLanguage.label}",
                testTag = "settings_row_audio_subs",
                onClick = { onSelectView(SettingsSubView.AUDIO_SUBTITLES) },
            )
        }
        item(key = "row_downloads") {
            val dlSummary = if (state.wifiOnlyDownloads) {
                "Wi-Fi only • ${formatBytes(state.downloadBytes)}"
            } else {
                "Wi-Fi & Mobile • ${formatBytes(state.downloadBytes)}"
            }
            SettingsConsumerRow(
                icon = OmniIcons.Download,
                title = stringResource(R.string.settings_row_downloads),
                subtitle = dlSummary,
                testTag = "settings_row_downloads",
                onClick = { onSelectView(SettingsSubView.DOWNLOADS) },
            )
        }
        item(key = "row_parental") {
            SettingsConsumerRow(
                icon = OmniIcons.Lock,
                title = stringResource(R.string.settings_row_parental),
                subtitle = if (state.parentalLockEnabled) {
                    stringResource(R.string.settings_parental_enabled)
                } else {
                    stringResource(R.string.settings_parental_disabled)
                },
                testTag = "settings_row_parental",
                onClick = { onSelectView(SettingsSubView.PARENTAL_LOCK) },
            )
        }
        item(key = "row_app_prefs") {
            SettingsConsumerRow(
                icon = Icons.Filled.Settings,
                title = stringResource(R.string.settings_row_app_prefs),
                subtitle = if (state.amoledPureBlack) "Pure AMOLED Black • Storage" else "Panther Grey • Storage",
                testTag = "settings_row_app_prefs",
                onClick = { onSelectView(SettingsSubView.APP_PREFERENCES) },
            )
        }

        // Muted bottom row for Technical Users
        item(key = "row_advanced_divider") {
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.65f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { onSelectView(SettingsSubView.ADVANCED_TECH) }
                    .testTag("settings_row_advanced_tech"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_row_advanced_tech),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.settings_row_advanced_tech_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        )
                    }
                    Icon(
                        imageVector = OmniIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsConsumerRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    testTag: String,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = OmniIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun VideoQualitySubScreen(
    selected: String,
    onSelect: (String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(SettingsViewModel.VIDEO_QUALITY_OPTIONS.size) { idx ->
            val option = SettingsViewModel.VIDEO_QUALITY_OPTIONS[idx]
            val isSelected = option == selected
            val desc = when (option) {
                "Auto" -> "Automatically picks the sharpest stream for your connection"
                "1080p" -> "Crisp Full HD playback"
                "720p" -> "Balanced HD playback"
                else -> "Uses less mobile data while watching"
            }
            Surface(
                color = if (isSelected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSelect(option) },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(option, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isSelected) {
                        Text("Active", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioSubtitlesSubScreen(
    state: SettingsUiState,
    onSelectAudio: (AudioLanguagePreference) -> Unit,
    onSelectSubtitle: (SubtitleLanguagePreference) -> Unit,
    onSelectRegion: (String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_audio_language_label), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AudioLanguagePreference.entries.forEach { lang ->
                        FilterChip(
                            selected = state.preferredAudioLanguage == lang,
                            onClick = { onSelectAudio(lang) },
                            label = { Text(lang.label) },
                        )
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_subtitle_language_label), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SubtitleLanguagePreference.entries.forEach { sub ->
                        FilterChip(
                            selected = state.preferredSubtitleLanguage == sub,
                            onClick = { onSelectSubtitle(sub) },
                            label = { Text(sub.label) },
                        )
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Content Region", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsViewModel.SUPPORTED_WATCH_REGIONS.forEach { (code, label) ->
                        FilterChip(
                            selected = state.watchRegion.equals(code, ignoreCase = true),
                            onClick = { onSelectRegion(code) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadsSubScreen(
    state: SettingsUiState,
    onToggleWifiOnly: (Boolean) -> Unit,
    onDeleteAll: () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_wifi_only_downloads), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.settings_wifi_only_downloads_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = state.wifiOnlyDownloads,
                        onCheckedChange = onToggleWifiOnly,
                        modifier = Modifier.testTag("settings_wifi_only_switch"),
                    )
                }
            }
        }
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "${state.downloadCount} saved • ${formatBytes(state.downloadBytes)} used",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        enabled = state.downloadCount > 0,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.settings_delete_all_downloads))
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.settings_delete_all_downloads_confirm_title)) },
            text = { Text(stringResource(R.string.settings_delete_all_downloads_desc)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDeleteAll()
                }) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun ParentalLockSubScreen(
    state: SettingsUiState,
    onSavePin: (String) -> Unit,
    onDisableWithPin: (String) -> Unit,
) {
    var pinInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (state.parentalLockEnabled) "Parental PIN Lock is Active" else "Set a Parental PIN",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Protect mature content and advanced settings with a locally hashed 4-to-8 digit PIN.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pinInput = it },
                    label = { Text(if (state.parentalLockEnabled) "Enter current PIN to turn off" else "New 4–8 digit PIN") },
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
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Turn Off Parental Lock")
                    }
                } else {
                    Button(
                        onClick = {
                            onSavePin(pinInput)
                            pinInput = ""
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CinemaCtaBg, contentColor = CinemaCtaText),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Enable PIN Lock", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPreferencesSubScreen(
    state: SettingsUiState,
    onToggleAmoled: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onClearHistory: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_amoled_black_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.settings_amoled_black_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.amoledPureBlack,
                        onCheckedChange = onToggleAmoled,
                        modifier = Modifier.testTag("settings_amoled_switch"),
                    )
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "${state.watchlistCount} saved • ${state.historyCount} watched • ${state.cachedItemCount} cached",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = onClearCache, modifier = Modifier.weight(1f)) {
                            Text("Clear Cache")
                        }
                        OutlinedButton(onClick = onClearHistory, modifier = Modifier.weight(1f)) {
                            Text("Clear History")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedTechnicalSubScreen(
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
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_advanced_screen"),
    ) {
        // 1. Stremio Addons & M3U8 Playlists
        item(key = "adv_addons_m3u") {
            AdvancedSectionCard(title = "Stremio Addons & M3U8 Playlists") {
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
                    colors = ButtonDefaults.buttonColors(containerColor = CinemaCtaBg, contentColor = CinemaCtaText),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (state.advancedProviders.isValidatingStremioAddon) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Add Stremio Addon", fontWeight = FontWeight.Bold)
                    }
                }
                state.advancedProviders.userStremioAddonUrls.forEach { url ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(url, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { viewModel.removeStremioAddon(url) { onToast("Addon removed") } }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove addon")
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
                        Text(url, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { viewModel.removeCustomM3uPlaylist(url) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove playlist")
                        }
                    }
                }
            }
        }

        // 2. Encrypted API Keys Vault (TMDB, Fanart.tv, OpenSubtitles, Debrid)
        item(key = "adv_encrypted_keys") {
            AdvancedSectionCard(title = "Encrypted API Keys (AES-256-GCM)") {
                EncryptedKeyInputRow(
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
                EncryptedKeyInputRow(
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
                EncryptedKeyInputRow(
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

                Text("Debrid Token Vault", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DebridServiceType.entries.forEach { svc ->
                        FilterChip(
                            selected = debridServiceSelected == svc,
                            onClick = { debridServiceSelected = svc },
                            label = {
                                val badge = if (svc in state.configuredDebridServices) " ✓" else ""
                                Text("${svc.displayName}$badge")
                            },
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
                        colors = ButtonDefaults.buttonColors(containerColor = CinemaCtaBg, contentColor = CinemaCtaText),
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

        // 3. DNS-over-HTTPS (DoH)
        item(key = "adv_doh") {
            AdvancedSectionCard(title = "DNS-over-HTTPS (DoH)") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DohProviderOption.entries.forEach { opt ->
                        FilterChip(
                            selected = state.dohProvider == opt,
                            onClick = {
                                viewModel.selectDohProvider(opt) {
                                    onToast("DNS updated to ${opt.label}")
                                }
                            },
                            label = { Text(opt.label) },
                        )
                    }
                }
            }
        }

        // 4. Hardware Equalizer Defaults
        item(key = "adv_eq") {
            AdvancedSectionCard(title = "Hardware Equalizer Default Preset") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsViewModel.EQ_PRESET_OPTIONS.forEach { (key, label) ->
                        FilterChip(
                            selected = state.defaultEqPreset == key,
                            onClick = {
                                viewModel.setDefaultEqPreset(key)
                                onToast("Default EQ preset: $label")
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }

        // 5. Trakt.tv OAuth2 Device Code Sync
        item(key = "adv_trakt") {
            AdvancedSectionCard(title = "Trakt.tv OAuth2 Device Sync") {
                if (state.isTraktConnected) {
                    Text("Connected to Trakt (tokens encrypted).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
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
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Activation Code: ${session.userCode}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("Visit ${session.verificationUrl} and enter this code, then tap Complete Sign-In.", style = MaterialTheme.typography.bodySmall)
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
                                colors = ButtonDefaults.buttonColors(containerColor = CinemaCtaBg, contentColor = CinemaCtaText),
                                modifier = Modifier.weight(1f),
                            ) { Text("Complete Sign-In", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }

        // 6. SAF JSON Backup / Restore (Strictly Excludes Secrets)
        item(key = "adv_backup") {
            AdvancedSectionCard(title = "Backup & Restore (JSON)") {
                Text(
                    text = "Exports your watchlist and display preferences via Storage Access Framework. API keys, Debrid tokens, and PINs are never exported.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { exportBackupLauncher.launch("omnistream-backup.json") },
                        colors = ButtonDefaults.buttonColors(containerColor = CinemaCtaBg, contentColor = CinemaCtaText),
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

        // 7. Custom HTTPS Overrides & Diagnostics
        item(key = "adv_overrides") {
            AdvancedSectionCard(title = "Custom HTTPS Server Overrides & Diagnostics") {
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
                        colors = ButtonDefaults.buttonColors(containerColor = CinemaCtaBg, contentColor = CinemaCtaText),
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
                        val label = when (state.anivexaTest.result?.statusReason) {
                            ProviderHealthStatus.CONNECTED -> "Anivexa OK (${state.anivexaTest.result?.latencyMs}ms)"
                            null -> if (state.anivexaTest.isTesting) "Testing…" else "Test Anivexa"
                            else -> "Anivexa Offline"
                        }
                        Text(label, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { viewModel.testMiruroConnection(miruroInput) },
                        modifier = Modifier.weight(1f),
                    ) {
                        val label = when (state.miruroTest.result?.statusReason) {
                            ProviderHealthStatus.CONNECTED -> "Miruro OK (${state.miruroTest.result?.latencyMs}ms)"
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
private fun AdvancedSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            content()
        }
    }
}

@Composable
private fun EncryptedKeyInputRow(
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
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (configured) "Encrypted ✓" else "Optional",
                style = MaterialTheme.typography.labelSmall,
                color = if (configured) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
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
