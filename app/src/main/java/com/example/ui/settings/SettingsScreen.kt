package com.example.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.core.AppUpdateUiState
import com.example.data.download.formatBytes
import com.example.ui.components.MidnightCircularGlassButton
import com.example.ui.components.MidnightGlassSurface
import com.example.ui.components.OmniStreamBrandLockup
import com.example.ui.components.pressScaleClickable
import com.example.ui.theme.BrandDiagonalBrush
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandMagentaPurple
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.HairlineDivider
import com.example.ui.theme.MidnightSheet
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.launch

private enum class MoreSubView {
    HUB,
    PLAYBACK_SUBTITLES,
    LANGUAGE_REGION,
    APPEARANCE,
    DOWNLOADS_STORAGE,
    CONTENT_PRIVACY,
    PROVIDER_HEALTH,
    ADVANCED_TECH,
    ABOUT,
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit = {},
    isRootTab: Boolean = false,
    onOpenAiringSchedule: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onOpenWatchHistory: () -> Unit = {},
    onOpenMyList: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var activeView by rememberSaveable { mutableStateOf(MoreSubView.HUB) }

    BackHandler(enabled = activeView != MoreSubView.HUB) {
        activeView = MoreSubView.HUB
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
                .padding(bottom = innerPadding.calculateBottomPadding())
                .statusBarsPadding()
                .testTag("more_hub_screen"),
        ) {
            if (activeView == MoreSubView.HUB) {
                MoreHubTopBar(
                    showBackButton = !isRootTab,
                    onBack = onBack,
                    onOpenAiringSchedule = onOpenAiringSchedule,
                )
            } else {
                MoreSubScreenTopBar(
                    title = when (activeView) {
                        MoreSubView.PLAYBACK_SUBTITLES -> stringResource(R.string.more_row_playback_subtitles)
                        MoreSubView.LANGUAGE_REGION -> stringResource(R.string.more_row_language_region)
                        MoreSubView.APPEARANCE -> stringResource(R.string.more_row_appearance)
                        MoreSubView.DOWNLOADS_STORAGE -> stringResource(R.string.more_row_downloads_storage)
                        MoreSubView.CONTENT_PRIVACY -> stringResource(R.string.more_row_content_privacy)
                        MoreSubView.PROVIDER_HEALTH -> stringResource(R.string.more_row_provider_health)
                        MoreSubView.ADVANCED_TECH -> stringResource(R.string.more_row_advanced_dev)
                        MoreSubView.ABOUT -> stringResource(R.string.more_row_about)
                        MoreSubView.HUB -> stringResource(R.string.nav_more)
                    },
                    onBack = { activeView = MoreSubView.HUB },
                )
            }

            when (activeView) {
                MoreSubView.HUB -> MoreHubLevel1(
                    state = state,
                    onOpenLibrary = onOpenLibrary,
                    onOpenWatchHistory = onOpenWatchHistory,
                    onOpenMyList = onOpenMyList,
                    onOpenDownloads = onOpenDownloads,
                    onOpenAiringSchedule = onOpenAiringSchedule,
                    onSelectSubView = { activeView = it },
                )

                MoreSubView.PLAYBACK_SUBTITLES -> PlaybackAndSubtitlesSubScreen(
                    state = state,
                    onSelectQuality = {
                        viewModel.setDefaultVideoQuality(it)
                        showToast("Default quality set to $it")
                    },
                    onSelectAudio = viewModel::selectPreferredAudioLanguage,
                    onSelectSubtitle = viewModel::selectPreferredSubtitleLanguage,
                    onSelectSubtitleSize = viewModel::setSubtitleSize,
                    onSelectSubtitleColor = viewModel::setSubtitleColor,
                    onSelectSubtitleBgOpacity = viewModel::setSubtitleBgOpacity,
                    onToggleAutoplayNext = viewModel::setAutoplayNextEpisode,
                    onToggleSkipIntro = viewModel::setSkipIntroEnabled,
                    onToggleAutoSkipIntrosAndRecaps = viewModel::setAutoSkipIntrosAndRecaps,
                    onToggleMobileDataSaver = { enabled ->
                        viewModel.setMobileDataSaverEnabled(enabled)
                        showToast(
                            if (enabled) {
                                "Mobile Data Saver enabled (${state.mobileDataSaverMaxQuality}p on cellular)"
                            } else {
                                "Mobile Data Saver disabled"
                            },
                        )
                    },
                    onSelectMobileDataSaverCap = { capHeight ->
                        viewModel.setMobileDataSaverMaxQuality(capHeight)
                        showToast("Mobile data cap set to ${capHeight}p")
                    },
                )

                MoreSubView.LANGUAGE_REGION -> LanguageRegionSubScreen(
                    state = state,
                    onSelectRegion = {
                        viewModel.selectWatchRegion(it)
                        showToast("Region updated to $it")
                    },
                    onSelectAudio = viewModel::selectPreferredAudioLanguage,
                    onSelectSubtitle = viewModel::selectPreferredSubtitleLanguage,
                )

                MoreSubView.APPEARANCE -> AppearanceSubScreen(
                    state = state,
                    onToggleAmoled = viewModel::setAmoledPureBlack,
                )

                MoreSubView.DOWNLOADS_STORAGE -> DownloadsStorageSubScreen(
                    state = state,
                    onToggleWifiOnly = viewModel::setWifiOnlyDownloads,
                    onClearCache = { viewModel.clearCache { showToast("Cache cleared") } },
                    onDeleteAllDownloads = {
                        viewModel.deleteAllDownloads { showToast("All offline downloads deleted") }
                    },
                )

                MoreSubView.CONTENT_PRIVACY -> {
                    val resetToastText = stringResource(R.string.settings_recommendations_reset_toast)
                    ContentPrivacySubScreen(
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
                        onResetRecommendations = {
                            viewModel.resetRecommendations { showToast(resetToastText) }
                        },
                        onClearHistory = {
                            viewModel.clearHistory { showToast("Watch history cleared") }
                        },
                        onExportBackupUri = { uri ->
                            viewModel.exportBackupToUri(uri, showToast)
                        },
                        onImportBackupUri = { uri ->
                            viewModel.importBackupFromUri(uri, showToast)
                        },
                    )
                }

                MoreSubView.PROVIDER_HEALTH -> ProviderHealthSubScreen(
                    state = state,
                    onRunHealthCheck = { forceRefresh ->
                        viewModel.runProviderHealthCheck(forceRefreshConfig = forceRefresh) { msg ->
                            showToast(msg)
                        }
                    },
                    onRunStreamResolutionTest = {
                        viewModel.runStreamResolutionTest { msg ->
                            showToast(msg)
                        }
                    },
                    onRefreshRemoteConfig = {
                        viewModel.refreshRemoteProviderConfig { msg ->
                            showToast(msg)
                        }
                    },
                    onSaveProvidersConfigUrl = { rawUrl ->
                        viewModel.saveProvidersConfigUrl(rawUrl) { _, msg ->
                            showToast(msg)
                        }
                    },
                    onResetProvidersConfigUrl = {
                        viewModel.resetProvidersConfigUrl {
                            showToast("Reset to default GitHub providers.json")
                        }
                    },
                    onAddCustomJsPluginRepo = { rawUrl ->
                        viewModel.addCustomJsPluginRepo(rawUrl) { _, msg ->
                            showToast(msg)
                        }
                    },
                    onRemoveCustomJsPluginRepo = { repoUrl ->
                        viewModel.removeCustomJsPluginRepo(repoUrl) {
                            showToast("Removed custom JS plugin repository")
                        }
                    },
                    onToggleJsPluginEnabled = { qualifiedId, enabled ->
                        viewModel.toggleJsPluginEnabled(qualifiedId, enabled)
                    },
                    onDiagnosticLogCopied = { msg -> showToast(msg) },
                )

                MoreSubView.ADVANCED_TECH -> AdvancedDeveloperSubScreen(
                    state = state,
                    viewModel = viewModel,
                    onToast = showToast,
                )

                MoreSubView.ABOUT -> AboutOmniStreamSubScreen(
                    updateState = state.appUpdateState,
                    installedVersion = state.installedAppVersion,
                    onCheckForUpdates = { viewModel.checkForAppUpdates(showToast) },
                    onUpdateNow = { info -> viewModel.downloadAppUpdate(info, showToast) },
                    onCancelDownload = viewModel::cancelAppUpdateDownload,
                    onInstallApk = { apk -> viewModel.installAppUpdate(apk, showToast) },
                    onOpenPermissionSettings = { viewModel.openInstallPermissionSettings(showToast) },
                    onResumeCheckPermission = { viewModel.onResumeCheckAppUpdatePermission(showToast) },
                )
            }
        }
    }
}

@Composable
private fun MoreHubTopBar(
    showBackButton: Boolean,
    onBack: () -> Unit,
    onOpenAiringSchedule: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showBackButton) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("settings_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.details_back_cd),
                        tint = TextPrimary,
                    )
                }
            }
            OmniStreamBrandLockup(logoSize = 26.dp)
        }

        MidnightCircularGlassButton(
            onClick = onOpenAiringSchedule,
            contentDescription = stringResource(R.string.airing_schedule_title),
            modifier = Modifier.testTag("more_header_bell_button"),
        ) {
            Icon(
                imageVector = OmniIcons.Bell,
                contentDescription = null,
                tint = TextPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun MoreSubScreenTopBar(
    title: String,
    onBack: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("settings_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.details_back_cd),
                    tint = TextPrimary,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
    }
}

@Composable
private fun MoreHubLevel1(
    state: SettingsUiState,
    onOpenLibrary: () -> Unit,
    onOpenWatchHistory: () -> Unit,
    onOpenMyList: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenAiringSchedule: () -> Unit,
    onSelectSubView: (MoreSubView) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_list"),
    ) {
        // 1. Frosted Wave Glass Library Summary Card
        item(key = "more_library_card") {
            LibrarySummaryWaveCard(
                watchlistCount = state.watchlistCount,
                downloadCount = state.downloadCount,
                onClick = onOpenLibrary,
            )
        }

        // 2. 3-Column Quick Action Card (Watch History | My List | Downloads)
        item(key = "more_quick_actions") {
            MidnightGlassSurface(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("more_quick_actions_card"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(82.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuickActionCell(
                        icon = OmniIcons.History,
                        label = stringResource(R.string.more_watch_history),
                        onClick = onOpenWatchHistory,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("more_quick_history"),
                    )
                    Box(
                        modifier = Modifier
                            .width(0.5.dp)
                            .height(42.dp)
                            .background(HairlineDivider),
                    )
                    QuickActionCell(
                        icon = OmniIcons.Library,
                        label = stringResource(R.string.more_my_list),
                        onClick = onOpenMyList,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("more_quick_my_list"),
                    )
                    Box(
                        modifier = Modifier
                            .width(0.5.dp)
                            .height(42.dp)
                            .background(HairlineDivider),
                    )
                    QuickActionCell(
                        icon = OmniIcons.Download,
                        label = stringResource(R.string.more_downloads),
                        onClick = onOpenDownloads,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("more_quick_downloads"),
                    )
                }
            }
        }

        // 3. YOUR EXPERIENCE
        item(key = "more_group_experience") {
            SettingsGroupSection(header = stringResource(R.string.more_group_experience)) {
                MoreGroupRow(
                    icon = OmniIcons.Subtitles,
                    title = stringResource(R.string.more_row_playback_subtitles),
                    trailingBadge = state.defaultVideoQuality,
                    testTag = "settings_row_playback_subtitles",
                    onClick = { onSelectSubView(MoreSubView.PLAYBACK_SUBTITLES) },
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider, modifier = Modifier.padding(horizontal = 16.dp))
                MoreGroupRow(
                    icon = OmniIcons.Bell,
                    title = stringResource(R.string.more_row_airing_schedule),
                    trailingBadge = "IST",
                    testTag = "settings_row_airing_schedule",
                    onClick = onOpenAiringSchedule,
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider, modifier = Modifier.padding(horizontal = 16.dp))
                MoreGroupRow(
                    icon = OmniIcons.Language,
                    title = stringResource(R.string.more_row_language_region),
                    trailingBadge = "${state.preferredAudioLanguage.label} • ${state.watchRegion}",
                    testTag = "settings_row_language_region",
                    onClick = { onSelectSubView(MoreSubView.LANGUAGE_REGION) },
                )
            }
        }

        // 4. APP PREFERENCES
        item(key = "more_group_preferences") {
            SettingsGroupSection(header = stringResource(R.string.more_group_preferences)) {
                MoreGroupRow(
                    icon = OmniIcons.Palette,
                    title = stringResource(R.string.more_row_appearance),
                    trailingBadge = if (state.amoledPureBlack) "AMOLED" else "Midnight",
                    testTag = "settings_row_appearance",
                    onClick = { onSelectSubView(MoreSubView.APPEARANCE) },
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider, modifier = Modifier.padding(horizontal = 16.dp))
                MoreGroupRow(
                    icon = OmniIcons.Download,
                    title = stringResource(R.string.more_row_downloads_storage),
                    trailingBadge = formatBytes(state.downloadBytes),
                    testTag = "settings_row_downloads",
                    onClick = { onSelectSubView(MoreSubView.DOWNLOADS_STORAGE) },
                )
            }
        }

        // 5. SAFETY & SYSTEM
        item(key = "more_group_safety") {
            SettingsGroupSection(header = stringResource(R.string.more_group_safety)) {
                MoreGroupRow(
                    icon = OmniIcons.Shield,
                    title = stringResource(R.string.more_row_content_privacy),
                    trailingBadge = if (state.parentalLockEnabled) "PIN On" else "Standard",
                    testTag = "settings_row_parental",
                    onClick = { onSelectSubView(MoreSubView.CONTENT_PRIVACY) },
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider, modifier = Modifier.padding(horizontal = 16.dp))
                MoreGroupRow(
                    icon = OmniIcons.Wifi,
                    title = stringResource(R.string.more_row_provider_health),
                    trailingBadge = state.providerHealth.report?.let {
                        "${it.healthyCount} Online"
                    } ?: "v${state.providerHealth.schemaVersion} • ${state.providerHealth.activeAddonCount} Active",
                    testTag = "settings_row_provider_health",
                    onClick = { onSelectSubView(MoreSubView.PROVIDER_HEALTH) },
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider, modifier = Modifier.padding(horizontal = 16.dp))
                MoreGroupRow(
                    icon = Icons.Filled.Settings,
                    title = stringResource(R.string.more_row_advanced_dev),
                    trailingBadge = null,
                    testTag = "settings_row_advanced_tech",
                    onClick = { onSelectSubView(MoreSubView.ADVANCED_TECH) },
                )
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider, modifier = Modifier.padding(horizontal = 16.dp))
                MoreGroupRow(
                    icon = OmniIcons.InfoCircle,
                    title = stringResource(R.string.more_row_about),
                    trailingBadge = when (val u = state.appUpdateState) {
                        is AppUpdateUiState.Available -> "Update ${u.update.tagName}"
                        is AppUpdateUiState.ReadyToInstall -> "Install Ready"
                        else -> "v${BuildConfig.VERSION_NAME}"
                    },
                    testTag = "settings_row_about",
                    onClick = { onSelectSubView(MoreSubView.ABOUT) },
                )
            }
        }
    }
}

@Composable
private fun LibrarySummaryWaveCard(
    watchlistCount: Int,
    downloadCount: Int,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    MidnightGlassSurface(
        shape = shape,
        modifier = Modifier
            .fillMaxWidth()
            .pressScaleClickable(role = Role.Button, onClick = onClick)
            .testTag("more_library_summary_card"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                BrandVividViolet.copy(alpha = 0.24f),
                                BrandElectricBlue.copy(alpha = 0.12f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.12f, size.height * 0.25f),
                            radius = size.width * 0.65f,
                        ),
                        center = Offset(size.width * 0.12f, size.height * 0.25f),
                        radius = size.width * 0.65f,
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                BrandMagentaPurple.copy(alpha = 0.18f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.92f, size.height * 0.9f),
                            radius = size.width * 0.5f,
                        ),
                        center = Offset(size.width * 0.92f, size.height * 0.9f),
                        radius = size.width * 0.5f,
                    )
                }
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(BrandDiagonalBrush)
                        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "D",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.more_library_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                    )
                    Text(
                        text = "$watchlistCount in My List • $downloadCount Downloads • Offline Ready",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Icon(
                    imageVector = OmniIcons.ChevronRight,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun QuickActionCell(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = TextPrimary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SettingsGroupSection(
    header: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = header,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
            fontWeight = FontWeight.Bold,
            color = TextMuted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        MidnightGlassSurface(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun MoreGroupRow(
    icon: ImageVector,
    title: String,
    trailingBadge: String?,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = TextPrimary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!trailingBadge.isNullOrBlank()) {
            Surface(
                color = MidnightSheet,
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(
                    text = trailingBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        Icon(
            imageVector = OmniIcons.ChevronRight,
            contentDescription = null,
            tint = TextMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}
